import 'package:flutter/material.dart';

/// Warm cream & terracotta-amber design palette matching the Saarthi reference mockup.
class SaarthiColors {
  static const creamBg = Color(0xFFFBF6F0);
  static const cardWarm = Color(0xFFFDF7F0);
  static const peachSoft = Color(0xFFF5E2D0);
  static const peachBorder = Color(0xFFEBD2BC);
  static const terracotta = Color(0xFF8C4A1A);
  static const amberGlow = Color(0xFFD97736);
  static const highlightGold = Color(0xFFFFB300);
  static const inkDark = Color(0xFF2B1B10);
  static const inkMuted = Color(0xFF705847);
}

class SaarthiTheme {
  static ThemeData get light => ThemeData(
        scaffoldBackgroundColor: SaarthiColors.creamBg,
        colorScheme: ColorScheme.fromSeed(
          seedColor: SaarthiColors.terracotta,
          primary: SaarthiColors.terracotta,
          secondary: SaarthiColors.amberGlow,
          surface: SaarthiColors.creamBg,
          brightness: Brightness.light,
        ),
        appBarTheme: const AppBarTheme(
          backgroundColor: SaarthiColors.creamBg,
          foregroundColor: SaarthiColors.inkDark,
          elevation: 0,
          scrolledUnderElevation: 0,
        ),
        cardTheme: CardThemeData(
          color: Colors.white,
          elevation: 0,
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(20),
            side: const BorderSide(color: SaarthiColors.peachBorder),
          ),
        ),
        filledButtonTheme: FilledButtonThemeData(
          style: FilledButton.styleFrom(
            backgroundColor: SaarthiColors.terracotta,
            foregroundColor: Colors.white,
            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(28)),
          ),
        ),
        textTheme: const TextTheme(
          bodyMedium: TextStyle(fontSize: 18.0, color: SaarthiColors.inkDark),
          headlineMedium: TextStyle(
            fontSize: 24.0,
            fontWeight: FontWeight.bold,
            color: SaarthiColors.inkDark,
          ),
        ),
        useMaterial3: true,
      );
}
