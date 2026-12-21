import 'package:flutter/material.dart';
import '../models/clone_models.dart';
import '../theme/cyber_theme.dart';
import 'cyber_chrome.dart';

/// Minimal Rejoiner tab: ONLY the Rejoiner toggle button and live Clone Status below it.
class RejoinerTab extends StatelessWidget {
  final RejoinerStatusInfo status;
  final bool busy;
  final VoidCallback onToggleRejoiner;

  const RejoinerTab({
    super.key,
    required this.status,
    required this.busy,
    required this.onToggleRejoiner,
  });

  @override
  Widget build(BuildContext context) {
    final running = status.running;
    final clones = status.clones;

    return ListView(
      padding: const EdgeInsets.fromLTRB(18, 22, 18, 40),
      children: [
        _buildRejoinerHeroButton(running),
        const SizedBox(height: 22),
        Row(
          children: [
            const Text(
              'CLONE STATUS',
              style: TextStyle(
                color: CyberColors.textSecondary,
                fontSize: 11.5,
                fontWeight: FontWeight.w800,
                letterSpacing: 1.2,
              ),
            ),
            const SizedBox(width: 8),
            CyberTag(
              text: '${clones.where((c) => c.isRunning).length}/${clones.length} ONLINE',
              color: running ? CyberColors.emerald : CyberColors.cyan,
            ),
          ],
        ),
        const SizedBox(height: 10),
        if (clones.isEmpty)
          Container(
            padding: const EdgeInsets.all(24),
            decoration: BoxDecoration(
              color: CyberColors.surface,
              borderRadius: BorderRadius.circular(18),
              border: Border.all(color: CyberColors.border),
            ),
            child: const Text(
              'No Roblox clones found yet.\nGo to the Cloner tab to create clones first.',
              textAlign: TextAlign.center,
              style: TextStyle(color: CyberColors.textSecondary, fontSize: 12.5, height: 1.5),
            ),
          )
        else
          ...clones.map(_buildStatusCard),
      ],
    );
  }

  Widget _buildRejoinerHeroButton(bool running) {
    final gradColors = running
        ? [CyberColors.crimson, const Color(0xFFB91C1C)]
        : [CyberColors.emerald, CyberColors.cyan];
    final glowColor = running ? CyberColors.crimson : CyberColors.emerald;

    return Container(
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(20),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: gradColors,
        ),
        boxShadow: [
          BoxShadow(
            color: glowColor.withValues(alpha: 0.28),
            blurRadius: 24,
            offset: const Offset(0, 8),
          ),
        ],
      ),
      child: Material(
        color: Colors.transparent,
        child: InkWell(
          onTap: busy ? null : onToggleRejoiner,
          borderRadius: BorderRadius.circular(20),
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 26, horizontal: 20),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                if (busy)
                  const SizedBox(
                    width: 24,
                    height: 24,
                    child: CircularProgressIndicator(strokeWidth: 2.8, color: CyberColors.bg),
                  )
                else
                  Icon(
                    running ? Icons.stop_circle_rounded : Icons.play_arrow_rounded,
                    color: CyberColors.bg,
                    size: 32,
                  ),
                const SizedBox(width: 12),
                Text(
                  running ? 'STOP REJOINER' : 'START REJOINER',
                  style: const TextStyle(
                    color: CyberColors.bg,
                    fontSize: 20,
                    fontWeight: FontWeight.w900,
                    letterSpacing: 1.1,
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildStatusCard(RejoinerCloneStatus c) {
    final paletteColor = CyberColors.slotPalette[(c.slotNumber - 1).clamp(0, CyberColors.slotPalette.length - 1)];
    final Color stateColor;
    switch (c.state) {
      case 'RUNNING':
        stateColor = CyberColors.emerald;
        break;
      case 'STARTING':
        stateColor = CyberColors.cyan;
        break;
      case 'FROZEN':
        stateColor = CyberColors.amber;
        break;
      case 'LOGGED OUT':
        stateColor = CyberColors.crimson;
        break;
      default:
        stateColor = CyberColors.textMuted;
    }

    return Container(
      margin: const EdgeInsets.only(bottom: 10),
      padding: const EdgeInsets.all(13),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(
          color: c.state == 'LOGGED OUT'
              ? CyberColors.crimson.withValues(alpha: 0.65)
              : (c.state == 'RUNNING'
                  ? CyberColors.emerald.withValues(alpha: 0.55)
                  : (c.state == 'FROZEN' ? CyberColors.amber.withValues(alpha: 0.65) : CyberColors.border)),
        ),
      ),
      child: Row(
        children: [
          BadgedCloneIcon(
            iconBytes: c.iconBytes,
            slotNumber: c.slotNumber,
            badgeColor: paletteColor,
            size: 46,
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  c.username.isNotEmpty ? '${c.label} • @${c.username}' : c.label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: CyberColors.textPrimary,
                    fontWeight: FontWeight.w800,
                    fontSize: 14,
                  ),
                ),
                const SizedBox(height: 2),
                Text(
                  c.detail,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: stateColor,
                    fontSize: 11.5,
                    fontWeight: FontWeight.w600,
                  ),
                ),
                const SizedBox(height: 2),
                Text(
                  '${c.pkg}${c.versionName.isNotEmpty ? " • v${c.versionName}" : ""}${c.relaunchCount > 0 ? " • ${c.relaunchCount} rejoin(s)" : ""}',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: CyberColors.textMuted,
                    fontSize: 10.5,
                    fontFamily: 'monospace',
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(width: 8),
          CyberTag(text: c.state, color: stateColor),
        ],
      ),
    );
  }
}
