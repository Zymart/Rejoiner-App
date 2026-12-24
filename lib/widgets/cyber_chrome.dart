import 'dart:typed_data';
import 'package:flutter/material.dart';
import '../theme/cyber_theme.dart';

class CyberGridBackground extends StatelessWidget {
  final Widget child;
  const CyberGridBackground({super.key, required this.child});

  @override
  Widget build(BuildContext context) {
    return Stack(
      children: [
        Positioned.fill(
          child: CustomPaint(painter: _CyberGridPainter()),
        ),
        child,
      ],
    );
  }
}

class _CyberGridPainter extends CustomPainter {
  @override
  void paint(Canvas canvas, Size size) {
    final bgPaint = Paint()..color = CyberColors.bg;
    canvas.drawRect(Offset.zero & size, bgPaint);

    // Iridescent Obsidian Bento ambient washes (violet + cyan + subtle emerald) — static CustomPaint = zero flicker!
    final glowViolet = Paint()
      ..shader = RadialGradient(
        colors: [CyberColors.violet.withValues(alpha: 0.16), Colors.transparent],
      ).createShader(Rect.fromCircle(center: Offset(size.width * 0.15, 20), radius: size.width * 0.80));
    canvas.drawRect(Offset.zero & size, glowViolet);

    final glowCyan = Paint()
      ..shader = RadialGradient(
        colors: [CyberColors.cyan.withValues(alpha: 0.12), Colors.transparent],
      ).createShader(Rect.fromCircle(center: Offset(size.width * 0.92, 120), radius: size.width * 0.72));
    canvas.drawRect(Offset.zero & size, glowCyan);

    final glowBottom = Paint()
      ..shader = RadialGradient(
        colors: [CyberColors.emerald.withValues(alpha: 0.08), Colors.transparent],
      ).createShader(Rect.fromCircle(center: Offset(size.width * 0.50, size.height * 0.98), radius: size.width * 0.82));
    canvas.drawRect(Offset.zero & size, glowBottom);

    // Precision architectural grid
    final gridPaint = Paint()
      ..color = Colors.white.withValues(alpha: 0.022)
      ..strokeWidth = 0.7;
    const step = 48.0;
    for (double x = 0; x < size.width; x += step) {
      canvas.drawLine(Offset(x, 0), Offset(x, size.height), gridPaint);
    }
    for (double y = 0; y < size.height; y += step) {
      canvas.drawLine(Offset(0, y), Offset(size.width, y), gridPaint);
    }
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}

class CyberTag extends StatelessWidget {
  final String text;
  final Color color;
  final IconData? icon;

  const CyberTag({
    super.key,
    required this.text,
    required this.color,
    this.icon,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.13),
        borderRadius: BorderRadius.circular(8),
        border: Border.all(color: color.withValues(alpha: 0.45), width: 0.9),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (icon != null) ...[
            Icon(icon, size: 11, color: color),
            const SizedBox(width: 4),
          ],
          Text(
            text,
            style: TextStyle(
              color: color,
              fontSize: 10.5,
              fontWeight: FontWeight.w700,
              letterSpacing: 0.4,
            ),
          ),
        ],
      ),
    );
  }
}

class BadgedCloneIcon extends StatelessWidget {
  final Uint8List? iconBytes;
  final int slotNumber;
  final Color badgeColor;
  final double hueShiftDeg;
  final double size;

