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

  test('parseEventResponse resolves real app name and hides step card on ASK/HOLD directives', () {
    final api = SaarthiBackendApi(client: MockClient((_) async => http.Response('ok', 200)), isEmulatorOverride: false);

    // ASK directive with no plan must NOT show fake "1. Open ..." step card
    final askPlan = api.parseEventResponse(
      {
        'directive': {
          'type': 'ASK',
          'caption_text': 'Which app should I help you with?',
          'speech_text': 'Which app should I help you with?',
        },
        'app_package': 'com.instagram.android',
        'high_level_plan': <dynamic>[],
        'live_agent_active': false,
      },
      'send message on instagram',
      AppLanguage.en,
    );
    expect(askPlan, isNotNull);
    expect(askPlan!.steps, isEmpty);
    expect(askPlan.appPackage, isNull);

    // Live agent fallback with package uses "Instagram", never "android"
    final livePlan = api.parseEventResponse(
      {
        'directive': {
          'type': 'CONFIRM_INTENT',
          'caption_text': 'Send message on Instagram. 4 steps. Ready to start?',
          'speech_text': 'Send message on Instagram. 4 steps. Ready to start?',
        },
        'app_package': 'com.instagram.android',
        'high_level_plan': <dynamic>[
          'Open Instagram',
          'Tap the Messenger icon at the top right',
          'Tap a friend chat',
          'Tap Send',
        ],
        'live_agent_active': true,
      },
      'how to send a message to my friend on Instagram',
      AppLanguage.en,
    );
    expect(livePlan, isNotNull);
    expect(livePlan!.appPackage, equals('com.instagram.android'));
    expect(livePlan.steps.length, equals(4));
    expect(livePlan.steps[1].regionHint, equals('top_right'));

    // Single-package offline open step for unknown package strips ".android"
    final offlineFallback = api.offlinePlanFor('open my app', AppLanguage.en);
    expect(offlineFallback.steps, isEmpty);
    final singlePkgPlan = api.parseEventResponse(
      {
        'directive': {'type': 'SPEAK', 'caption_text': 'Opening app', 'speech_text': 'Opening app'},
        'app_package': 'com.custombrand.android',
        'high_level_plan': <dynamic>[],
        'live_agent_active': true,
      },
      'open custombrand',
      AppLanguage.en,
    );
    expect(singlePkgPlan!.steps.first.caption, equals('Open Custombrand'));
  });

  test('SaarthiBackendApi recovers from 409 Conflict after WebSocket advances event_seq',
      () async {
    var sessionCount = 0;
    var eventPostCount = 0;
    final mockClient = MockClient((request) async {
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
        return http.Response(jsonEncode({'device_token': 'tok_409'}), 201);
      }
      if (request.url.path == '/v1/sessions') {
        sessionCount++;
        return http.Response(jsonEncode({'session_id': 'sess_$sessionCount'}), 201);
      }
      if (request.url.path == '/v1/sessions/sess_1/events') {
        eventPostCount++;
        if (eventPostCount == 1) {
          return http.Response(
            jsonEncode({
              'directive': {
                'type': 'CONFIRM_INTENT',
                'speech_text': 'Ready',
                'caption_text': 'Ready',
              },
              'app_package': 'com.instagram.android',
              'high_level_plan': ['Open Instagram', 'Tap Messenger'],
              'live_agent_active': true,
            }),
            200,
          );
        }
        // WebSocket pushed db_sess.last_event_seq ahead, so seq=2 gets 409 STALE_EVENT
        return http.Response(
          jsonEncode({'error': {'code': 'STALE_EVENT', 'message': 'Old seq'}}),
          409,
        );
      }
      if (request.url.path == '/v1/sessions/sess_2/events') {
        final body = jsonDecode(request.body) as Map<String, dynamic>;
        expect(body['event_seq'], equals(1));
        return http.Response(
          jsonEncode({
            'directive': {
              'type': 'CONFIRM_INTENT',
              'speech_text': 'WhatsApp guide ready.',
              'caption_text': 'WhatsApp guide ready.',
            },
            'app_package': 'com.whatsapp',
            'high_level_plan': ['Open WhatsApp', 'Tap New chat', 'Tap Send'],
            'live_agent_active': true,
          }),
          200,
        );
      }
      return http.Response('not found', 404);
    });

    final api = SaarthiBackendApi(client: mockClient, isEmulatorOverride: false);
    final first = await api.sendUtterance('send message on Instagram', AppLanguage.en);
    expect(first.steps.length, equals(2));
    expect(api.sessionId, equals('sess_1'));

    final second = await api.sendUtterance('send message on WhatsApp', AppLanguage.en);
    expect(sessionCount, equals(2));
    expect(api.sessionId, equals('sess_2'));
    expect(second.backendStatus, equals(BackendStatus.connected));
    expect(second.replyText, isNot(contains('not connected')));
    expect(second.steps.length, equals(3));
    expect(second.appPackage, equals('com.whatsapp'));
  });

  test('SaarthiBackendApi keeps connected degraded status when utterance throws but /live is 200',
      () async {
    final mockClient = MockClient((request) async {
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
        return http.Response(jsonEncode({'device_token': 'tok_live'}), 201);
      }
      if (request.url.path == '/v1/sessions') {
        return http.Response(jsonEncode({'session_id': 'sess_live'}), 201);
      }
      if (request.url.path == '/v1/sessions/sess_live/events') {
        throw Exception('simulated socket timeout');
      }
      return http.Response('not found', 404);
    });

    final api = SaarthiBackendApi(client: mockClient, isEmulatorOverride: false);
    final plan = await api.sendUtterance('open whatsapp', AppLanguage.en);
    expect(api.status, equals(BackendStatus.degraded));
    expect(plan.backendStatus, equals(BackendStatus.degraded));
    expect(plan.replyText, isNot(contains('not connected')));
  });

  test('SaarthiBackendApi.extractStepLabels and ASK chips parsing work cleanly', () {
    final messengerLabels =
        SaarthiBackendApi.extractStepLabels('Tap the Messenger icon at the top right');
    expect(messengerLabels, contains('Messenger'));

    final altLabels = SaarthiBackendApi.extractStepLabels('Look for More options / Menu');
    expect(altLabels, contains('More options'));
    expect(altLabels, contains('Menu'));

    final api = SaarthiBackendApi(
      client: MockClient((_) async => http.Response('ok', 200)),
      isEmulatorOverride: false,
    );
    final ask = api.parseEventResponse(
      {
        'directive': {
          'type': 'ASK',
          'speech_text': 'Which app would you like to use?',
          'caption_text': 'Which app would you like to use?',
          'chips': ['Swiggy', 'Zomato'],
        },
      },
      'order food',
      AppLanguage.en,
    );
    expect(ask, isNotNull);
    expect(ask!.steps, isEmpty);
    expect(ask.chips, equals(['Swiggy', 'Zomato']));
  });

  test('parseEventResponse forwards v2 step fields and plan goal_post to the native bridge', () {
    final plan = SaarthiBackendApi().parseEventResponse(
      {
        'event_seq': 4,
        'app_package': 'com.android.settings',
        'directive': {'type': 'SPEAK', 'speech_text': 'Ok', 'caption_text': 'Ok'},
        'plan': {
          'app_package': 'com.android.settings',
          'goal_post': {
            'element_state': {'label_any': ['Wi-Fi'], 'role': 'switch', 'checked': true},
          },
          'steps': [
            {
              'step_id': 'w2',
              'instruction_key': 'tap_network',
              'caption_text': 'Tap Network',
              'speech_text': 'Tap Network',
              'instructions': {'en': 'Tap Network.', 'ta': 'நெட்வொர்க்.', 'hi': 'नेटवर्क।'},
              'pre': {'package': 'com.android.settings', 'window_kind': 'APPLICATION'},
              'target_spec': {'labels': ['Network & internet'], 'text_any': ['Connections']},
              'action': 'TAP',
              'expected_after': {'any_of_labels': ['Wi-Fi']},
              'timeouts': {'settle_ms': 400, 'slow_ms': 3000},
              'risk': 'none',
            },
          ],
        },
      },
      'turn on wifi',
      AppLanguage.en,
    );
    expect(plan, isNotNull);
    expect(plan!.goalPost?['element_state'], isNotNull);
    final map = plan.steps.single.toMap();
    expect(map['labels'], ['Network & internet']);
    expect(map['expectedPackage'], isNull);
    expect((map['pre'] as Map)['window_kind'], 'APPLICATION');
    expect((map['target_spec'] as Map)['text_any'], ['Connections']);
    expect((map['instructions'] as Map).keys, containsAll(['en', 'ta', 'hi']));
    expect(map['action'], 'TAP');
    expect(map.containsKey('expected_dialogs'), isFalse);
  });
}
