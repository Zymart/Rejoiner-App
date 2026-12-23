import 'package:flutter/material.dart';
import '../models/clone_models.dart';
import '../theme/cyber_theme.dart';
import 'cyber_chrome.dart';

/// Rejoiner tab & active Console-only view.
/// When running: displays PAUSE/RESUME + STOP side-by-side and a 2-column grid of
/// vertical account cards (username top-left, Roblox avatar top-center, status below).
class RejoinerTab extends StatelessWidget {
  final RejoinerStatusInfo status;
  final bool busy;
  final VoidCallback? onConfigure;
  final VoidCallback onToggleRejoiner;
  final VoidCallback onTogglePause;

  const RejoinerTab({
    super.key,
    required this.status,
    required this.busy,
    this.onConfigure,
    required this.onToggleRejoiner,
    required this.onTogglePause,
  });

  @override
  Widget build(BuildContext context) {
    final running = status.running;
    final paused = status.paused;
    final clones = status.clones;
    final onlineCount = clones.where((c) => c.isRunning).length;

    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 16, 16, 28),
      children: [
        _overview(onlineCount),
        const SizedBox(height: 12),
        if (!running) ...[
          _buildStartHeroButton(),
          if (onConfigure != null)
            TextButton.icon(
              onPressed: busy ? null : onConfigure,
              icon: const Icon(Icons.tune_rounded, size: 19),
              label: const Text('Game and script settings'),
              style: TextButton.styleFrom(foregroundColor: CyberColors.violet),
            ),
        ] else ...[
          Row(
            children: [
              Expanded(
                child: _buildActionButton(
                  label: paused ? 'Resume' : 'Pause',
                  icon: paused ? Icons.play_circle_filled_rounded : Icons.pause_circle_filled_rounded,
                  colors: paused
                      ? [CyberColors.emerald, const Color(0xFF43E4BD)]
                      : [CyberColors.amber, const Color(0xFFD97706)],
                  glow: paused ? CyberColors.emerald : CyberColors.amber,
                  onTap: busy ? null : onTogglePause,
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: _buildActionButton(
                  label: 'Stop',
                  icon: Icons.stop_circle_rounded,
                  colors: [const Color(0xFFFB7185), const Color(0xFFF97373)],
                  glow: CyberColors.crimson,
                  onTap: busy ? null : onToggleRejoiner,
                ),
              ),
            ],
          ),
        ],
        const SizedBox(height: 18),
        if (clones.isNotEmpty) ...[
          const Wrap(
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            spacing: 8,
            children: [
              Text('Accounts', style: TextStyle(color: CyberColors.textPrimary,
                  fontSize: 17, fontWeight: FontWeight.w800)),
              Text('Tap a card for details', style: TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
            ],
          ),
          const SizedBox(height: 10),
        ],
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
          _buildAccountGrid(clones),
      ],
    );
  }

