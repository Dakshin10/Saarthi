import 'dart:async';

import 'package:flutter/material.dart';
import 'package:permission_handler/permission_handler.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../../core/app_language.dart';
import '../../core/backend_api.dart';
import '../../core/saarthi_bridge.dart';
import 'consent_screen.dart';

/// Onboarding sequence — guides the user through language choice and required permissions.
/// Displays ONLY ONE active language (English / Tamil / Hindi) at a time.
class OnboardingScreen extends StatefulWidget {
  const OnboardingScreen({super.key});

  @override
  State<OnboardingScreen> createState() => _OnboardingScreenState();
}

/// SharedPreferences key set once the user has finished onboarding.
const String kOnboardingDoneKey = 'onboarding_done_v1';

class _OnboardingScreenState extends State<OnboardingScreen> {
  int _step = 0;
  bool _checking = true;

  @override
  void initState() {
    super.initState();
    _resumeOrSkip();
  }

  /// Onboarding runs once. Later launches go straight home, unless a required
  /// permission was revoked, in which case only that permission step is shown.
  Future<void> _resumeOrSkip() async {
    var done = false;
    try {
      final prefs = await SharedPreferences.getInstance();
      done = prefs.getBool(kOnboardingDoneKey) ?? false;
    } catch (_) {
      done = false;
    }
    if (!done) {
      // First run: show Welcome right away. Installs that finished setup before this flag
      // existed (every permission already granted) are moved home in the background.
      if (mounted) setState(() => _checking = false);
      unawaited(_skipIfAlreadySetUp());
      return;
    }
    final firstMissing = await _firstMissingPermissionStep(from: 1);
    if (firstMissing == null && mounted) {
      Navigator.of(context).pushReplacementNamed('/home');
      return;
    }
    if (!mounted) return;
    setState(() {
      _step = firstMissing ?? _step;
      _checking = false;
    });
  }

  Future<void> _skipIfAlreadySetUp() async {
    if (await _firstMissingPermissionStep(from: 1) != null) return;
    try {
      final prefs = await SharedPreferences.getInstance();
      await prefs.setBool(kOnboardingDoneKey, true);
    } catch (_) {}
    if (mounted && _step == 0)
      Navigator.of(context).pushReplacementNamed('/home');
  }

  Future<bool> _isStepGranted(int step) async {
    try {
      switch (step) {
        case 1:
          return (await SaarthiBridge.getPermissionsStatus())[
                  'accessibility'] ??
              false;
        case 2:
          return (await SaarthiBridge.getPermissionsStatus())['overlay'] ??
              false;
        case 3:
          return await Permission.microphone.isGranted;
        case 4:
          return await Permission.notification.isGranted;
      }
    } catch (_) {
      return false;
    }
    return true;
  }

  /// First permission step (1..4) at or after [from] that is not granted yet.
  Future<int?> _firstMissingPermissionStep({required int from}) async {
    for (var s = from; s <= 4; s++) {
      if (!await _isStepGranted(s)) return s;
    }
    return null;
  }

  /// Moves to the next step immediately, then skips any permission steps already granted.
  Future<void> _advance() async {
    if (_step >= _steps.length - 1) {
      _openConsentThenHome();
      return;
    }
    final from = _step + 1;
    setState(() => _step = from);
    if (from > 4) return;
    if (!await _isStepGranted(from)) return;
    final next = await _firstMissingPermissionStep(from: from + 1);
    if (!mounted || _step != from) return;
    setState(() => _step = next ?? _steps.length - 1);
  }

