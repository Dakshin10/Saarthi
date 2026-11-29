import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:saarthi/core/app_language.dart';
import 'package:saarthi/features/history/history_screen.dart';
import 'package:saarthi/features/home/home_screen.dart';
import 'package:saarthi/features/preferences/preferences_screen.dart';

void main() {
  setUp(() {
    appLanguage.value = AppLanguage.en;
  });

  testWidgets('PreferencesScreen renders language selector and privacy defaults off', (tester) async {
    await tester.pumpWidget(const MaterialApp(home: PreferencesScreen()));
    expect(find.text('Language'), findsOneWidget);
    expect(find.text('English'), findsAtLeastNWidgets(1));
    expect(find.text('தமிழ்'), findsOneWidget);
    expect(find.text('हिन्दी'), findsOneWidget);
    expect(find.text('Visual fallback (opt-in)'), findsOneWidget);
    expect(find.text('Share contact names'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('Simple Home Screen'), 150);
    expect(find.text('Simple Home Screen'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('Live AI Server URL'), 150);
    expect(find.text('Live AI Server URL'), findsOneWidget);
    expect(find.byKey(const Key('server_url_field')), findsOneWidget);
  });

  testWidgets('HistoryScreen shows outcomes only', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(
        home: HistoryScreen(
          outcomes: [
            TaskOutcomeItem(
              taskLabel: 'Increase font size',
              appName: 'WhatsApp',
              outcome: 'completed',
              completed: true,
            ),
          ],
        ),
      ),
    );
    expect(find.text('Increase font size'), findsOneWidget);
  });

  testWidgets('HomeScreen shows Ask Saarthi, Message Chat, language selector, and C1 card', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: HomeScreen(accessibilityEnabled: false)),
    );
    expect(find.text('Accessibility is turned off'), findsOneWidget);
    expect(find.text('Ask Saarthi'), findsOneWidget);
    expect(find.text('Message Chat'), findsOneWidget);
    expect(find.text('Circle & Ask on Screen'), findsOneWidget);
    expect(find.text('சாரதியிடம் கேளுங்கள்'), findsNothing);

    await tester.tap(find.text('हिन्दी'));
    await tester.pumpAndSettle();
    expect(find.text('सारथी से पूछें'), findsOneWidget);
    expect(find.text('मैसेज चैट'), findsOneWidget);
    expect(find.text('Ask Saarthi'), findsNothing);
  });
}
