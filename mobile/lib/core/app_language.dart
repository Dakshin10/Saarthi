import 'package:flutter/material.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Supported UI & voice languages — only ONE language is displayed at a time.
enum AppLanguage {
  en('en', 'English', Locale('en', 'IN')),
  ta('ta', 'தமிழ்', Locale('ta', 'IN')),
  hi('hi', 'हिन्दी', Locale('hi', 'IN'));

  const AppLanguage(this.code, this.nativeName, this.locale);

  final String code;
  final String nativeName;
  final Locale locale;

  static AppLanguage fromCode(String? code) {
    return AppLanguage.values.firstWhere(
      (l) => l.code == code,
      orElse: () => AppLanguage.en,
    );
  }
}

/// Global reactive language state across Onboarding, Home, Preferences, and History.
class AppLanguageController extends ValueNotifier<AppLanguage> {
  AppLanguageController() : super(AppLanguage.en);

  static const _prefKey = 'saarthi_language';

  Future<void> loadSaved() async {
    try {
      final prefs = await SharedPreferences.getInstance();
      value = AppLanguage.fromCode(prefs.getString(_prefKey));
    } catch (_) {
      // Ignore storage errors in widget tests
    }
  }

  Future<void> setLanguage(AppLanguage lang) async {
    if (value == lang) return;
    value = lang;
    try {
      final prefs = await SharedPreferences.getInstance();
      await prefs.setString(_prefKey, lang.code);
    } catch (_) {
      // Ignore storage errors in widget tests
    }
  }
}

final AppLanguageController appLanguage = AppLanguageController();

/// Pick the single active string for the currently selected language.
String pickLang(
  AppLanguage lang, {
  required String en,
  required String ta,
  required String hi,
}) {
  return switch (lang) {
    AppLanguage.en => en,
    AppLanguage.ta => ta,
    AppLanguage.hi => hi,
  };
}

/// Reusable language selection section for Onboarding and Home/Preferences.
class LanguageSelectorSection extends StatelessWidget {
  const LanguageSelectorSection({
    super.key,
    required this.selected,
    required this.onChanged,
  });

  final AppLanguage selected;
  final ValueChanged<AppLanguage> onChanged;

  @override
  Widget build(BuildContext context) {
    final title = pickLang(
      selected,
      en: 'Language',
      ta: 'மொழி',
      hi: 'भाषा',
    );
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(
          title,
          style: Theme.of(context).textTheme.titleMedium?.copyWith(
                fontWeight: FontWeight.w600,
              ),
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          runSpacing: 8,
          children: AppLanguage.values.map((lang) {
            final isSelected = lang == selected;
            return ChoiceChip(
              label: Text(
                lang.nativeName,
                style: TextStyle(
                  fontSize: 16,
                  fontWeight: isSelected ? FontWeight.bold : FontWeight.normal,
                ),
              ),
              selected: isSelected,
              onSelected: (_) => onChanged(lang),
            );
          }).toList(),
        ),
      ],
    );
  }
}