  static const _steps = [
    _OnboardingStep(
      titleEn: 'Welcome to Saarthi',
      titleTa: 'சாரதிக்கு வரவேற்பு',
      titleHi: 'सारथी में आपका स्वागत है',
      bodyEn:
          'Saarthi helps you use your phone step-by-step with voice and message guidance.\n\n'
          'To help you, Saarthi needs to:\n'
          '• Read what\'s on your screen (only during a session)\n'
          '• Listen to your voice (only when you tap the mic)\n\n'
          'Saarthi never records audio on our servers. '
          'Your screen is read only for allowed apps and never on payment or banking screens.',
      bodyTa:
          'சாரதி உங்கள் மொபைலை படிப்படியாக பயன்படுத்த குரல் மற்றும் செய்தி வழிகாட்டுதல் வழங்குகிறது.\n\n'
          'உதவ, சாரதிக்கு தேவை:\n'
          '• திரையில் உள்ளவற்றை படிக்க (session நேரத்தில் மட்டும்)\n'
          '• உங்கள் குரலை கேட்க (mic-ஐ tap செய்யும்போது மட்டும்)\n\n'
          'சாரதி உங்கள் குரலை சர்வரில் சேமிப்பதில்லை. வங்கி அல்லது பணம் செலுத்தும் திரைகளை ஒருபோதும் படிக்காது.',
      bodyHi:
          'सारथी आपको आवाज़ और संदेश के ज़रिए फ़ोन इस्तेमाल करने में एक-एक कदम मदद करता है।\n\n'
          'मदद के लिए सारथी को चाहिए:\n'
          '• आपकी स्क्रीन पढ़ना (केवल सत्र के दौरान)\n'
          '• आपकी आवाज़ सुनना (केवल माइक दबाने पर)\n\n'
          'सारथी कभी भी सर्वर पर ऑडियो रिकॉर्ड नहीं करता, और भुगतान या बैंकिंग स्क्रीन कभी नहीं पढ़ता।',
      actionEn: 'I agree, continue',
      actionTa: 'சரி, தொடரவும்',
      actionHi: 'मैं सहमत हूँ, आगे बढ़ें',
      cancelEn: 'Not now',
      cancelTa: 'இப்போது வேண்டாம்',
      cancelHi: 'अभी नहीं',
    ),
    _OnboardingStep(
      titleEn: 'Enable Accessibility',
      titleTa: 'Accessibility இயக்கவும்',
      titleHi: 'Accessibility चालू करें',
      bodyEn:
          'Saarthi needs Accessibility permission to highlight controls and float over other apps.\n\n'
          'Tap the button below, find "Saarthi" in the list, and turn it on.',
      bodyTa:
          'மற்ற செயலிகளின் மேல் வழிகாட்ட Saarthi-க்கு Accessibility அனுமதி தேவை.\n\n'
          'கீழே உள்ள பொத்தானை tap செய்து, பட்டியலில் "Saarthi" என்பதைத் தேர்ந்தெடுத்து இயக்கவும்.',
      bodyHi:
          'अन्य ऐप्स के ऊपर फ़्लोटिंग गाइड दिखाने के लिए सारथी को Accessibility अनुमति चाहिए।\n\n'
          'नीचे बटन दबाएँ, सूची में "Saarthi" चुनें और इसे चालू करें।',
      actionEn: 'Open Accessibility Settings',
      actionTa: 'Accessibility Settings திற',
      actionHi: 'Accessibility सेटिंग्स खोलें',
    ),
    _OnboardingStep(
      titleEn: 'Floating Bubble Permission',
      titleTa: 'மிதக்கும் குமிழி அனுமதி',
      titleHi: 'फ़्लोटिंग बबल अनुमति',
      bodyEn:
          'Allow Saarthi to display a floating guide bubble when you switch to WhatsApp or other apps.',
      bodyTa:
          'நீங்கள் WhatsApp அல்லது பிற செயலிகளுக்கு செல்லும்போது மிதக்கும் வழிகாட்டி தெரிய அனுமதி அளிக்கவும்.',
      bodyHi:
          'जब आप WhatsApp या अन्य ऐप्स पर जाएँ, तब फ़्लोटिंग गाइड दिखाने की अनुमति दें।',
      actionEn: 'Allow Display Over Apps',
      actionTa: 'Display Over Apps அனுமதிக்க',
      actionHi: 'ओवरले अनुमति दें',
    ),
    _OnboardingStep(
      titleEn: 'Microphone Permission',
      titleTa: 'Microphone அனுமதி',
      titleHi: 'माइक्रोफ़ोन अनुमति',
      bodyEn: 'Saarthi needs your microphone to hear your voice commands.\n\n'
          'Your voice is processed securely and never stored on our servers.',
      bodyTa: 'உங்கள் குரல் கட்டளைகளை கேட்க Saarthi-க்கு microphone தேவை.',
      bodyHi: 'आपकी आवाज़ सुनने के लिए सारथी को माइक्रोफ़ोन चाहिए।',
      actionEn: 'Allow Microphone',
      actionTa: 'Microphone அனுமதிக்க',
      actionHi: 'माइक्रोफ़ोन की अनुमति दें',
    ),
    _OnboardingStep(
      titleEn: 'Notifications',
      titleTa: 'அறிவிப்புகள்',
      titleHi: 'सूचनाएँ (Notifications)',
      bodyEn:
          'Saarthi shows a notification while floating outside the app so Android keeps it active.',
      bodyTa:
          'வெளியில் இயங்கும்போது Saarthi தொடர்ந்து செயல்பட notifications தேவை.',
      bodyHi:
          'बाहर फ़्लोट करते समय सारथी को चालू रखने के लिए नोटिफिकेशन अनुमति ज़रूरी है।',
      actionEn: 'Allow Notifications',
      actionTa: 'Notifications அனுமதிக்க',
      actionHi: 'सूचनाओं की अनुमति दें',
    ),
    _OnboardingStep(
      titleEn: 'Ready to Guide',
      titleTa: 'வழிகாட்ட தயார்',
      titleHi: 'गाइड करने के लिए तैयार',
      bodyEn:
          'All set! You can ask Saarthi by voice or message chat, and the floating orb will stay with you across apps.',
      bodyTa:
          'எல்லாம் தயார்! குரல் அல்லது செய்தி மூலம் கேளுங்கள் — மிதக்கும் வழிகாட்டி உங்களுடன் வரும்.',
      bodyHi:
          'सब तैयार है! आप आवाज़ या चैट से पूछ सकते हैं — फ़्लोटिंग गाइड हर ऐप में आपके साथ रहेगा।',
      actionEn: 'Continue',
      actionTa: 'தொடரவும்',
      actionHi: 'आगे बढ़ें',
    ),
  ];

