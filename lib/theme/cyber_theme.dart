import 'package:flutter/material.dart';

/// Unified ReLife Obsidian Bento design tokens (matching https://relife-app-seven.vercel.app).
class CyberColors {
  static const bg = Color(0xFF06070B);
  static const surface = Color(0xFF0D0F18);
  static const surfaceElevated = Color(0xFF141826);
  static const border = Color(0xFF23283D);
  static const cyan = Color(0xFF22D3EE); // Electric cyan secondary highlight
  static const violet = Color(0xFF8B5CF6); // Signature iridescent violet accent
  static const emerald = Color(0xFF22C55E); // Live status & action accent
  static const amber = Color(0xFFF59E0B);
  static const crimson = Color(0xFFEF4444);
  static const magenta = Color(0xFFC084FC);
  static const textPrimary = Color(0xFFF8FAFC);
  static const textSecondary = Color(0xFF94A3B8);
  static const textMuted = Color(0xFF64748B);

  static const List<Color> slotPalette = [
    Color(0xFF8B5CF6),
    Color(0xFF22D3EE),
    Color(0xFF22C55E),
    Color(0xFFC084FC),
    Color(0xFFF59E0B),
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
      height: 68,
      backgroundColor: Colors.transparent,
      indicatorColor: const Color(0x2E8B5CF6),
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