  Widget _overview(int online) {
    final total = status.clones.length;
    final color = !status.running ? CyberColors.violet
        : status.paused ? CyberColors.amber : CyberColors.emerald;
    final phase = !status.running ? 'OFF' : status.paused ? 'PAUSED' : 'LIVE';
    return Container(
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(20),
        border: Border.all(color: color.withValues(alpha: 0.38)),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [Color.alphaBlend(color.withValues(alpha: 0.16), CyberColors.surface),
            CyberColors.surface],
        ),
      ),
      padding: const EdgeInsets.all(18),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(Icons.radar_rounded, color: color),
              const SizedBox(width: 8),
              const Expanded(child: Text('REJOINER CONSOLE',
                  style: TextStyle(color: CyberColors.textPrimary, fontSize: 12,
                      fontWeight: FontWeight.w800, letterSpacing: 1))),
              CyberTag(text: phase, color: color),
            ],
          ),
          const SizedBox(height: 18),
          Wrap(
            spacing: 12,
            runSpacing: 6,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              Text('$online/$total ONLINE', style: TextStyle(color: color,
                  fontSize: 21, fontWeight: FontWeight.w900)),
              if (status.running)
                Text('${status.totalRelaunches} relaunches',
                    style: const TextStyle(color: CyberColors.textSecondary, fontSize: 13)),
            ],
          ),
          const SizedBox(height: 10),
          LinearProgressIndicator(
            value: total == 0 ? 0 : online / total,
            color: color,
            backgroundColor: CyberColors.border,
            borderRadius: BorderRadius.circular(5),
            minHeight: 6,
            semanticsLabel: 'Online accounts',
          ),
          if (total > 0) ...[
            const SizedBox(height: 12),
            Text(!status.running ? 'Start with your saved game and script settings.'
                : status.paused ? 'Resume to continue checking accounts.'
                : 'Monitoring accounts for disconnects.',
                style: const TextStyle(color: CyberColors.textSecondary, fontSize: 13)),
          ],
        ],
      ),
    );
  }

  Widget _buildStartHeroButton() {
    return _buildActionButton(
      label: 'Start Rejoiner',
      icon: Icons.play_arrow_rounded,
      colors: [CyberColors.emerald, const Color(0xFF43E4BD)],
      glow: CyberColors.emerald,
      verticalPad: 16,
      fontSize: 17,
      onTap: busy ? null : onToggleRejoiner,
    );
  }

  Widget _buildActionButton({
    required String label,
    required IconData icon,
    required List<Color> colors,
    required Color glow,
    required VoidCallback? onTap,
    double verticalPad = 16,
    double fontSize = 13.5,
  }) {
    return Container(
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(16),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: colors,
        ),
        boxShadow: [
          BoxShadow(
            color: glow.withValues(alpha: 0.25),
            blurRadius: 18,
            offset: const Offset(0, 6),
          ),
        ],
      ),
      child: Material(
        color: Colors.transparent,
        child: InkWell(
          onTap: onTap,
          borderRadius: BorderRadius.circular(16),
          child: Padding(
            padding: EdgeInsets.symmetric(vertical: verticalPad, horizontal: 12),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                if (busy)
                  const SizedBox(
                    width: 18,
                    height: 18,
                    child: CircularProgressIndicator(strokeWidth: 2.4, color: CyberColors.bg),
                  )
                else
                  Icon(icon, color: CyberColors.bg, size: fontSize + 7),
                const SizedBox(width: 8),
                Flexible(
                  child: Text(
                    label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: CyberColors.bg,
                      fontSize: fontSize,
                      fontWeight: FontWeight.w900,
                      letterSpacing: 0.8,
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  /// Strictly 2 account cards per row, vertical portrait card layout.
  Widget _buildAccountGrid(List<RejoinerCloneStatus> clones) {
    final rows = <Widget>[];
    for (int i = 0; i < clones.length; i += 2) {
      final left = clones[i];
      final right = (i + 1) < clones.length ? clones[i + 1] : null;
      rows.add(
        Padding(
          padding: const EdgeInsets.only(bottom: 12),
          child: IntrinsicHeight(
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Expanded(child: _accountCard(left)),
                const SizedBox(width: 12),
                Expanded(child: right != null ? _accountCard(right) : const SizedBox.shrink()),
              ],
            ),
          ),
        ),
      );
    }
    return Column(children: rows);
  }

  void _showDetails(BuildContext context, RejoinerCloneStatus c) {
    final metrics = {
      'Game': c.targetGame.isEmpty ? 'Unspecified' : c.targetGame,
      'Ping': c.pingMs > 0 ? '${c.pingMs} ms' : 'Unavailable',
      'Memory': c.ramMb > 0 ? '${c.ramMb} MB' : 'Unavailable',
      'Relaunches': '${c.relaunchCount}',
      'Package': c.pkg,
    };
    showModalBottomSheet<void>(
      context: context,
      showDragHandle: true,
      backgroundColor: CyberColors.surface,
      builder: (context) => SafeArea(
        child: ListView(
          shrinkWrap: true,
          padding: const EdgeInsets.fromLTRB(22, 0, 22, 20),
          children: [
            Row(children: [
              Expanded(child: Text(c.username.isEmpty ? c.label : '@${c.username}',
                  style: const TextStyle(color: CyberColors.textPrimary, fontSize: 18,
                      fontWeight: FontWeight.w800))),
              IconButton(tooltip: 'Close', icon: const Icon(Icons.close_rounded),
                  onPressed: () => Navigator.pop(context)),
            ]),
            Text(c.state, style: const TextStyle(color: CyberColors.violet,
                fontWeight: FontWeight.w800)),
            const SizedBox(height: 6),
            Text(c.detail, style: const TextStyle(color: CyberColors.textPrimary, height: 1.4)),
            const Divider(height: 28, color: CyberColors.border),
            for (final entry in metrics.entries)
              Padding(
                padding: const EdgeInsets.symmetric(vertical: 8),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(entry.key, style: const TextStyle(color: CyberColors.textSecondary)),
                    const SizedBox(width: 16),
                    Expanded(child: Text(entry.value, textAlign: TextAlign.end,
                        style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w700))),
                  ],
                ),
              ),
          ],
        ),
      ),
    );
  }

  Widget _accountCard(RejoinerCloneStatus c) => Builder(
    builder: (context) => Semantics(
      button: true,
      child: InkWell(
        borderRadius: BorderRadius.circular(18),
        onTap: () => _showDetails(context, c),
        child: _buildVerticalAccountCard(c),
      ),
    ),
  );

  Widget _buildVerticalAccountCard(RejoinerCloneStatus c) {
    final paletteColor = CyberColors.slotPalette[(c.slotNumber - 1).clamp(0, CyberColors.slotPalette.length - 1)];
    final Color stateColor;
    switch (c.state) {
      case 'RUNNING':
        stateColor = CyberColors.emerald;
        break;
      case 'STARTING':
        stateColor = CyberColors.violet;
        break;
      case 'PAUSED':
      case 'BACKGROUND':
      case 'LOBBY':
      case 'KEY NEEDED':
      case 'FROZEN':
        stateColor = CyberColors.amber;
        break;
      case 'CRASHED':
      case 'DISCONNECTED':
      case 'LOGGED OUT':
        stateColor = CyberColors.crimson;
        break;
      default:
        stateColor = CyberColors.textMuted;
    }

    final displayName = c.username.isNotEmpty ? '@${c.username}' : c.label;

    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [Color.alphaBlend(stateColor.withValues(alpha: 0.11), CyberColors.surface),
            CyberColors.surface],
        ),
        borderRadius: BorderRadius.circular(18),
        border: Border.all(
          color: stateColor.withValues(alpha: 0.48),
          width: 1.2,
        ),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.center,
        children: [
          // Top-left username + subtle slot pill
          Row(
            children: [
              Expanded(
                child: Text(
                  displayName,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: CyberColors.textPrimary,
                    fontSize: 12.5,
                    fontWeight: FontWeight.w800,
                  ),
                ),
              ),
              const SizedBox(width: 4),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 2),
                decoration: BoxDecoration(
                  color: paletteColor.withValues(alpha: 0.16),
                  borderRadius: BorderRadius.circular(6),
                ),
                child: Text(
                  '#${c.slotNumber}',
                  style: TextStyle(
                    color: paletteColor,
                    fontSize: 9.5,
                    fontWeight: FontWeight.w900,
                    fontFamily: 'monospace',
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          // Centered Roblox Avatar
          Container(
            width: 78,
            height: 78,
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              color: CyberColors.bg,
              border: Border.all(color: stateColor.withValues(alpha: 0.8), width: 2.2),
              boxShadow: [
                BoxShadow(
                  color: stateColor.withValues(alpha: 0.18),
                  blurRadius: 14,
                ),
              ],
            ),
            child: ClipOval(
              child: c.avatarUrl.isNotEmpty
                  ? Image.network(
                      c.avatarUrl,
                      width: 78,
                      height: 78,
                      fit: BoxFit.cover,
                      errorBuilder: (_, __, ___) => _avatarFallback(c, paletteColor),
                    )
                  : _avatarFallback(c, paletteColor),
            ),
          ),
          const SizedBox(height: 12),
          // Status badge below avatar
          CyberTag(text: c.state, color: stateColor),
          const SizedBox(height: 6),
          Text(
            c.detail,
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            textAlign: TextAlign.center,
            style: TextStyle(
              color: CyberColors.textSecondary,
              fontSize: 12,
              fontWeight: FontWeight.w600,
            ),
          ),
          if (c.targetGame.isNotEmpty) ...[
            const SizedBox(height: 3),
            Text(
              c.targetGame,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              textAlign: TextAlign.center,
              style: const TextStyle(
                color: CyberColors.textMuted,
                fontSize: 10,
                fontFamily: 'monospace',
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _avatarFallback(RejoinerCloneStatus c, Color paletteColor) {
    if (c.iconBytes != null && c.iconBytes!.isNotEmpty) {
      return Image.memory(c.iconBytes!, width: 78, height: 78, fit: BoxFit.cover);
    }
    return Container(
      color: paletteColor.withValues(alpha: 0.12),
      alignment: Alignment.center,
      child: Icon(Icons.person_rounded, color: paletteColor, size: 38),
    );
  }
}
