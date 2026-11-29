import 'package:flutter_test/flutter_test.dart';
import 'package:saarthi/core/app_language.dart';
import 'package:saarthi/core/backend_api.dart';
import 'package:saarthi/core/offline_recipes.g.dart';

void main() {
  test('release mode excludes localhost candidates when env URL is empty', () {
    expect(
      SaarthiBackendApi.baseCandidatesFor(releaseMode: true, envUrl: ''),
      isEmpty,
    );
    expect(
      SaarthiBackendApi.baseCandidatesFor(
        releaseMode: true,
        envUrl: 'https://api.saarthi.ai',
      ),
      equals(['https://api.saarthi.ai']),
    );
  });

  test('debug mode falls back to emulator and localhost candidates', () {
    expect(
      SaarthiBackendApi.baseCandidatesFor(releaseMode: false, envUrl: ''),
      equals(['http://10.0.2.2:8000', 'http://localhost:8000']),
    );
  });

  test('offline generated recipes match WhatsApp font size and display size', () {
    final waPlan = OfflineRecipes.match('increase whatsapp font size', AppLanguage.en);
    expect(waPlan.appPackage, equals('com.whatsapp'));
    expect(waPlan.steps, isNotEmpty);

    final dispPlan = OfflineRecipes.match('make phone text size bigger', AppLanguage.ta);
    expect(dispPlan.appPackage, equals('com.android.settings'));
    expect(dispPlan.steps, isNotEmpty);

    final unmatched = OfflineRecipes.match('Turn on Wi-Fi', AppLanguage.en);
    expect(unmatched.appPackage, isNull);
    expect(unmatched.steps, isEmpty);
  });
}
