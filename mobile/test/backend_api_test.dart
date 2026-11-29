import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:saarthi/core/app_language.dart';
import 'package:saarthi/core/backend_api.dart';
import 'package:saarthi/features/conversation/chat_screen.dart';
import 'package:saarthi/features/preferences/preferences_screen.dart';

void main() {
  test('SaarthiBackendApi caches unreachable cooldown and clears on resume or connectivity',
      () async {
    var requestCount = 0;
    var serverHealthy = false;
    final mockClient = MockClient((request) async {
      requestCount++;
      if (!serverHealthy) {
        return http.Response('unavailable', 503);
      }
      if (request.url.path == '/v1/health/live') {
        return http.Response(jsonEncode({'status': 'ok'}), 200);
      }
      if (request.url.path == '/v1/health/ready') {
        return http.Response(jsonEncode({'status': 'ok', 'degraded': false, 'checks': {'db': 'ok', 'llm': 'ok'}}), 200);
      }
      if (request.url.path == '/v1/devices/register') {
        return http.Response(jsonEncode({'device_token': 'tok_recovered'}), 201);
      }
      if (request.url.path == '/v1/sessions') {
        return http.Response(jsonEncode({'session_id': 'sess_recovered'}), 201);
      }
      return http.Response('not found', 404);
    });

    final api = SaarthiBackendApi(client: mockClient, isEmulatorOverride: false);

    final firstPlan = await api.sendUtterance('mute whatsapp group', AppLanguage.en);
    expect(firstPlan.steps, isNotEmpty);
    expect(firstPlan.backendStatus, equals(BackendStatus.unreachable));
    expect(api.isInUnreachableCooldown, isTrue);
    final initialRequests = requestCount;
    // Physical device candidates: localhost:8010 and localhost:8000 (no 10.0.2.2)
    expect(initialRequests, equals(2));

    final sw = Stopwatch()..start();
    final secondPlan = await api.sendUtterance('mute whatsapp group', AppLanguage.en);
    sw.stop();

    expect(secondPlan.steps, isNotEmpty);
    expect(sw.elapsedMilliseconds, lessThan(200));
    expect(requestCount, equals(initialRequests));

    // Cooldown clears on connectivity restore and on app resume (recovers once backend returns 200)
    api.onConnectivityChanged(true);
    expect(api.isInUnreachableCooldown, isFalse);

    await api.sendUtterance('mute whatsapp group', AppLanguage.en);
    expect(api.isInUnreachableCooldown, isTrue);
    serverHealthy = true;
    await api.onAppResumed(AppLanguage.en);
    expect(api.isInUnreachableCooldown, isFalse);
    expect(api.sessionId, equals('sess_recovered'));
  });

  test('SaarthiBackendApi probes /v1/health/live, syncs base URL, and detects degraded quick guide mode',
      () async {
    final liveProbed = <String>[];
    final mockClient = MockClient((request) async {
      if (request.url.path == '/v1/health/live') {
        liveProbed.add('${request.url.host}:${request.url.port}');
        if (request.url.host == '10.0.2.2') {
          await Future<void>.delayed(const Duration(milliseconds: 250));
          return http.Response('timeout', 504);
        }
        return http.Response(jsonEncode({'status': 'ok'}), 200);
      }
      if (request.url.path == '/v1/health/ready') {
        return http.Response(
          jsonEncode({
            'status': 'degraded',
            'degraded': true,
            'checks': {'db': 'ok', 'llm': 'missing_key'},
          }),
          200,
        );
      }
      if (request.url.path == '/v1/devices/register') {
        return http.Response(jsonEncode({'device_token': 'tok_fast'}), 201);
      }
      if (request.url.path == '/v1/sessions') {
        return http.Response(jsonEncode({'session_id': 'sess_fast'}), 201);
      }
      if (request.url.path == '/v1/sessions/sess_fast/events') {
        return http.Response(
          jsonEncode({
            'directive': {
              'caption_text': 'Ready to guide',
              'speech_text': 'Ready to guide',
            },
            'plan': {
              'app_package': 'com.whatsapp',
              'steps': [
                {
                  'step_id': 's1',
                  'caption_text': 'Tap More options',
                  'speech_text': 'Tap More options',
                  'target_spec': {
                    'labels': ['More options'],
                  },
                }
              ],
            },
          }),
          200,
        );
      }
      return http.Response('not found', 404);
    });

    final api = SaarthiBackendApi(client: mockClient, isEmulatorOverride: true);
    final sw = Stopwatch()..start();
    final plan = await api.sendUtterance('mute group', AppLanguage.en);
    sw.stop();

    expect(api.activeBase, equals('http://localhost:8010'));
    expect(api.sessionId, equals('sess_fast'));
    expect(api.status, equals(BackendStatus.degraded));
    expect(api.isInUnreachableCooldown, isFalse);
    expect(plan.backendStatus, equals(BackendStatus.degraded));
    expect(plan.replyText, equals('Ready to guide'));
    expect(plan.steps.first.caption, equals('Tap More options'));
    expect(liveProbed, contains('localhost:8010'));
    expect(sw.elapsedMilliseconds, lessThan(200));

    // Verify offline/fallback message under degraded status never reports offline
    final degradedMsg = api.offlinePlanFor('mute group', AppLanguage.en).replyText.toLowerCase();
    expect(degradedMsg, contains('quick guide mode'));
    expect(degradedMsg, isNot(contains('offline')));
  });

  test('SaarthiBackendApi candidate order excludes 10.0.2.2 on physical phones', () {
    final api = SaarthiBackendApi(isEmulatorOverride: false);
    final physical = api.effectiveCandidatesSync(isEmulator: false);
    expect(physical, equals(['http://localhost:8010', 'http://localhost:8000']));

    final emulator = api.effectiveCandidatesSync(isEmulator: true);
    expect(
      emulator,
      equals([
        'http://localhost:8010',
        'http://10.0.2.2:8010',
        'http://localhost:8000',
        'http://10.0.2.2:8000',
      ]),
    );
  });

  test('SaarthiBackendApi offline unknown query has no hardcoded font-size fallback and resolves dynamic installed apps',
      () async {
    final mockClient = MockClient((request) async => http.Response('offline', 503));
    final api = SaarthiBackendApi(client: mockClient, isEmulatorOverride: false);

    final unknownPlan =
        await api.sendUtterance('how to turn on dark mode on unknown device', AppLanguage.en);
    expect(unknownPlan.steps, isEmpty);
    expect(unknownPlan.appPackage, isNull);
    expect(unknownPlan.replyText, isNot(contains('Font size')));

    final matchedPkg = SaarthiBackendApi.inferAppPackage(
      'Order lunch from Swiggy',
      installedApps: const [
        {'label': 'Swiggy', 'packageName': 'in.swiggy.android'},
      ],
    );
    expect(matchedPkg, equals('in.swiggy.android'));

    final packApi = SaarthiBackendApi(
      client: mockClient,
      isEmulatorOverride: false,
      offlinePackMatcher: (q, {String? appPackage, String language = 'en'}) async {
        if (!q.toLowerCase().contains('mute')) return null;
        return {
          'packageName': 'com.whatsapp',
          'taskId': 'mem.com_whatsapp.mute',
          'goal': 'Mute notifications in WhatsApp',
          'score': 0.92,
          'steps': [
            {'caption': 'Tap More options', 'speech': 'Tap three dots.', 'targetLabel': 'More options'},
            {'caption': 'Tap Settings', 'speech': 'Tap Settings.', 'targetLabel': 'Settings'},
          ],
        };
      },
    );
    final packPlan = await packApi.sendUtterance('mute notifications in whatsapp', AppLanguage.en);
    expect(packPlan.appPackage, equals('com.whatsapp'));
    expect(packPlan.steps.length, equals(2));
    expect(packPlan.isLiveAgent, isFalse);
  });

  testWidgets('ChatScreen pops up preparing bar when slow backend exceeds 120ms and starts guidance once',
      (tester) async {
    TestWidgetsFlutterBinding.ensureInitialized();
    const hostChannel = MethodChannel('ai.saarthi/host');
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      calls.add(call);
      if (call.method == 'isEmulator') return false;
      if (call.method == 'getInstalledApps') return const <Map<String, String>>[];
      return true;
    });
    addTearDown(() {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(hostChannel, null);
    });

    final slowBackend = MockClient((request) async {
      if (request.url.path == '/v1/health/live') {
        return http.Response(jsonEncode({'status': 'ok'}), 200);
      }
      if (request.url.path == '/v1/health/ready') {
        return http.Response(
          jsonEncode({'status': 'ok', 'degraded': false, 'checks': {'db': 'ok', 'llm': 'ok'}}),
          200,
        );
      }
      if (request.url.path == '/v1/devices/register') {
        return http.Response(jsonEncode({'device_token': 'tok'}), 201);
      }
      if (request.url.path == '/v1/sessions') {
        return http.Response(jsonEncode({'session_id': 'sess'}), 201);
      }
      await Future<void>.delayed(const Duration(milliseconds: 200));
      return http.Response(
        jsonEncode({
          'app_package': 'com.google.android.youtube',
          'directive': {'caption_text': 'Ready', 'speech_text': 'Ready'},
          'high_level_plan': ['Open YouTube', 'Tap Settings'],
        }),
        200,
      );
    });

    final api = SaarthiBackendApi(client: slowBackend, isEmulatorOverride: false);
    await api.prewarmSession(AppLanguage.en);

    await tester.pumpWidget(
      MaterialApp(
        home: ChatScreen(
          connectivityChecker: () async => true,
          backendApi: api,
        ),
      ),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField), 'Turn on captions in YouTube');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pump(const Duration(milliseconds: 140));

    expect(calls.where((c) => c.method == 'showPreparingGuide').length, equals(1));
    expect(calls.where((c) => c.method == 'setBackendBaseUrl').isNotEmpty, isTrue);

    await tester.pump(const Duration(milliseconds: 120));
    await tester.pumpAndSettle();

    expect(calls.where((c) => c.method == 'startGuidance').length, equals(1));
  });

  testWidgets('PreferencesScreen Test connection button renders without overflow', (tester) async {
    await tester.pumpWidget(const MaterialApp(home: PreferencesScreen()));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
      find.byKey(const Key('test_connection_button')),
      200,
    );
    expect(find.byKey(const Key('test_connection_button')), findsOneWidget);
  });
}
