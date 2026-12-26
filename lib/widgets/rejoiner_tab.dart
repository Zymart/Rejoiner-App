import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import '../models/clone_models.dart';
import '../models/live_state.dart';
import '../theme/cyber_theme.dart';
import 'cyber_chrome.dart';
import 'live_auto_click.dart';
import 'live_dashboard.dart';

/// Keep the original account cards unless the owner switches to live previews.
class RejoinerTab extends StatelessWidget {
  final RejoinerStatusInfo status;
  final bool busy;
  final VoidCallback onToggleRejoiner;
  final VoidCallback onTogglePause;
  final bool isOwner;
  final LiveState live;
  final ValueListenable<LiveState>? liveUpdates;
  final ValueChanged<bool>? onModeChanged;
  final ValueChanged<List<String>>? onUpgrade;
  final ValueChanged<String>? onLaunchLive;
  final LiveTouch? onLiveTouch;
  final LiveAutoClickController? autoClick;
  final LiveAutoTap? onAutoTap;
  final ValueChanged<String>? onRestartLive;
  final ValueChanged<String>? onStopLive;
  final ValueChanged<List<String>>? onRestartAllLive;
  final ValueChanged<List<String>>? onStopAllLive;
  final LiveMute? onMuteLive;
  final LiveMuteAll? onMuteAllLive;
  final LiveResize? onResizeLive;
  final LiveSendText? onSendTextLive;
  final LiveSendKey? onSendKeyLive;
  final ValueChanged<String?>? onFocusLive;
  final ValueChanged<bool>? onToggleEco;
  final ValueChanged<bool>? onWebPreview;

  const RejoinerTab({
    super.key,
    required this.status,
    required this.busy,
    required this.onToggleRejoiner,
    required this.onTogglePause,
    this.isOwner = false,
    this.live = const LiveState(),
    this.liveUpdates,
    this.onModeChanged,
    this.onUpgrade,
    this.onLaunchLive,
    this.onLiveTouch,
    this.autoClick,
    this.onAutoTap,
    this.onRestartLive,
    this.onStopLive,
    this.onRestartAllLive,
    this.onStopAllLive,
    this.onMuteLive,
    this.onMuteAllLive,
    this.onResizeLive,
    this.onSendTextLive,
    this.onSendKeyLive,
    this.onFocusLive,
    this.onToggleEco,
    this.onWebPreview,
  });

  @override
  Widget build(BuildContext context) {
    final updates = liveUpdates;
    if (updates == null) return _buildTab(live);
    return ValueListenableBuilder<LiveState>(
      valueListenable: updates,
      builder: (_, state, __) => _buildTab(state),
    );
  }

