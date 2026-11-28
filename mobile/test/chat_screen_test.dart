import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:saarthi/core/app_language.dart';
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
}
