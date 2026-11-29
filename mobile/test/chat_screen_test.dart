import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:saarthi/core/app_language.dart';
import 'package:saarthi/core/backend_api.dart';
import 'package:saarthi/core/saarthi_bridge.dart';
import 'package:saarthi/features/conversation/chat_screen.dart';

class _FakeBackendApi extends SaarthiBackendApi {
  String? lastProvider;
  String? lastMessage;

  @override
  Future<bool> ensureReady() async => true;

  @override
  Future<GuidancePlan> sendUtterance(
    String message,
    AppLanguage lang, {
    String? sttProvider,
  }) async {
    lastMessage = message;
    lastProvider = sttProvider;
    return GuidancePlan(
      replyText: 'Got it: $message',
      appPackage: 'com.whatsapp',
      steps: const [
        GuidanceStepItem(
          stepId: 's1',
          caption: 'Open WhatsApp',
          speechText: 'Open WhatsApp',
          labels: ['WhatsApp'],
        ),
      ],
    );
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const hostChannel = MethodChannel('ai.saarthi/host');
  final List<MethodCall> calls = [];

  setUp(() {
    appLanguage.value = AppLanguage.en;
    calls.clear();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, (call) async {
      calls.add(call);
      return true;
    });
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(hostChannel, null);
  });

  Future<void> emitNative(String method, Map<String, dynamic> args) async {
    await TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.handlePlatformMessage(
      'ai.saarthi/host',
      const StandardMethodCodec().encodeMethodCall(MethodCall(method, args)),
      (_) {},
    );
  }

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

    expect(calls.last.method, 'startGuidance');
    final args = calls.last.arguments as Map<dynamic, dynamic>;
    expect(args['language'], 'hi');
    expect((args['completionText'] as String).isNotEmpty, isTrue);
    final steps = args['steps'] as List<dynamic>;
    expect(steps.isNotEmpty, isTrue);
    expect((steps.first as Map)['speechText'], isNotEmpty);
  });

  testWidgets('Wispr success transcribes with wispr provider tracking', (tester) async {
    final fakeApi = _FakeBackendApi();
    await tester.pumpWidget(MaterialApp(home: ChatScreen(api: fakeApi)));

    await tester.tap(find.byIcon(Icons.mic_none));
    await tester.pumpAndSettle();
    expect(calls.any((c) => c.method == 'startVoice'), isTrue);
    expect(calls.any((c) => c.method == 'startAndroidFallbackVoice'), isFalse);

    await emitNative('onVoiceTranscript', {
      'text': 'Increase WhatsApp font size',
      'language': 'en',
      'provider': 'wispr',
    });
    await tester.pumpAndSettle();

    expect(fakeApi.lastMessage, 'Increase WhatsApp font size');
    expect(fakeApi.lastProvider, 'wispr');
    expect(find.text('Via Wispr Flow'), findsOneWidget);
  });

  testWidgets(
      'Wispr failure offers explicit choices without silent switch, handles Android fallback opt-in, failure, retry, and typing',
      (tester) async {
    final fakeApi = _FakeBackendApi();
    await tester.pumpWidget(MaterialApp(home: ChatScreen(api: fakeApi)));

    // 1. User starts voice -> Wispr Flow is tried first
    await tester.tap(find.byIcon(Icons.mic_none));
    await tester.pumpAndSettle();
    expect(calls.where((c) => c.method == 'startVoice').length, 1);
    expect(calls.where((c) => c.method == 'startAndroidFallbackVoice').length, 0);

    // 2. Wispr fails -> shows disclosure + 3 explicit actions, zero auto-switch
    await emitNative('onVoiceError', {'code': 'WISPR_UNAVAILABLE', 'provider': 'wispr'});
    await tester.pumpAndSettle();

    expect(calls.where((c) => c.method == 'startAndroidFallbackVoice').length, 0);
    expect(find.textContaining('different privacy or offline behavior'), findsOneWidget);
    expect(find.text('Try Android voice input'), findsOneWidget);
    expect(find.text('Retry Wispr Flow'), findsOneWidget);
    expect(find.text('Type instead'), findsOneWidget);

    // 3. User explicitly chooses Try Android voice input -> Android fallback runs
    await tester.tap(find.text('Try Android voice input'));
    await tester.pumpAndSettle();
    expect(calls.where((c) => c.method == 'startAndroidFallbackVoice').length, 1);
    expect(find.text('Listening via Android voice input… or type below'), findsOneWidget);

    // 4. Android fallback fails -> shows useful error + retry / Wispr retry / type
    await emitNative('onVoiceError', {
      'code': 'ANDROID_SPEECH_UNAVAILABLE',
      'provider': 'android_speech',
    });
    await tester.pumpAndSettle();
    expect(find.textContaining('Android voice input is unavailable'), findsOneWidget);
    expect(find.text('Retry Wispr Flow'), findsAtLeastNWidgets(1));
    expect(find.text('Type instead'), findsAtLeastNWidgets(1));

    // 5. User chooses Retry Wispr Flow -> calls startVoice again
    final retryBtn = find.text('Retry Wispr Flow').last;
    await tester.ensureVisible(retryBtn);
    await tester.tap(retryBtn);
    await tester.pumpAndSettle();
    expect(calls.where((c) => c.method == 'startVoice').length, 2);

    // Stop listening, then tap Type instead and type directly
    await tester.tap(find.byIcon(Icons.close));
    await tester.pumpAndSettle();
    expect(calls.any((c) => c.method == 'stopVoice'), isTrue);

    final typeBtn = find.text('Type instead').last;
    await tester.ensureVisible(typeBtn);
    await tester.tap(typeBtn);
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField), 'Make text bigger');
    await tester.tap(find.byIcon(Icons.send));
    await tester.pumpAndSettle();
    expect(fakeApi.lastMessage, 'Make text bigger');
    expect(fakeApi.lastProvider, isNull);
  });

  testWidgets('Android fallback transcript tracks android_speech provider', (tester) async {
    final fakeApi = _FakeBackendApi();
    await tester.pumpWidget(MaterialApp(home: ChatScreen(api: fakeApi)));

    await emitNative('onVoiceError', {'code': 'WS_FAILURE', 'provider': 'wispr'});
    await tester.pumpAndSettle();

    await tester.tap(find.text('Try Android voice input'));
    await tester.pumpAndSettle();

    await emitNative('onVoiceTranscript', {
      'text': 'Open WhatsApp',
      'language': 'en',
      'provider': 'android_speech',
    });
    await tester.pumpAndSettle();

    expect(fakeApi.lastMessage, 'Open WhatsApp');
    expect(fakeApi.lastProvider, 'android_speech');
    expect(find.text('Via Android voice input'), findsOneWidget);
  });

  testWidgets('SaarthiBridge routes floating-bubble transcript with provider when ChatScreen is absent',
      (tester) async {
    String? heard;
    String? heardProvider;
    SaarthiBridge.setDefaultVoiceTranscriptHandler((text, _, provider) {
      heard = text;
      heardProvider = provider;
    });

    await emitNative('onVoiceTranscript', {
      'text': 'WhatsApp font size',
      'language': 'en',
      'provider': 'wispr',
    });
    expect(heard, 'WhatsApp font size');
    expect(heardProvider, 'wispr');
    SaarthiBridge.setDefaultVoiceTranscriptHandler(null);
  });
}
