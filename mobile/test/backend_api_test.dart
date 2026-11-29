import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:saarthi/core/app_language.dart';
import 'package:saarthi/core/backend_api.dart';
import 'package:saarthi/features/conversation/chat_screen.dart';

void main() {
  test('SaarthiBackendApi caches unreachable state so repeat utterances fall back fast',
      () async {
    var requestCount = 0;
    final mockClient = MockClient((request) async {
      requestCount++;
      return http.Response('unavailable', 503);
    });

    final api = SaarthiBackendApi(client: mockClient);

    final firstPlan = await api.sendUtterance('mute whatsapp group', AppLanguage.en);
    expect(firstPlan.steps, isNotEmpty);
    expect(api.isInUnreachableCooldown, isTrue);
    final initialRequests = requestCount;
    expect(initialRequests, equals(2)); // Both base candidates probed once in parallel.

    final sw = Stopwatch()..start();
    final secondPlan = await api.sendUtterance('mute whatsapp group', AppLanguage.en);
    sw.stop();

    expect(secondPlan.steps, isNotEmpty);
    expect(sw.elapsedMilliseconds, lessThan(200));
    expect(requestCount, equals(initialRequests));

    api.resetConnectionCache();
    expect(api.isInUnreachableCooldown, isFalse);
  });

  test('SaarthiBackendApi concurrent probe picks fast healthy host immediately',
      () async {
    final mockClient = MockClient((request) async {
      if (request.url.host == '10.0.2.2') {
        await Future<void>.delayed(const Duration(milliseconds: 250));
        return http.Response('timeout', 504);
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

    final api = SaarthiBackendApi(client: mockClient);
    final sw = Stopwatch()..start();
    final plan = await api.sendUtterance('mute group', AppLanguage.en);
    sw.stop();

    expect(api.activeBase, equals('http://localhost:8000'));
    expect(api.sessionId, equals('sess_fast'));
    expect(api.isInUnreachableCooldown, isFalse);
    expect(plan.replyText, equals('Ready to guide'));
    expect(plan.steps.first.caption, equals('Tap More options'));
    expect(sw.elapsedMilliseconds, lessThan(200));
  });

  test('SaarthiBackendApi.instantLocalPlanFor serves curated tasks synchronously and leaves open queries to backend',
      () {
    final api = SaarthiBackendApi();
    expect(api.instantLocalPlanFor('Increase WhatsApp font size', AppLanguage.en), isNotNull);
    expect(api.instantLocalPlanFor('Turn off WhatsApp notifications', AppLanguage.en), isNotNull);
    expect(api.instantLocalPlanFor('Change WhatsApp wallpaper', AppLanguage.en), isNotNull);
    expect(api.instantLocalPlanFor('Turn on Wi-Fi', AppLanguage.en), isNotNull);
    expect(api.instantLocalPlanFor('Increase phone text size', AppLanguage.en), isNotNull);
    expect(api.instantLocalPlanFor('Turn on captions in YouTube', AppLanguage.en), isNull);
    expect(api.instantLocalPlanFor('How to backup WhatsApp chats', AppLanguage.en), isNull);
  });

  testWidgets('ChatScreen pops up preparing bar when slow backend exceeds 120ms and starts guidance once',
      (tester) async {
    TestWidgetsFlutterBinding.ensureInitialized();
    const hostChannel = MethodChannel('ai.saarthi/host');
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      calls.add(call);
      return true;
    });
    addTearDown(() {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(hostChannel, null);
    });

    final slowBackend = MockClient((request) async {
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

    final api = SaarthiBackendApi(client: slowBackend);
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

    await tester.pump(const Duration(milliseconds: 120));
    await tester.pumpAndSettle();

    expect(calls.where((c) => c.method == 'startGuidance').length, equals(1));
  });
}
