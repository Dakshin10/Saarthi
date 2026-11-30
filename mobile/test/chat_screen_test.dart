import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:saarthi/core/app_language.dart';
import 'package:saarthi/core/backend_api.dart';
import 'package:saarthi/features/conversation/chat_screen.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const hostChannel = MethodChannel('ai.saarthi/host');
  MethodCall? capturedCall;

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    appLanguage.value = AppLanguage.en;
    capturedCall = null;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      capturedCall = call;
      return true;
    });
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, null);
  });

  testWidgets('ChatScreen lets user type a message and shows Plan & Start Guidance', (tester) async {
    await tester.pumpWidget(const MaterialApp(home: ChatScreen()));

    expect(find.text('Saarthi Chat'), findsOneWidget);
    expect(find.text('Turn on Bluetooth'), findsOneWidget);

    await tester.enterText(find.byType(TextField), 'WhatsApp font size');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    expect(find.text('WhatsApp font size'), findsOneWidget);
    expect(find.text("I'll show you each step:"), findsOneWidget);
    expect(find.text('Start Guidance'), findsOneWidget);
  });

  testWidgets('Start Guidance sends single-language payload over MethodChannel', (tester) async {
    appLanguage.value = AppLanguage.hi;
    await tester.pumpWidget(const MaterialApp(home: ChatScreen()));

    await tester.enterText(find.byType(TextField), 'WhatsApp font size');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    await tester.tap(find.text('गाइड शुरू करें'));
    await tester.pumpAndSettle();

    expect(capturedCall?.method, 'startGuidance');
    final args = capturedCall?.arguments as Map<dynamic, dynamic>;
    expect(args['language'], 'hi');
    expect((args['completionText'] as String).isNotEmpty, isTrue);
    final steps = args['steps'] as List<dynamic>;
    expect(steps.isNotEmpty, isTrue);
    expect((steps.first as Map)['speechText'], isNotEmpty);
  });

  testWidgets('Offline unknown query does not fake font size and offers honest connection notice',
      (tester) async {
    appLanguage.value = AppLanguage.en;
    await tester.pumpWidget(
      MaterialApp(
        home: ChatScreen(backendApi: SaarthiBackendApi()),
      ),
    );

    await tester.enterText(find.byType(TextField), 'How do I brew coffee?');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    expect(find.textContaining('Font size'), findsNothing);
    expect(find.textContaining('Saarthi server is not connected'), findsOneWidget);
    expect(find.text('Start Guidance'), findsNothing);
  });

  testWidgets('Dynamic backend plan renders custom multi-step app guidance in Tamil',
      (tester) async {
    appLanguage.value = AppLanguage.ta;
    final dynamicClient = MockClient((request) async {
      if (request.url.path == '/v1/devices/register') {
        return http.Response(jsonEncode({'device_token': 'tok_ta'}), 201);
      }
      if (request.url.path == '/v1/sessions') {
        return http.Response(jsonEncode({'session_id': 'sess_ta'}), 201);
      }
      return http.Response(
        jsonEncode({
          'app_package': 'com.instagram.android',
          'live_agent_active': true,
          'directive': {
            'type': 'CONFIRM_INTENT',
            'speech_text': 'Instagram settings திறக்கலாமா?',
            'caption_text': 'Instagram settings திறக்கலாமா?',
            'chips': ['தொடங்கு', 'ரத்து'],
          },
          'high_level_plan': [
            'Open Instagram',
            'Tap Profile',
            'Tap Settings and privacy',
          ],
        }),
        200,
        headers: {'content-type': 'application/json; charset=utf-8'},
      );
    });
    final api = SaarthiBackendApi(client: dynamicClient);

    await tester.pumpWidget(
      MaterialApp(
        home: ChatScreen(backendApi: api),
      ),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField), 'Instagram private account');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    expect(find.text('Open Instagram'), findsOneWidget);
    expect(find.text('Tap Profile'), findsOneWidget);
    expect(find.text('Tap Settings and privacy'), findsOneWidget);

    final startBtn = find.text('வழிகாட்டுதலைத் தொடங்கு');
    await tester.ensureVisible(startBtn);
    await tester.tap(startBtn);
    await tester.pumpAndSettle();

    expect(capturedCall?.method, 'startGuidance');
    final args = capturedCall?.arguments as Map<dynamic, dynamic>;
    expect(args['language'], 'ta');
    expect(args['package'], 'com.instagram.android');
    expect(args['liveAgentMode'], isTrue);
  });

  testWidgets('Offline voice check shows message, plays clip, and renders tappable offline cards', (tester) async {
    appLanguage.value = AppLanguage.en;
    await tester.pumpWidget(
      MaterialApp(
        home: ChatScreen(
          startListening: true,
          connectivityChecker: () async => false,
        ),
      ),
    );
    await tester.pumpAndSettle();

    expect(capturedCall?.method, 'playOfflineVoicePrompt');
    expect(find.byKey(const Key('offline_banner')), findsOneWidget);
    expect(find.textContaining('I need internet for this'), findsOneWidget);
    expect(find.byKey(const Key('offline_plan_card_0')), findsOneWidget);
    await tester.scrollUntilVisible(
      find.byKey(const Key('offline_plan_card_4')),
      200,
      scrollable: find.byType(Scrollable).first,
    );
    expect(find.byKey(const Key('offline_plan_card_4')), findsOneWidget);

    // Scroll back and tap first offline card to load its plan with Start Guidance
    await tester.scrollUntilVisible(
      find.byKey(const Key('offline_plan_card_0')),
      -200,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(find.byKey(const Key('offline_plan_card_0')));
    await tester.pumpAndSettle();
    expect(find.text('Start Guidance'), findsOneWidget);
  });

  testWidgets('Online listening shows visible Done tap target and stops voice input', (tester) async {
    appLanguage.value = AppLanguage.en;
    // Native recording runs until silence or until the user taps Done (stopVoiceInput).
    final recording = Completer<Uint8List?>();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      if (call.method == 'recordVoiceClip') return recording.future;
      capturedCall = call;
      if (call.method == 'stopVoiceInput' && !recording.isCompleted) recording.complete(null);
      return true;
    });
    await tester.pumpWidget(
      MaterialApp(
        home: ChatScreen(
          startListening: true,
          connectivityChecker: () async => true,
        ),
      ),
    );
    await tester.pumpAndSettle();

    final doneBtn = find.byKey(const Key('voice_done_button'));
    expect(doneBtn, findsOneWidget);
    await tester.tap(doneBtn);
    await tester.pumpAndSettle();

    expect(capturedCall?.method, 'stopVoiceInput');
    expect(doneBtn, findsNothing);
  });

  test('SaarthiBackendApi.parseEventResponse parses grounded high_level_plan without exposing URLs', () {
    final parsed = SaarthiBackendApi().parseEventResponse(
      {
        'event_seq': 1,
        'directive': {
          'type': 'CONFIRM_INTENT',
          'speech_text': 'Make text bigger. 3 steps. Ready to start?',
          'caption_text': 'Make text bigger. 3 steps. Ready to start?',
          'chips': ['Start', 'Cancel'],
        },
        'plan': null,
        'high_level_plan': [
          'Open Chrome',
          'Tap Settings',
          'Tap Accessibility',
        ],
      },
      'Make text bigger in Chrome',
      AppLanguage.en,
    );

    expect(parsed, isNotNull);
    expect(parsed!.isGroundedPlan, isTrue);
    expect(parsed.steps.length, 3);
    expect(parsed.steps[0].caption, 'Open Chrome');
    expect(parsed.steps[2].caption, 'Tap Accessibility');
  });

  testWidgets('Plan & Confirm card supports Cancel button', (tester) async {
    appLanguage.value = AppLanguage.en;
    await tester.pumpWidget(
      MaterialApp(
        home: ChatScreen(connectivityChecker: () async => true),
      ),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField), 'Increase WhatsApp font size');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    expect(find.text('Start Guidance'), findsOneWidget);
    expect(find.text('Cancel'), findsOneWidget);

    await tester.tap(find.text('Cancel'));
    await tester.pumpAndSettle();

    expect(find.text('Start Guidance'), findsNothing);
    expect(find.textContaining('cancelled'), findsOneWidget);
  });

  test('SaarthiBackendApi.inferAppPackage maps common apps to Android packages', () {
    expect(SaarthiBackendApi.inferAppPackage('Open YouTube'), 'com.google.android.youtube');
    expect(SaarthiBackendApi.inferAppPackage('Make text bigger in Chrome'), 'com.android.chrome');
    expect(SaarthiBackendApi.inferAppPackage('Check Gmail inbox'), 'com.google.android.gm');
    expect(SaarthiBackendApi.inferAppPackage('Open Google Maps'), 'com.google.android.apps.maps');
    expect(SaarthiBackendApi.inferAppPackage('Set an alarm in Clock'), 'com.google.android.deskclock');
    expect(SaarthiBackendApi.inferAppPackage('WhatsApp font size'), 'com.whatsapp');
    expect(SaarthiBackendApi.inferAppPackage('Increase font size'), isNull);
  });

  test('parseEventResponse preserves app_package and launchTargetOnStart for high_level_plan', () {
    final parsed = SaarthiBackendApi().parseEventResponse(
      {
        'event_seq': 2,
        'app_package': 'com.google.android.youtube',
        'directive': {
          'type': 'CONFIRM_INTENT',
          'speech_text': 'Opening YouTube captions.',
          'caption_text': 'Opening YouTube captions.',
        },
        'plan': null,
        'high_level_plan': [
          'Open YouTube',
          'Tap Settings',
          'Tap Captions',
        ],
      },
      'Turn on captions in YouTube',
      AppLanguage.en,
    );

    expect(parsed, isNotNull);
    expect(parsed!.appPackage, 'com.google.android.youtube');
    expect(parsed.launchTargetOnStart, isTrue);
    expect(parsed.isGroundedPlan, isTrue);
    expect(parsed.steps.first.expectedPackage, 'com.google.android.youtube');
  });

  testWidgets('Asking about an app automatically starts guidance with launchTargetOnStart', (tester) async {
    appLanguage.value = AppLanguage.en;
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      calls.add(call);
      return true;
    });

    await tester.pumpWidget(
      MaterialApp(
        home: ChatScreen(connectivityChecker: () async => true),
      ),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField), 'Turn on captions in YouTube');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    final startCalls = calls.where((c) => c.method == 'startGuidance').toList();
    expect(startCalls.length, 1);
    final args = startCalls.single.arguments as Map<dynamic, dynamic>;
    expect(args['package'], 'com.google.android.youtube');
    expect(args['launchTargetOnStart'], isTrue);
  });

  testWidgets('Asking about WhatsApp automatically launches WhatsApp', (tester) async {
    appLanguage.value = AppLanguage.en;
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      calls.add(call);
      return true;
    });

    await tester.pumpWidget(
      MaterialApp(
        home: ChatScreen(connectivityChecker: () async => true),
      ),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField), 'WhatsApp font size');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    final startCalls = calls.where((c) => c.method == 'startGuidance').toList();
    expect(startCalls.length, 1);
    final args = startCalls.single.arguments as Map<dynamic, dynamic>;
    expect(args['package'], 'com.whatsapp');
    expect(args['launchTargetOnStart'], isTrue);
  });

  test('parseEventResponse detects Tap on WhatsApp open step and preserves expectedAfter', () {
    final parsed = SaarthiBackendApi().parseEventResponse(
      {
        'event_seq': 3,
        'app_package': 'com.whatsapp',
        'directive': {'type': 'SPEAK', 'speech_text': 'Ok', 'caption_text': 'Ok'},
        'high_level_plan': [
          'Tap on WhatsApp to open it',
          'Tap More options',
          'Tap Settings',
        ],
      },
      'Open WhatsApp settings',
      AppLanguage.en,
    );
    expect(parsed, isNotNull);
    expect(parsed!.steps.first.expectedPackage, 'com.whatsapp');
    expect(parsed.steps.first.expectedAfter, {'package': 'com.whatsapp'});

    final offline = SaarthiBackendApi().offlinePlanFor('Increase WhatsApp font size', AppLanguage.en);
    expect(offline.appPackage, 'com.whatsapp');
    expect(offline.steps.first.expectedPackage, 'com.whatsapp');
  });

  testWidgets('During a guide, "show me again" goes to the overlay and never to the backend', (tester) async {
    appLanguage.value = AppLanguage.en;
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      calls.add(call);
      if (call.method == 'handleVoiceCommand') return {'handled': true};
      return true;
    });

    await tester.pumpWidget(
      MaterialApp(home: ChatScreen(connectivityChecker: () async => true)),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField), 'show me again');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    final cmd = calls.where((c) => c.method == 'handleVoiceCommand').toList();
    expect(cmd.length, 1);
    expect((cmd.single.arguments as Map)['text'], 'show me again');
    expect(calls.where((c) => c.method == 'startGuidance'), isEmpty);
    expect(calls.where((c) => c.method == 'showPreparingGuide'), isEmpty);
  });

  testWidgets('Long requests are never offered as control commands', (tester) async {
    appLanguage.value = AppLanguage.en;
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      calls.add(call);
      if (call.method == 'handleVoiceCommand') return {'handled': true};
      return true;
    });

    await tester.pumpWidget(
      MaterialApp(home: ChatScreen(connectivityChecker: () async => true)),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField), 'please increase the WhatsApp font size');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    expect(calls.where((c) => c.method == 'handleVoiceCommand'), isEmpty);
  });

  testWidgets('Questions about an app never launch the app or start guidance', (tester) async {
    appLanguage.value = AppLanguage.en;
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      calls.add(call);
      return true;
    });

    await tester.pumpWidget(
      MaterialApp(home: ChatScreen(connectivityChecker: () async => true)),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField), 'Is WhatsApp safe?');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    expect(calls.where((c) => c.method == 'startGuidance'), isEmpty);
    expect(calls.where((c) => c.method == 'launchApp'), isEmpty);
  });

  testWidgets('Opposite direction request Turn off Wi-Fi does not run Wi-Fi enable pack', (tester) async {
    appLanguage.value = AppLanguage.en;
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      calls.add(call);
      if (call.method == 'matchOfflineTask') {
        return {
          'packageName': 'com.android.settings',
          'goal': 'Turn on Wi-Fi',
          'score': 0.9,
          'steps': [
            {'caption': 'Turn on Wi-Fi', 'speech': 'Tap Wi-Fi to turn on', 'targetLabel': 'Wi-Fi'}
          ],
        };
      }
      return true;
    });

    await tester.pumpWidget(
      MaterialApp(home: ChatScreen(connectivityChecker: () async => true)),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField), 'Turn off Wi-Fi');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    final startCalls = calls.where((c) => c.method == 'startGuidance').toList();
    if (startCalls.isNotEmpty) {
      final args = startCalls.single.arguments as Map<dynamic, dynamic>;
      final stepsStr = (args['steps'] ?? '').toString().toLowerCase();
      expect(stepsStr, isNot(contains('turn on wi-fi')));
    }
  });

  test('Look-alike apps resolve longest match cleanly (WhatsApp Business & YouTube Music)', () {
    expect(
      SaarthiBackendApi.inferAppPackage('Open WhatsApp Business'),
      'com.whatsapp.w4b',
    );
    expect(
      SaarthiBackendApi.inferAppPackage('Play songs in YouTube Music'),
      'com.google.android.apps.youtube.music',
    );
  });

  test('parseEventResponse never auto-launches on SPEAK or bare app questions', () {
    final speakPlan = SaarthiBackendApi().parseEventResponse(
      {
        'event_seq': 4,
        'directive': {
          'type': 'SPEAK',
          'speech_text': 'WhatsApp is encrypted.',
          'caption_text': 'WhatsApp uses end-to-end encryption.',
        },
      },
      'Is WhatsApp safe?',
      AppLanguage.en,
    );
    expect(speakPlan, isNotNull);
    expect(speakPlan!.launchTargetOnStart, isFalse);
    expect(speakPlan.steps, isEmpty);
  });
}

