import 'dart:async';

import 'package:flutter/material.dart';

import '../../core/app_language.dart';
import '../../core/app_theme.dart';
import '../../core/backend_api.dart';
import '../../core/saarthi_bridge.dart';
import '../conversation/chat_screen.dart';
import '../history/history_screen.dart';
import '../preferences/preferences_screen.dart';

/// Home screen matching Panel 1 of the Saarthi AI mockup:
/// - Warm cream/terracotta card with Saarthi icon, "Ask Saarthi" voice button, and "Message Chat"
/// - Language selection (English / தமிழ் / हिन्दी, single language at a time)
/// - 3 bottom quick-action cards: WhatsApp help, Phone settings, Other tasks
/// - Floating bubble readiness card so Saarthi floats when you leave the app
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
    final showEnableCard = a11yOff || overlayOff;

    return ValueListenableBuilder<AppLanguage>(
      valueListenable: appLanguage,
      builder: (context, lang, _) {
        final appTitle = pickLang(lang, en: 'Saarthi AI', ta: 'சாரதி AI', hi: 'सारथी AI');
        final subtitle = pickLang(
          lang,
          en: 'Your personal guide\nfor everyday mobile tasks',
          ta: 'தினசரி மொபைல் பணிகளுக்கான\nஉங்கள் தனிப்பட்ட வழிகாட்டி',
          hi: 'रोज़मर्रा के फ़ोन कामों के लिए\nआपका निजी मार्गदर्शक',
        );
        final askLabel = pickLang(lang, en: 'Ask Saarthi', ta: 'சாரதியிடம் கேளுங்கள்', hi: 'सारथी से पूछें');
        final msgLabel = pickLang(lang, en: 'Message Chat', ta: 'செய்தி உரையாடல்', hi: 'मैसेज चैट');
        final waLabel = pickLang(lang, en: 'WhatsApp\nhelp', ta: 'WhatsApp\nஉதவி', hi: 'WhatsApp\nमदद');
        final settingsLabel = pickLang(lang, en: 'Phone\nsettings', ta: 'போன்\nஅமைப்புகள்', hi: 'फ़ोन\nसेटिंग्स');
        final otherLabel = pickLang(lang, en: 'Other\ntasks', ta: 'மற்ற\nபணிகள்', hi: 'अन्य\nकार्य');

        return Scaffold(
          appBar: AppBar(
            title: Text(appTitle, style: const TextStyle(fontWeight: FontWeight.bold)),
            actions: [
              IconButton(
                icon: const Icon(Icons.history),
                onPressed: () => Navigator.of(context).push(
                  MaterialPageRoute<void>(builder: (_) => const HistoryScreen()),
                ),
                tooltip: pickLang(lang, en: 'History', ta: 'வரலாறு', hi: 'इतिहास'),
              ),
              IconButton(
                icon: const Icon(Icons.settings),
                onPressed: () => Navigator.of(context).push(
                  MaterialPageRoute<void>(builder: (_) => const PreferencesScreen()),
                ),
                tooltip: pickLang(lang, en: 'Settings', ta: 'அமைப்புகள்', hi: 'सेटिंग्स'),
              ),
            ],
          ),
          body: SingleChildScrollView(
            padding: const EdgeInsets.fromLTRB(20, 8, 20, 24),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                if (showEnableCard)
                  Card(
                    color: SaarthiColors.peachSoft,
                    margin: const EdgeInsets.only(bottom: 14),
                    child: Padding(
                      padding: const EdgeInsets.all(14),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            pickLang(
                              lang,
                              en: a11yOff
                                  ? 'Accessibility is turned off'
                                  : 'Floating Overlay is turned off',
                              ta: 'Accessibility முடக்கப்பட்டுள்ளது',
                              hi: 'Accessibility बंद है',
                            ),
                            style: const TextStyle(fontWeight: FontWeight.bold, fontSize: 17),
                          ),
                          const SizedBox(height: 4),
                          Text(
                            pickLang(
                              lang,
                              en: 'Enable Accessibility and Floating Overlay so Saarthi can highlight buttons with a glowing box and guide you automatically.',
                              ta: 'திரையில் பட்டன்களைக் காட்ட Accessibility மற்றும் Overlay அனுமதியை இயக்கவும்.',
                              hi: 'बटन पर चमकता बॉक्स दिखाने और ऑटो गाइड के लिए Accessibility और Overlay चालू करें।',
                            ),
                            style: const TextStyle(fontSize: 15, color: SaarthiColors.inkMuted),
                          ),
                          const SizedBox(height: 10),
                          Wrap(
                            spacing: 8,
                            runSpacing: 8,
                            children: [
                              if (a11yOff)
                                FilledButton.tonal(
                                  onPressed: () => SaarthiBridge.openAccessibilitySettings(),
                                  child: Text(pickLang(lang, en: 'Accessibility', ta: 'Accessibility', hi: 'Accessibility')),
                                ),
                              if (!_overlayEnabled)
                                FilledButton.tonal(
                                  onPressed: () => SaarthiBridge.openOverlaySettings(),
                                  child: Text(pickLang(lang, en: 'Floating Overlay', ta: 'மிதக்கும் Overlay', hi: 'फ़्लोटिंग ओवरले')),
                                ),
                            ],
                          ),
                        ],
                      ),
                    ),
                  ),
                Card(
                  child: Padding(
                    padding: const EdgeInsets.all(14),
                    child: LanguageSelectorSection(
                      selected: lang,
                      onChanged: (selected) => appLanguage.setLanguage(selected),
                    ),
                  ),
                ),
                const SizedBox(height: 16),
                Container(
                  padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 28),
                  decoration: BoxDecoration(
                    gradient: const LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [Colors.white, SaarthiColors.peachSoft],
                    ),
                    borderRadius: BorderRadius.circular(28),
                    border: Border.all(color: SaarthiColors.peachBorder),
                  ),
                  child: Column(
                    children: [
                      GestureDetector(
                        onTap: () => _openChat(startListening: true),
                        child: Container(
                          width: 84,
                          height: 84,
                          decoration: BoxDecoration(
                            shape: BoxShape.circle,
                            gradient: const LinearGradient(
                              colors: [SaarthiColors.amberGlow, SaarthiColors.terracotta],
                            ),
                            boxShadow: [
                              BoxShadow(
                                color: SaarthiColors.amberGlow.withValues(alpha: 0.35),
                                blurRadius: 20,
                                spreadRadius: 4,
                              ),
                            ],
                          ),
                          child: const Center(
                            child: Text('✦', style: TextStyle(color: Colors.white, fontSize: 38)),
                          ),
                        ),
                      ),
                      const SizedBox(height: 16),
                      Text(
                        appTitle,
                        style: const TextStyle(fontSize: 28, fontWeight: FontWeight.bold),
                      ),
                      const SizedBox(height: 6),
                      Text(
                        subtitle,
                        textAlign: TextAlign.center,
                        style: const TextStyle(fontSize: 16, color: SaarthiColors.inkMuted),
                      ),
                      const SizedBox(height: 22),
                      SizedBox(
                        width: double.infinity,
                        height: 54,
                        child: FilledButton.icon(
                          onPressed: () => _openChat(startListening: true),
                          icon: const Icon(Icons.mic),
                          label: Text(askLabel, style: const TextStyle(fontSize: 19)),
                        ),
                      ),
                      const SizedBox(height: 10),
                      SizedBox(
                        width: double.infinity,
                        height: 50,
                        child: OutlinedButton.icon(
                          onPressed: () => _openChat(startListening: false),
                          style: OutlinedButton.styleFrom(
                            foregroundColor: SaarthiColors.terracotta,
                            side: const BorderSide(color: SaarthiColors.terracotta),
                            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(28)),
                          ),
                          icon: const Icon(Icons.chat_bubble_outline),
                          label: Text(msgLabel, style: const TextStyle(fontSize: 18)),
                        ),
                      ),
                      const SizedBox(height: 10),
                      SizedBox(
                        width: double.infinity,
                        height: 48,
                        child: TextButton.icon(
                          onPressed: () async {
                            final ok = await SaarthiBridge.startCircleToAsk(lang);
                            if (!ok && context.mounted) {
                              ScaffoldMessenger.of(context).showSnackBar(
                                SnackBar(
                                  content: Text(
                                    pickLang(
                                      lang,
                                      en: 'Enable Accessibility to circle and ask about any screen.',
                                      ta: 'திரையை வட்டமிட்டு கேட்க Accessibility அனுமதியை இயக்கவும்.',
                                      hi: 'स्क्रीन पर घेरा बनाकर पूछने के लिए Accessibility चालू करें।',
                                    ),
                                  ),
                                ),
                              );
                            }
                          },
                          icon: const Icon(Icons.gesture),
                          label: Text(
                            pickLang(
                              lang,
                              en: 'Circle & Ask on Screen',
                              ta: 'திரையை வட்டமிட்டு கேளுங்கள்',
                              hi: 'स्क्रीन पर घेरा बनाकर पूछें',
                            ),
                            style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w600),
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
                const SizedBox(height: 16),
                Row(
                  children: [
                    Expanded(
                      child: _BottomQuickTile(
                        icon: Icons.chat,
                        iconColor: const Color(0xFF25D366),
                        label: waLabel,
                        onTap: () => _openChat(initialPrompt: 'WhatsApp font size'),
                      ),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: _BottomQuickTile(
                        icon: Icons.settings_outlined,
                        iconColor: SaarthiColors.terracotta,
                        label: settingsLabel,
                        onTap: () => _openChat(initialPrompt: 'Increase phone text size'),
                      ),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: _BottomQuickTile(
                        icon: Icons.grid_view_rounded,
                        iconColor: SaarthiColors.amberGlow,
                        label: otherLabel,
                        onTap: () => _openChat(),
                      ),
                    ),
                  ],
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}

class _BottomQuickTile extends StatelessWidget {
  const _BottomQuickTile({
    required this.icon,
    required this.iconColor,
    required this.label,
    required this.onTap,
  });

  final IconData icon;
  final Color iconColor;
  final String label;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      borderRadius: BorderRadius.circular(18),
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(vertical: 14, horizontal: 8),
        decoration: BoxDecoration(
          color: Colors.white,
          borderRadius: BorderRadius.circular(18),
          border: Border.all(color: SaarthiColors.peachBorder),
        ),
        child: Column(
          children: [
            Icon(icon, color: iconColor, size: 28),
            const SizedBox(height: 8),
            Text(
              label,
              textAlign: TextAlign.center,
              style: const TextStyle(fontSize: 14, fontWeight: FontWeight.w600),
            ),
          ],
        ),
      ),
    );
  }
}
