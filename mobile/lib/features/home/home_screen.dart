import 'dart:async';

import 'package:flutter/material.dart';

import '../../core/app_language.dart';
import '../../core/app_theme.dart';
import '../../core/backend_api.dart';
import '../../core/saarthi_bridge.dart';
import '../conversation/chat_screen.dart';
import '../history/history_screen.dart';
import '../preferences/preferences_screen.dart';

/// Home: one clear job per element.
/// - Language pills (compact, always visible: users switch language often)
/// - Setup card only when a required permission is missing
/// - Primary action: speak to Saarthi (large mic). Secondary: type instead.
class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key, this.accessibilityEnabled});

  /// Optional override for widget tests; when null, queries live native status.
  final bool? accessibilityEnabled;

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> with WidgetsBindingObserver {
  bool _a11yEnabled = true;
  bool _overlayEnabled = true;

  static const double _pagePadding = 20;
  static const double _sectionGap = 28;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(SaarthiBackendApi.shared.prewarmSession(appLanguage.value));
    _refreshPermissions();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshPermissions();
    } else if (state == AppLifecycleState.paused) {
      SaarthiBridge.showFloatingBubble();
    }
  }

  Future<void> _refreshPermissions() async {
    if (widget.accessibilityEnabled != null) {
      setState(() {
        _a11yEnabled = widget.accessibilityEnabled!;
        _overlayEnabled = widget.accessibilityEnabled!;
      });
      return;
    }
    final status = await SaarthiBridge.getPermissionsStatus();
    if (!mounted) return;
    setState(() {
      _a11yEnabled = status['accessibility'] ?? false;
      _overlayEnabled = status['overlay'] ?? false;
    });
  }

  void _openChat({String? initialPrompt, bool startListening = false}) {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => ChatScreen(
          initialPrompt: initialPrompt,
          startListening: startListening,
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final a11yOff = widget.accessibilityEnabled == false || !_a11yEnabled;
    final overlayOff = widget.accessibilityEnabled == false || !_overlayEnabled;

    return ValueListenableBuilder<AppLanguage>(
      valueListenable: appLanguage,
      builder: (context, lang, _) {
        return Scaffold(
          appBar: AppBar(
            titleSpacing: _pagePadding,
            title: Text(
              pickLang(lang, en: 'Saarthi', ta: 'சாரதி', hi: 'सारथी'),
              style: const TextStyle(fontSize: 24, fontWeight: FontWeight.w700),
            ),
            actions: [
              IconButton(
                iconSize: 28,
                icon: const Icon(Icons.history_rounded),
                tooltip:
                    pickLang(lang, en: 'History', ta: 'வரலாறு', hi: 'इतिहास'),
                onPressed: () => Navigator.of(context).push(
                  MaterialPageRoute<void>(
                      builder: (_) => const HistoryScreen()),
                ),
              ),
              IconButton(
                iconSize: 28,
                icon: const Icon(Icons.settings_outlined),
                tooltip: pickLang(lang,
                    en: 'Settings', ta: 'அமைப்புகள்', hi: 'सेटिंग्स'),
                onPressed: () => Navigator.of(context).push(
                  MaterialPageRoute<void>(
                      builder: (_) => const PreferencesScreen()),
                ),
              ),
              const SizedBox(width: 8),
            ],
          ),
          body: SafeArea(
            top: false,
            child: SingleChildScrollView(
              padding:
                  const EdgeInsets.fromLTRB(_pagePadding, 4, _pagePadding, 32),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  _LanguagePills(
                    selected: lang,
                    onChanged: (l) => appLanguage.setLanguage(l),
                  ),
                  if (a11yOff || overlayOff) ...[
                    const SizedBox(height: 20),
                    _SetupCard(
                        lang: lang, a11yOff: a11yOff, overlayOff: overlayOff),
                  ],
                  const SizedBox(height: _sectionGap),
                  Text(
                    pickLang(
                      lang,
                      en: 'How can I help you today?',
                      ta: 'இன்று நான் எப்படி உதவலாம்?',
                      hi: 'आज मैं आपकी क्या मदद करूँ?',
                    ),
                    style: const TextStyle(
                      fontSize: 26,
                      height: 1.25,
                      fontWeight: FontWeight.w700,
                      color: SaarthiColors.inkDark,
                    ),
                  ),
                  const SizedBox(height: 8),
                  Text(
                    pickLang(
                      lang,
                      en: 'Say what you want to do. I will show you where to tap.',
                      ta: 'என்ன செய்ய வேண்டும் என்று சொல்லுங்கள். எங்கே தட்ட வேண்டும் என்று காட்டுகிறேன்.',
                      hi: 'बताइए क्या करना है। मैं दिखाऊँगा कहाँ दबाना है।',
                    ),
                    style: const TextStyle(
                        fontSize: 17,
                        height: 1.45,
                        color: SaarthiColors.inkMuted),
                  ),
                  const SizedBox(height: 24),
                  _SpeakButton(
                    label: pickLang(lang,
                        en: 'Ask Saarthi',
                        ta: 'சாரதியிடம் கேளுங்கள்',
                        hi: 'सारथी से पूछें'),
                    hint: pickLang(lang,
                        en: 'Tap and speak',
                        ta: 'தட்டி பேசுங்கள்',
                        hi: 'दबाकर बोलिए'),
                    onTap: () => _openChat(startListening: true),
                  ),
                  const SizedBox(height: 12),
                  SizedBox(
                    height: 56,
                    child: OutlinedButton.icon(
                      onPressed: () => _openChat(),
                      style: OutlinedButton.styleFrom(
                        foregroundColor: SaarthiColors.terracotta,
                        side: const BorderSide(
                            color: SaarthiColors.terracotta, width: 1.5),
                        shape: RoundedRectangleBorder(
                            borderRadius: BorderRadius.circular(16)),
                        textStyle: const TextStyle(
                            fontSize: 18, fontWeight: FontWeight.w600),
                      ),
                      icon: const Icon(Icons.keyboard_alt_outlined),
                      label: Text(pickLang(lang,
                          en: 'Message Chat',
                          ta: 'செய்தி உரையாடல்',
                          hi: 'मैसेज चैट')),
                    ),
                  ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }
}

/// Compact segmented language switch (three equal pills, 44dp tall).
class _LanguagePills extends StatelessWidget {
  const _LanguagePills({required this.selected, required this.onChanged});

  final AppLanguage selected;
  final ValueChanged<AppLanguage> onChanged;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(4),
      decoration: BoxDecoration(
        color: SaarthiColors.peachSoft.withValues(alpha: 0.6),
        borderRadius: BorderRadius.circular(16),
      ),
      child: Row(
        children: AppLanguage.values.map((l) {
          final isOn = l == selected;
          return Expanded(
            child: Semantics(
              selected: isOn,
              button: true,
              child: InkWell(
                borderRadius: BorderRadius.circular(12),
                onTap: () => onChanged(l),
                child: AnimatedContainer(
                  duration: const Duration(milliseconds: 180),
                  height: 44,
                  alignment: Alignment.center,
                  decoration: BoxDecoration(
                    color: isOn ? Colors.white : Colors.transparent,
                    borderRadius: BorderRadius.circular(12),
                    border: isOn
                        ? Border.all(color: SaarthiColors.peachBorder)
                        : null,
                  ),
                  child: Text(
                    l.nativeName,
                    style: TextStyle(
                      fontSize: 17,
                      fontWeight: isOn ? FontWeight.w700 : FontWeight.w500,
                      color: isOn
                          ? SaarthiColors.terracotta
                          : SaarthiColors.inkMuted,
                    ),
                  ),
                ),
              ),
            ),
          );
        }).toList(),
      ),
    );
  }
}

/// Primary action: a large, high-contrast button with a mic badge.
class _SpeakButton extends StatelessWidget {
  const _SpeakButton(
      {required this.label, required this.hint, required this.onTap});

  final String label;
  final String hint;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return Material(
      color: SaarthiColors.terracotta,
      borderRadius: BorderRadius.circular(24),
      child: InkWell(
        borderRadius: BorderRadius.circular(24),
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 20),
          child: Row(
            children: [
              Container(
                width: 60,
                height: 60,
                decoration: const BoxDecoration(
                  shape: BoxShape.circle,
                  gradient: LinearGradient(
                    colors: [SaarthiColors.amberGlow, Color(0xFFB8612A)],
                  ),
                ),
                child: const Icon(Icons.mic_rounded,
                    color: Colors.white, size: 32),
              ),
              const SizedBox(width: 18),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      label,
                      style: const TextStyle(
                          fontSize: 22,
                          fontWeight: FontWeight.w700,
                          color: Colors.white),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      hint,
                      style: TextStyle(
                          fontSize: 16,
                          color: Colors.white.withValues(alpha: 0.85)),
                    ),
                  ],
                ),
              ),
              const Icon(Icons.arrow_forward_rounded,
                  color: Colors.white, size: 26),
            ],
          ),
        ),
      ),
    );
  }
}