  Widget _buildTab(LiveState mode) {
    final running = status.running;
    final paused = status.paused;
    final clones = status.clones;
    final normal = clones.where((c) => c.isNormalClone).toList();
    final tools = autoClick;
    final onlineCount = clones.where((c) => c.isRunning).length;

    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 16, 16, 28),
      children: [
        if (!running)
          _buildStartHeroButton()
        else ...[
          Row(
            children: [
              const Icon(Icons.terminal_rounded, color: CyberColors.emerald, size: 18),
              const SizedBox(width: 7),
              const Expanded(
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  alignment: Alignment.centerLeft,
                  child: Text(
                    'REJOINER CONSOLE',
                    style: TextStyle(
                      color: CyberColors.textPrimary,
                      fontSize: 12.5,
                      fontWeight: FontWeight.w900,
                      letterSpacing: 1.1,
                    ),
                  ),
                ),
              ),
              const SizedBox(width: 6),
              CyberTag(
                text: paused ? 'PAUSED' : 'LIVE',
                color: paused ? CyberColors.amber : CyberColors.emerald,
              ),
              const SizedBox(width: 6),
              CyberTag(
                text: '$onlineCount/${clones.length} ONLINE',
                color: CyberColors.cyan,
              ),
            ],
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: _buildActionButton(
                  label: paused ? 'RESUME REJOIN' : 'PAUSE REJOIN',
                  icon: paused ? Icons.play_circle_filled_rounded : Icons.pause_circle_filled_rounded,
                  colors: paused
                      ? [CyberColors.emerald, CyberColors.cyan]
                      : [CyberColors.amber, const Color(0xFFD97706)],
                  glow: paused ? CyberColors.emerald : CyberColors.amber,
                  onTap: busy ? null : onTogglePause,
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: _buildActionButton(
                  label: 'STOP REJOINER',
                  icon: Icons.stop_circle_rounded,
                  colors: [CyberColors.crimson, const Color(0xFFB91C1C)],
                  glow: CyberColors.crimson,
                  onTap: busy ? null : onToggleRejoiner,
                ),
              ),
            ],
          ),
        ],
        if (tools != null && mode.enabled && onAutoTap != null) ...[
          const SizedBox(height: 12),
          LiveAutoClickTools(controller: tools, clones: normal),
        ],
        const SizedBox(height: 12),
        DashboardModeControl(
          key: ValueKey(isOwner),
          isOwner: isOwner,
          mode: mode,
          clones: clones,
          onChanged: busy || mode.updating ? null : onModeChanged,
          onUpgrade: busy ? null : onUpgrade,
          onRestart: busy ? null : onRestartLive,
          onStop: busy ? null : onStopLive,
          onRestartAll: busy ? null : onRestartAllLive,
          onStopAll: busy ? null : onStopAllLive,
          onMute: busy ? null : onMuteLive,
          onMuteAll: busy ? null : onMuteAllLive,
          onToggleEco: busy ? null : onToggleEco,
          onWebPreview: onWebPreview,
        ),
        const SizedBox(height: 12),
        if (!running) ...[
          Row(
            children: [
              const Text(
                'ACCOUNTS',
                style: TextStyle(
                  color: CyberColors.textSecondary,
                  fontSize: 11.5,
                  fontWeight: FontWeight.w800,
                  letterSpacing: 1.2,
                ),
              ),
              const SizedBox(width: 8),
              CyberTag(
                text: '$onlineCount/${clones.length} ONLINE',
                color: CyberColors.cyan,
              ),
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
              'No Roblox clones found yet.\nGo to the Cloner tab to create up to 9 clones for Live Dashboard.',
              textAlign: TextAlign.center,
              style: TextStyle(color: CyberColors.textSecondary, fontSize: 12.5, height: 1.5),
            ),
          )
        else
          LiveDashboard(
            clones: clones,
            feeds: mode.feeds,
            muted: mode.muted,
            ecoMode: mode.ecoMode,
            onLaunch: busy || mode.scanning ? null : onLaunchLive,
            onTouch: onLiveTouch,
            autoClick: tools,
            onAutoTap: busy || !mode.enabled || mode.updating ? null : onAutoTap,
            onRestart: busy ? null : onRestartLive,
            onStop: busy ? null : onStopLive,
            onMute: busy ? null : onMuteLive,
            onResize: onResizeLive,
            onSendText: onSendTextLive,
            onSendKey: onSendKeyLive,
            onFocusChanged: onFocusLive,
          ),
      ],
    );
  }

  Widget _buildStartHeroButton() {
    return Container(
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(22),
        gradient: const LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [Color(0xFF191D33), Color(0xFF0E1220)],
        ),
        border: Border.all(color: CyberColors.violet.withValues(alpha: 0.42), width: 1.2),
        boxShadow: [
          BoxShadow(
            color: CyberColors.violet.withValues(alpha: 0.18),
            blurRadius: 24,
            offset: const Offset(0, 10),
          ),
        ],
      ),
      padding: const EdgeInsets.all(14),
      child: Column(
        children: [
          _buildActionButton(
            label: 'START REJOINER',
            icon: Icons.play_arrow_rounded,
            colors: [CyberColors.violet, CyberColors.cyan],
            glow: CyberColors.violet,
            verticalPad: 20,
            fontSize: 17.5,
            onTap: busy ? null : onToggleRejoiner,
          ),
          const SizedBox(height: 10),
          const Wrap(
            alignment: WrapAlignment.center,
            spacing: 14,
            runSpacing: 6,
            children: [
              _MiniStatChip(icon: Icons.grid_view_rounded, label: 'Up to 9 Live', color: CyberColors.violet),
              _MiniStatChip(icon: Icons.eco_rounded, label: 'Eco 320p AFK', color: CyberColors.emerald),
              _MiniStatChip(icon: Icons.autorenew_rounded, label: '24/7 Guard', color: CyberColors.cyan),
            ],
          ),
        ],
      ),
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
                Expanded(child: _buildVerticalAccountCard(left)),
                const SizedBox(width: 12),
                Expanded(child: right != null ? _buildVerticalAccountCard(right) : const SizedBox.shrink()),
              ],
            ),
          ),
        ),
      );
    }
    return Column(children: rows);
  }

  Widget _buildVerticalAccountCard(RejoinerCloneStatus c) {
    final paletteColor = CyberColors.slotPalette[(c.slotNumber - 1).clamp(0, CyberColors.slotPalette.length - 1)];
    final Color stateColor;
    switch (c.state) {
      case 'RUNNING':
        stateColor = CyberColors.emerald;
        break;
      case 'STARTING':
        stateColor = CyberColors.cyan;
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
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(
          color: (c.state == 'LOGGED OUT' || c.state == 'CRASHED' || c.state == 'DISCONNECTED')
              ? CyberColors.crimson.withValues(alpha: 0.7)
              : (c.state == 'RUNNING'
                  ? CyberColors.emerald.withValues(alpha: 0.55)
                  : (c.state == 'PAUSED' || c.state == 'BACKGROUND' || c.state == 'LOBBY' || c.state == 'KEY NEEDED' || c.state == 'FROZEN'
                      ? CyberColors.amber.withValues(alpha: 0.6)
                      : CyberColors.border)),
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
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            textAlign: TextAlign.center,
            style: TextStyle(
              color: stateColor,
              fontSize: 11,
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

class _MiniStatChip extends StatelessWidget {
  final IconData icon;
  final String label;
  final Color color;
  const _MiniStatChip({required this.icon, required this.label, required this.color});

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Icon(icon, size: 12.5, color: color),
        const SizedBox(width: 4),
        Text(
          label,
          style: TextStyle(color: color.withValues(alpha: 0.92), fontSize: 10.5, fontWeight: FontWeight.w700),
        ),
      ],
    );
  }
}
