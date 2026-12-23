import 'package:flutter/material.dart';

/// Unified ReLife OLED Pro design tokens (matching https://relife-app-seven.vercel.app).
class CyberColors {
  static const bg = Color(0xFF020408);
  static const surface = Color(0xFF0A0E15);
  static const surfaceElevated = Color(0xFF111722);
  static const border = Color(0xFF1E2634);
  static const cyan = Color(0xFF22C55E); // Primary ReLife emerald accent
  static const violet = Color(0xFF38BDF8); // Secondary sky-ice technical accent
  static const emerald = Color(0xFF22C55E);
  static const amber = Color(0xFFF59E0B);
  static const crimson = Color(0xFFEF4444);
  static const magenta = Color(0xFFA78BFA);
  static const textPrimary = Color(0xFFF8FAFC);
  static const textSecondary = Color(0xFF94A3B8);
  static const textMuted = Color(0xFF64748B);

  static const List<Color> slotPalette = [
    Color(0xFF22C55E),
    Color(0xFF38BDF8),
    Color(0xFFA78BFA),
    Color(0xFFF59E0B),
    Color(0xFF34D399),
    Color(0xFFFB7185),
  ];
}

ThemeData buildCyberTheme() {
  return ThemeData(
    brightness: Brightness.dark,
    scaffoldBackgroundColor: CyberColors.bg,
    useMaterial3: true,
    colorScheme: const ColorScheme.dark(
      primary: CyberColors.emerald,
      secondary: CyberColors.violet,
      surface: CyberColors.surface,
      error: CyberColors.crimson,
    ),
    navigationBarTheme: NavigationBarThemeData(
      height: 66,
      backgroundColor: Colors.transparent,
      indicatorColor: const Color(0x2622C55E),
      labelTextStyle: WidgetStateProperty.resolveWith((states) {
        final selected = states.contains(WidgetState.selected);
        return TextStyle(
          fontSize: 11.5,
          fontWeight: selected ? FontWeight.w800 : FontWeight.w600,
          letterSpacing: 0.2,
          color: selected ? CyberColors.textPrimary : CyberColors.textMuted,
        );
      }),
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
      fillColor: CyberColors.bg,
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
        borderSide: const BorderSide(color: CyberColors.emerald, width: 1.4),
      ),
      labelStyle: const TextStyle(color: CyberColors.textSecondary, fontSize: 12.5),
      hintStyle: const TextStyle(color: CyberColors.textMuted, fontSize: 12.5),
      contentPadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 13),
    ),
  );
}
