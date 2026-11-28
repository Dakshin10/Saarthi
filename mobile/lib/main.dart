import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';

import 'core/app_language.dart';
import 'core/app_theme.dart';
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
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    // Show floating bubble when leaving Saarthi if permissions are granted.
    if (state == AppLifecycleState.paused) {
      SaarthiBridge.showFloatingBubble();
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
