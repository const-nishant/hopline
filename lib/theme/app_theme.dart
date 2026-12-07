import 'package:flutter/material.dart';

/// Dark, high-contrast theme: true black surfaces (cheap on OLED), amber accent that stays
/// readable in sunlight, and large touch targets for gloved hands.
abstract final class AppTheme {
  static const amber = Color(0xFFFFB300);
  static const talkGreen = Color(0xFF00E676);
  static const alertRed = Color(0xFFFF5252);
  static const panel = Color(0xFF121212);
  static const muted = Color(0xFF9E9E9E);

  static ThemeData dark() {
    const scheme = ColorScheme(
      brightness: Brightness.dark,
      primary: amber,
      onPrimary: Colors.black,
      secondary: talkGreen,
      onSecondary: Colors.black,
      error: alertRed,
      onError: Colors.black,
      surface: Colors.black,
      onSurface: Colors.white,
      surfaceContainerHighest: panel,
    );
    return ThemeData(
      colorScheme: scheme,
      scaffoldBackgroundColor: Colors.black,
      useMaterial3: true,
      appBarTheme: const AppBarTheme(
        backgroundColor: Colors.black,
        foregroundColor: Colors.white,
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
          minimumSize: const Size.fromHeight(64),
          textStyle: const TextStyle(fontSize: 20, fontWeight: FontWeight.w600),
        ),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
          minimumSize: const Size.fromHeight(64),
          foregroundColor: amber,
          side: const BorderSide(color: amber, width: 2),
          textStyle: const TextStyle(fontSize: 20, fontWeight: FontWeight.w600),
        ),
      ),
      inputDecorationTheme: const InputDecorationTheme(
        border: OutlineInputBorder(),
        filled: true,
        fillColor: panel,
      ),
      snackBarTheme: const SnackBarThemeData(
        behavior: SnackBarBehavior.floating,
      ),
    );
  }
}