/// Shown only when a permission Saarthi needs to guide is missing.
class _SetupCard extends StatelessWidget {
  const _SetupCard(
      {required this.lang, required this.a11yOff, required this.overlayOff});

  final AppLanguage lang;
  final bool a11yOff;
  final bool overlayOff;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(18),
      decoration: BoxDecoration(
        color: SaarthiColors.peachSoft,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: SaarthiColors.peachBorder),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(Icons.info_outline_rounded,
                  color: SaarthiColors.terracotta),
              const SizedBox(width: 10),
              Expanded(
                child: Text(
                  pickLang(
                    lang,
                    en: a11yOff
                        ? 'Accessibility is turned off'
                        : 'Floating Overlay is turned off',
                    ta: 'Accessibility முடக்கப்பட்டுள்ளது',
                    hi: 'Accessibility बंद है',
                  ),
                  style: const TextStyle(
                      fontSize: 18, fontWeight: FontWeight.w700),
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          Text(
            pickLang(
              lang,
              en: 'Turn these on so Saarthi can highlight buttons and guide you.',
              ta: 'பட்டன்களைக் காட்டி வழிகாட்ட இவற்றை இயக்கவும்.',
              hi: 'बटन दिखाकर गाइड करने के लिए इन्हें चालू करें।',
            ),
            style: const TextStyle(
                fontSize: 16, height: 1.4, color: SaarthiColors.inkMuted),
          ),
          const SizedBox(height: 14),
          Wrap(
            spacing: 10,
            runSpacing: 10,
            children: [
              if (a11yOff)
                FilledButton(
                  style: FilledButton.styleFrom(minimumSize: const Size(0, 48)),
                  onPressed: () => SaarthiBridge.openAccessibilitySettings(),
                  child: const Text('Accessibility',
                      style: TextStyle(fontSize: 16)),
                ),
              if (overlayOff)
                FilledButton(
                  style: FilledButton.styleFrom(minimumSize: const Size(0, 48)),
                  onPressed: () => SaarthiBridge.openOverlaySettings(),
                  child: Text(
                    pickLang(lang,
                        en: 'Floating Overlay',
                        ta: 'மிதக்கும் Overlay',
                        hi: 'फ़्लोटिंग ओवरले'),
                    style: const TextStyle(fontSize: 16),
                  ),
                ),
            ],
          ),
        ],
      ),
    );
  }
}
