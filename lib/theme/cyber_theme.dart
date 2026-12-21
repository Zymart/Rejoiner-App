import 'package:flutter/material.dart';

class CyberColors {
  static const bg = Color(0xFF05070D);
  static const surface = Color(0xFF0B101D);
  static const surfaceElevated = Color(0xFF11182B);
  static const border = Color(0xFF1E2A45);
  static const cyan = Color(0xFF00F0FF);
  static const violet = Color(0xFF7C5CFF);
  static const emerald = Color(0xFF10B981);
  static const amber = Color(0xFFF59E0B);
  static const crimson = Color(0xFFFF4D6D);
  static const magenta = Color(0xFFE879F9);
  static const textPrimary = Color(0xFFF1F5F9);
  static const textSecondary = Color(0xFF94A3B8);
  static const textMuted = Color(0xFF64748B);

  static const List<Color> slotPalette = [
    cyan,
    violet,
    magenta,
    emerald,
    amber,
    crimson,
  ];
}

ThemeData buildCyberTheme() {
  return ThemeData(
    brightness: Brightness.dark,
    scaffoldBackgroundColor: CyberColors.bg,
    useMaterial3: true,
    colorScheme: const ColorScheme.dark(
      primary: CyberColors.cyan,
      secondary: CyberColors.violet,
      surface: CyberColors.surface,
      error: CyberColors.crimson,
    ),
    cardTheme: CardThemeData(
      color: CyberColors.surface,
      elevation: 0,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(18),
        side: const BorderSide(color: CyberColors.border, width: 1),
      ),
    ),
    inputDecorationTheme: InputDecorationTheme(
      filled: true,
      fillColor: CyberColors.surfaceElevated,
      border: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: const BorderSide(color: CyberColors.border),
      ),
      enabledBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: const BorderSide(color: CyberColors.border),
      ),
      focusedBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: const BorderSide(color: CyberColors.cyan, width: 1.4),
      ),
      labelStyle: const TextStyle(color: CyberColors.textSecondary, fontSize: 13),
      hintStyle: const TextStyle(color: CyberColors.textMuted, fontSize: 13),
      contentPadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
    ),
  );
}