  Future<void> _onAction() async {
    switch (_step) {
      case 1:
        await SaarthiBridge.openAccessibilitySettings();
      case 2:
        await SaarthiBridge.openOverlaySettings();
      case 3:
        try {
          await Permission.microphone.request();
        } catch (_) {}
      case 4:
        try {
          await Permission.notification.request();
        } catch (_) {}
    }

    if (!mounted) return;
    await _advance();
  }

  void _skipStep() {
    _advance();
  }

  void _openConsentThenHome() {
    Navigator.of(context).pushReplacement(
      MaterialPageRoute(
        builder: (ctx) => ConsentScreen(
          onAccepted: ({required consentTrace, required visualFallback}) {
            SaarthiBackendApi().updateConsentPreferences(
              lang: appLanguage.value,
              consentTrace: consentTrace,
              visualFallback: visualFallback,
            );
            SharedPreferences.getInstance()
                .then((p) => p.setBool(kOnboardingDoneKey, true))
                .catchError((_) => false);
            Navigator.of(ctx).pushReplacementNamed('/home');
          },
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    if (_checking) {
      return const Scaffold(body: SizedBox.shrink());
    }
    final step = _steps[_step];
    return ValueListenableBuilder<AppLanguage>(
      valueListenable: appLanguage,
      builder: (context, lang, _) {
        final title = pickLang(lang,
            en: step.titleEn, ta: step.titleTa, hi: step.titleHi);
        final body =
            pickLang(lang, en: step.bodyEn, ta: step.bodyTa, hi: step.bodyHi);
        final actionLabel = pickLang(lang,
            en: step.actionEn, ta: step.actionTa, hi: step.actionHi);
        final cancelLabel = step.cancelEn == null
            ? null
            : pickLang(lang,
                en: step.cancelEn!, ta: step.cancelTa!, hi: step.cancelHi!);

        return Scaffold(
          body: SafeArea(
            child: Padding(
              padding: const EdgeInsets.all(24.0),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const SizedBox(height: 12),
                  LinearProgressIndicator(value: (_step + 1) / _steps.length),
                  const SizedBox(height: 16),
                  Expanded(
                    child: SingleChildScrollView(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          if (_step == 0) ...[
                            LanguageSelectorSection(
                              selected: lang,
                              onChanged: (selected) =>
                                  appLanguage.setLanguage(selected),
                            ),
                            const Divider(height: 28),
                          ],
                          Text(
                            title,
                            style: Theme.of(context).textTheme.headlineMedium,
                          ),
                          const SizedBox(height: 16),
                          Text(body,
                              style:
                                  const TextStyle(fontSize: 18, height: 1.4)),
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(height: 16),
                  FilledButton(
                    onPressed: _onAction,
                    style: FilledButton.styleFrom(
                      minimumSize: const Size.fromHeight(56),
                      textStyle: const TextStyle(fontSize: 20),
                    ),
                    child: Text(actionLabel),
                  ),
                  if (cancelLabel != null) ...[
                    const SizedBox(height: 12),
                    TextButton(
                      onPressed: () {},
                      child: Text(cancelLabel,
                          style: const TextStyle(fontSize: 18)),
                    ),
                  ] else if (_step > 0 && _step < _steps.length - 1) ...[
                    const SizedBox(height: 8),
                    TextButton(
                      onPressed: _skipStep,
                      child: Text(
                        pickLang(lang,
                            en: 'Skip for now',
                            ta: 'இப்போதைக்கு தவிர்',
                            hi: 'अभी छोड़ें'),
                        style: const TextStyle(fontSize: 16),
                      ),
                    ),
                  ],
                  const SizedBox(height: 8),
                ],
              ),
            ),
          ),
        );
      },
    );
  }
}

class _OnboardingStep {
  const _OnboardingStep({
    required this.titleEn,
    required this.titleTa,
    required this.titleHi,
    required this.bodyEn,
    required this.bodyTa,
    required this.bodyHi,
    required this.actionEn,
    required this.actionTa,
    required this.actionHi,
    this.cancelEn,
    this.cancelTa,
    this.cancelHi,
  });

  final String titleEn;
  final String titleTa;
  final String titleHi;
  final String bodyEn;
  final String bodyTa;
  final String bodyHi;
  final String actionEn;
  final String actionTa;
  final String actionHi;
  final String? cancelEn;
  final String? cancelTa;
  final String? cancelHi;
}