  const BadgedCloneIcon({
    super.key,
    this.iconBytes,
    required this.slotNumber,
    required this.badgeColor,
    this.hueShiftDeg = 0.0,
    this.size = 56,
  });

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      width: size,
      height: size,
      child: Stack(
        clipBehavior: Clip.none,
        children: [
          Container(
            width: size,
            height: size,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(size * 0.25),
              gradient: LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [
                  const Color(0xFF10192D),
                  badgeColor.withValues(alpha: 0.24),
                ],
              ),
              border: Border.all(color: badgeColor.withValues(alpha: 0.6), width: 1.3),
              boxShadow: [
                BoxShadow(
                  color: badgeColor.withValues(alpha: 0.22),
                  blurRadius: 12,
                  spreadRadius: 0.5,
                ),
              ],
            ),
            clipBehavior: Clip.antiAlias,
            child: iconBytes != null
                ? ColorFiltered(
                    colorFilter: ColorFilter.matrix(_hueMatrix(hueShiftDeg)),
                    child: Image.memory(iconBytes!, fit: BoxFit.cover),
                  )
                : CustomPaint(painter: _RobloxEmblemPainter(accent: badgeColor)),
          ),
          Positioned(
            right: -3,
            bottom: -3,
            child: Container(
              width: size * 0.40,
              height: size * 0.40,
              decoration: BoxDecoration(
                color: badgeColor,
                shape: BoxShape.circle,
                border: Border.all(color: CyberColors.bg, width: 2),
                boxShadow: [
                  BoxShadow(
                    color: badgeColor.withValues(alpha: 0.55),
                    blurRadius: 8,
                  ),
                ],
              ),
              alignment: Alignment.center,
              child: Text(
                '$slotNumber',
                style: TextStyle(
                  color: CyberColors.bg,
                  fontSize: size * 0.21,
                  fontWeight: FontWeight.w900,
                  fontFamily: 'monospace',
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }

  List<double> _hueMatrix(double deg) {
    if (deg == 0) {
      return const [
        1, 0, 0, 0, 0,
        0, 1, 0, 0, 0,
        0, 0, 1, 0, 0,
        0, 0, 0, 1, 0,
      ];
    }
    final rad = deg * 3.141592653589793 / 180.0;
    final c = _cos(rad);
    final s = _sin(rad);
    const lr = 0.213, lg = 0.715, lb = 0.072;
    return [
      lr + c * (1 - lr) + s * (-lr), lg + c * (-lg) + s * (-lg), lb + c * (-lb) + s * (1 - lb), 0, 0,
      lr + c * (-lr) + s * 0.143, lg + c * (1 - lg) + s * 0.140, lb + c * (-lb) + s * (-0.283), 0, 0,
      lr + c * (-lr) + s * (-(1 - lr)), lg + c * (-lg) + s * lg, lb + c * (1 - lb) + s * lb, 0, 0,
      0, 0, 0, 1, 0,
    ];
  }

  double _cos(double x) {
    // Taylor fast cos
    double res = 1, term = 1;
    final x2 = x * x;
    for (int i = 1; i <= 6; i++) {
      term *= -x2 / ((2 * i - 1) * (2 * i));
      res += term;
    }
    return res;
  }

  double _sin(double x) {
    double res = x, term = x;
    final x2 = x * x;
    for (int i = 1; i <= 6; i++) {
      term *= -x2 / ((2 * i) * (2 * i + 1));
      res += term;
    }
    return res;
  }
}

class _RobloxEmblemPainter extends CustomPainter {
  final Color accent;
  const _RobloxEmblemPainter({required this.accent});

  @override
  void paint(Canvas canvas, Size size) {
    canvas.save();
    canvas.translate(size.width * 0.5, size.height * 0.5);
    canvas.rotate(-0.22);
    final outer = RRect.fromRectAndRadius(
      Rect.fromCenter(center: Offset.zero, width: size.width * 0.56, height: size.height * 0.56),
      Radius.circular(size.width * 0.08),
    );
    final hole = RRect.fromRectAndRadius(
      Rect.fromCenter(center: Offset.zero, width: size.width * 0.19, height: size.height * 0.19),
      Radius.circular(size.width * 0.03),
    );
    final path = Path()
      ..addRRect(outer)
      ..addRRect(hole)
      ..fillType = PathFillType.evenOdd;
    canvas.drawPath(path, Paint()..color = accent);
    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant _RobloxEmblemPainter oldDelegate) => oldDelegate.accent != accent;
}
