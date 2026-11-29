import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:saarthi/core/app_language.dart';
import 'package:saarthi/core/backend_api.dart';
import 'package:saarthi/features/conversation/chat_screen.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const hostChannel = MethodChannel('ai.saarthi/host');
  MethodCall? capturedCall;

  setUp(() {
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
    expect(find.text('Increase WhatsApp font size'), findsOneWidget);

    await tester.enterText(find.byType(TextField), 'WhatsApp font size');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    expect(find.text('WhatsApp font size'), findsOneWidget);
    expect(find.text("Here's what we'll do:"), findsOneWidget);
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

  testWidgets('Offline notifications plan renders 5 steps in English', (tester) async {
    appLanguage.value = AppLanguage.en;
    await tester.pumpWidget(const MaterialApp(home: ChatScreen()));

    await tester.enterText(find.byType(TextField), 'Turn off WhatsApp notifications');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    expect(find.text('Start Guidance'), findsOneWidget);
    await tester.tap(find.text('Start Guidance'));
    await tester.pumpAndSettle();

    expect(capturedCall?.method, 'startGuidance');
    final args = capturedCall?.arguments as Map<dynamic, dynamic>;
    expect(args['language'], 'en');
    final steps = args['steps'] as List<dynamic>;
    expect(steps.length, 5);
    expect((steps.last as Map)['labels'], contains('Conversation tones'));
  });

  testWidgets('Offline wallpaper plan renders 6 steps in Tamil', (tester) async {
    appLanguage.value = AppLanguage.ta;
    await tester.pumpWidget(const MaterialApp(home: ChatScreen()));

    await tester.enterText(find.byType(TextField), 'WhatsApp வால்பேப்பர் மாற்று');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();

    final startBtn = find.text('வழிகாட்டுதலைத் தொடங்கு');
    await tester.ensureVisible(startBtn);
    await tester.tap(startBtn);
    await tester.pumpAndSettle();

    expect(capturedCall?.method, 'startGuidance');
    final args = capturedCall?.arguments as Map<dynamic, dynamic>;
    expect(args['language'], 'ta');
    final steps = args['steps'] as List<dynamic>;
    expect(steps.length, 6);
    expect((steps[4] as Map)['labels'], contains('Wallpaper'));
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
    expect(offline.steps.last.toMap()['expectedAfter'], isNotNull);
  });
}
