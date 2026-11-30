import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:saarthi/core/app_language.dart';
import 'package:saarthi/features/onboarding/onboarding_screen.dart';

void main() {
  setUp(() {
    SharedPreferences.setMockInitialValues({});
    appLanguage.value = AppLanguage.en;
  });

  group('OnboardingScreen single-language & language selector', () {
    testWidgets('shows only English by default and lets user switch to Tamil or Hindi', (tester) async {
      await tester.pumpWidget(
        const MaterialApp(home: OnboardingScreen()),
      );
      await tester.pumpAndSettle();

      // Only English is rendered initially (no Tamil/Hindi stacked)
      expect(find.text('Welcome to Saarthi'), findsOneWidget);
      expect(find.text('சாரதிக்கு வரவேற்பு'), findsNothing);
      expect(find.text('सारथी में आपका स्वागत है'), findsNothing);

      // Switch to Tamil
      await tester.tap(find.text('தமிழ்'));
      await tester.pumpAndSettle();
      expect(find.text('சாரதிக்கு வரவேற்பு'), findsOneWidget);
      expect(find.text('Welcome to Saarthi'), findsNothing);

      // Switch to Hindi
      await tester.tap(find.text('हिन्दी'));
      await tester.pumpAndSettle();
      expect(find.text('सारथी में आपका स्वागत है'), findsOneWidget);
      expect(find.text('சாரதிக்கு வரவேற்பு'), findsNothing);
    });

    testWidgets('tapping agree advances to step 2', (tester) async {
      await tester.pumpWidget(
        const MaterialApp(home: OnboardingScreen()),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.text('I agree, continue'));
      await tester.pumpAndSettle();

      expect(find.text('Enable Accessibility'), findsOneWidget);
    });

    testWidgets('not-now stays on step 1', (tester) async {
      await tester.pumpWidget(
        const MaterialApp(home: OnboardingScreen()),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.text('Not now'));
      await tester.pumpAndSettle();

      expect(find.text('Welcome to Saarthi'), findsOneWidget);
    });
  });
}
