import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';

import 'core/app_language.dart';
import 'core/app_theme.dart';
import 'core/backend_api.dart';
import 'core/saarthi_bridge.dart';
import 'features/conversation/chat_screen.dart';
import 'features/home/home_screen.dart';
import 'features/onboarding/onboarding_screen.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  appLanguage.loadSaved();
  runApp(const SaarthiApp());
}

class SaarthiApp extends StatefulWidget {
  const SaarthiApp({super.key});

  @override
  State<SaarthiApp> createState() => _SaarthiAppState();
}

class _SaarthiAppState extends State<SaarthiApp> with WidgetsBindingObserver {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    SaarthiBridge.setDefaultVoiceTranscriptHandler((text, _, provider) async {
      final lang = appLanguage.value;
      final api = SaarthiBackendApi.shared;
      final plan = await api.sendUtterance(text, lang, sttProvider: provider);
      if (plan.steps.isEmpty) return;
      await SaarthiBridge.startGuidance(
        steps: plan.steps.map((s) => s.toMap()).toList(),
        language: lang,
        completionText: plan.completionText,
        packageName: plan.appPackage,
        launchTargetOnStart: plan.launchTargetOnStart,
        backendUrl: api.activeBase,
        sessionId: api.sessionId,
        deviceJwt: api.deviceJwt,
        eventSeq: api.eventSeq,
      );
    });
  }

  @override
  void dispose() {
    SaarthiBridge.setDefaultVoiceTranscriptHandler(null);
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    // Show floating bubble when leaving Saarthi if permissions are granted.
    if (state == AppLifecycleState.paused) {
      SaarthiBridge.showFloatingBubble(
        language: appLanguage.value,
        backendUrl: SaarthiBackendApi.shared.activeBase,
        deviceJwt: SaarthiBackendApi.shared.deviceJwt,
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppLanguage>(
      valueListenable: appLanguage,
      builder: (context, lang, _) {
        return MaterialApp(
          title: 'Saarthi AI',
          debugShowCheckedModeBanner: false,
          locale: lang.locale,
          localizationsDelegates: const [
            GlobalMaterialLocalizations.delegate,
            GlobalWidgetsLocalizations.delegate,
            GlobalCupertinoLocalizations.delegate,
          ],
          supportedLocales: const [
            Locale('en', 'IN'),
            Locale('ta', 'IN'),
            Locale('hi', 'IN'),
          ],
          theme: SaarthiTheme.light,
          initialRoute: '/',
          routes: {
            '/': (context) => const OnboardingScreen(),
            '/home': (context) => const HomeScreen(),
            '/chat': (context) => const ChatScreen(),
          },
        );
      },
    );
  }
}
