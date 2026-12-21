import 'package:flutter/material.dart';
import '../models/clone_models.dart';
import '../services/cloner_bridge.dart';
import '../theme/cyber_theme.dart';
import '../widgets/cyber_chrome.dart';

class FleetScreen extends StatelessWidget {
  final SystemReadiness? readiness;
  final List<InstalledClone> clones;
  final bool loading;
  final VoidCallback onRefresh;
  final VoidCallback onOpenStudio;
  final void Function(String msg, {bool error}) onSnack;

  const FleetScreen({
    super.key,
    required this.readiness,
    required this.clones,
    required this.loading,
    required this.onRefresh,
    required this.onOpenStudio,
    required this.onSnack,
  });

  @override
  Widget build(BuildContext context) {
    final runningCount = clones.where((c) => c.isRunning).length;
    final totalRamMb = clones.fold<int>(0, (acc, c) => acc + c.ramMb);

    return RefreshIndicator(
      color: CyberColors.cyan,
      backgroundColor: CyberColors.surface,
      onRefresh: () async => onRefresh(),
      child: ListView(
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 100),
        children: [
          _buildTelemetryHero(runningCount, totalRamMb),
          const SizedBox(height: 14),
          _buildGridQuickBar(),
          const SizedBox(height: 18),
          Row(
            children: [
              const Text(
                'INSTALLED ROBLOX CLONES',
                style: TextStyle(
                  color: CyberColors.textSecondary,
                  fontSize: 11.5,
                  fontWeight: FontWeight.w800,
                  letterSpacing: 1.2,
                ),
              ),
              const SizedBox(width: 8),
              CyberTag(text: '${clones.length} SLOTS', color: CyberColors.cyan),
              const Spacer(),
              TextButton.icon(
                onPressed: loading ? null : onRefresh,
                icon: const Icon(Icons.refresh_rounded, size: 16, color: CyberColors.cyan),
                label: const Text('Scan', style: TextStyle(color: CyberColors.cyan, fontSize: 12)),
              ),
            ],
          ),
          const SizedBox(height: 8),
          if (loading && clones.isEmpty)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 42),
              child: Center(child: CircularProgressIndicator(color: CyberColors.cyan)),
            )
          else if (clones.isEmpty)
            _buildEmptyState()
          else
            ...clones.map(_buildCloneCard),
        ],
      ),
    );
  }

  Widget _buildTelemetryHero(int runningCount, int totalRamMb) {
    final r = readiness;
    return Container(
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(20),
        gradient: const LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [Color(0xFF0D162B), Color(0xFF151231)],
        ),
        border: Border.all(color: CyberColors.cyan.withValues(alpha: 0.35)),
        boxShadow: [
          BoxShadow(
            color: CyberColors.cyan.withValues(alpha: 0.08),
            blurRadius: 18,
            offset: const Offset(0, 6),
          ),
        ],
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(Icons.hub_rounded, color: CyberColors.cyan, size: 20),
              const SizedBox(width: 8),
              const Text(
                'DELTA CLONER COMMAND',
                style: TextStyle(
                  color: CyberColors.textPrimary,
                  fontWeight: FontWeight.w800,
                  fontSize: 14,
                  letterSpacing: 0.9,
                ),
              ),
              const Spacer(),
              CyberTag(
                text: r?.root == true ? 'ROOT SU' : 'STANDARD MODE',
                color: r?.root == true ? CyberColors.emerald : CyberColors.amber,
                icon: r?.root == true ? Icons.verified_user_rounded : Icons.shield_outlined,
              ),
            ],
          ),
          const SizedBox(height: 14),
          Row(
            children: [
              _statTile('CLONES', '${clones.length}', CyberColors.cyan),
              const SizedBox(width: 10),
              _statTile('ACTIVE NOW', '$runningCount', runningCount > 0 ? CyberColors.emerald : CyberColors.textMuted),
              const SizedBox(width: 10),
              _statTile('LIVE RAM', '${totalRamMb}MB', totalRamMb > 0 ? CyberColors.violet : CyberColors.textMuted),
            ],
          ),
          if (r != null) ...[
            const SizedBox(height: 12),
            Wrap(
              spacing: 8,
              runSpacing: 6,
              children: [
                CyberTag(
                  text: r.overlay ? 'OVERLAY READY' : 'ALLOW OVERLAY',
                  color: r.overlay ? CyberColors.emerald : CyberColors.crimson,
                  icon: Icons.layers_rounded,
                ),
                CyberTag(
                  text: '${r.screenW}x${r.screenH} @ ${r.densityDpi}dpi',
                  color: CyberColors.violet,
                  icon: Icons.fit_screen_rounded,
                ),
                if (r.deltaExists)
                  CyberTag(
                    text: r.deltaLicensed ? 'DELTA KEYED' : 'DELTA FOLDER',
                    color: r.deltaLicensed ? CyberColors.cyan : CyberColors.amber,
                    icon: Icons.bolt_rounded,
                  ),
              ],
            ),
          ],
        ],
      ),
    );
  }

  Widget _statTile(String label, String value, Color accent) {
    return Expanded(
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
        decoration: BoxDecoration(
          color: CyberColors.bg.withValues(alpha: 0.65),
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: accent.withValues(alpha: 0.3)),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              label,
              style: const TextStyle(color: CyberColors.textMuted, fontSize: 9.5, fontWeight: FontWeight.w700, letterSpacing: 0.7),
            ),
            const SizedBox(height: 2),
            Text(
              value,
              style: TextStyle(color: accent, fontSize: 18, fontWeight: FontWeight.w900, fontFamily: 'monospace'),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildGridQuickBar() {
    final pkgs = clones.map((c) => c.pkg).toList();
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: CyberColors.border),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text(
            'FLOATING WINDOW GRID LAUNCHER',
            style: TextStyle(color: CyberColors.textSecondary, fontSize: 10.5, fontWeight: FontWeight.w700, letterSpacing: 1.0),
          ),
          const SizedBox(height: 10),
          SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            child: Row(
              children: [
                _gridBtn('2×2 Grid', Icons.grid_view_rounded, CyberColors.cyan, () async {
                  if (pkgs.isEmpty) return;
                  final n = await ClonerBridge.applyGridPreset(pkgs, '2x2');
                  onSnack('Launched $n clone(s) in 2×2 Floating Grid');
                  onRefresh();
                }),
                const SizedBox(width: 8),
                _gridBtn('1×2 Split', Icons.view_column_rounded, CyberColors.violet, () async {
                  if (pkgs.isEmpty) return;
                  final n = await ClonerBridge.applyGridPreset(pkgs, '1x2');
                  onSnack('Launched $n clone(s) in 1×2 Split View');
                  onRefresh();
                }),
                const SizedBox(width: 8),
                _gridBtn('3×2 Hex', Icons.apps_rounded, CyberColors.magenta, () async {
                  if (pkgs.isEmpty) return;
                  final n = await ClonerBridge.applyGridPreset(pkgs, '3x2');
                  onSnack('Launched $n clone(s) in 3×2 Floating Grid');
                  onRefresh();
                }),
                const SizedBox(width: 8),
                _gridBtn('Kill All', Icons.power_settings_new_rounded, CyberColors.crimson, () async {
                  if (pkgs.isEmpty) return;
                  final n = await ClonerBridge.killAllClones(pkgs);
                  onSnack('Stopped $n running clone(s)');
                  onRefresh();
                }),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _gridBtn(String label, IconData icon, Color accent, Future<void> Function() onTap) {
    return Material(
      color: accent.withValues(alpha: 0.12),
      borderRadius: BorderRadius.circular(11),
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(11),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(11),
            border: Border.all(color: accent.withValues(alpha: 0.45)),
          ),
          child: Row(
            children: [
              Icon(icon, size: 15, color: accent),
              const SizedBox(width: 6),
              Text(label, style: TextStyle(color: accent, fontSize: 12, fontWeight: FontWeight.w700)),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildCloneCard(InstalledClone clone) {
    final slotColor = CyberColors.slotPalette[(clone.slotNumber - 1).clamp(0, CyberColors.slotPalette.length - 1)];
    return Container(
      margin: const EdgeInsets.only(bottom: 12),
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(
          color: clone.isRunning ? CyberColors.emerald.withValues(alpha: 0.55) : CyberColors.border,
          width: clone.isRunning ? 1.3 : 1.0,
        ),
      ),
      child: Column(
        children: [
          Row(
            children: [
              BadgedCloneIcon(
                iconBytes: clone.iconBytes,
                slotNumber: clone.slotNumber,
                badgeColor: slotColor,
                size: 54,
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Flexible(
                          child: Text(
                            clone.label,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 15),
                          ),
                        ),
                        const SizedBox(width: 6),
                        if (clone.isDelta) const CyberTag(text: 'DELTA', color: CyberColors.cyan),
                      ],
                    ),
                    const SizedBox(height: 3),
                    Text(
                      '${clone.pkg}  •  v${clone.versionName}',
                      style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.5, fontFamily: 'monospace'),
                    ),
                    const SizedBox(height: 6),
                    Wrap(
                      spacing: 6,
                      runSpacing: 4,
                      children: [
                        CyberTag(
                          text: clone.isRunning ? 'RUNNING • ${clone.ramMb}MB' : 'IDLE',
                          color: clone.isRunning ? CyberColors.emerald : CyberColors.textMuted,
                          icon: clone.isRunning ? Icons.circle : Icons.pause_circle_outline,
                        ),
                        if (clone.floatingEnabled)
                          const CyberTag(text: 'FLOATING', color: CyberColors.violet, icon: Icons.picture_in_picture_alt_rounded),
                        if (clone.bounds != null)
                          CyberTag(
                            text: '${clone.bounds!.width.toInt()}×${clone.bounds!.height.toInt()}',
                            color: CyberColors.amber,
                          ),
                      ],
                    ),
                  ],
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: ElevatedButton.icon(
                  onPressed: () async {
                    final ok = await ClonerBridge.launchClone(clone.pkg);
                    onSnack(ok ? 'Launched ${clone.label}' : 'Could not launch ${clone.pkg}', error: !ok);
                    onRefresh();
                  },
                  style: ElevatedButton.styleFrom(
                    backgroundColor: slotColor,
                    foregroundColor: CyberColors.bg,
                    padding: const EdgeInsets.symmetric(vertical: 10),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(11)),
                  ),
                  icon: const Icon(Icons.play_arrow_rounded, size: 18),
                  label: const Text('Launch Floating', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12.5)),
                ),
              ),
              const SizedBox(width: 8),
              _iconAction(Icons.stop_rounded, CyberColors.amber, 'Stop', () async {
                await ClonerBridge.stopClone(clone.pkg);
                onSnack('Stopped ${clone.label}');
                onRefresh();
              }),
              const SizedBox(width: 6),
              _iconAction(Icons.cleaning_services_rounded, CyberColors.cyan, 'Wipe Cache', () async {
                await ClonerBridge.clearCloneCache(clone.pkg);
                onSnack('Cleared cache for ${clone.label}');
              }),
              const SizedBox(width: 6),
              _iconAction(Icons.delete_outline_rounded, CyberColors.crimson, 'Uninstall', () async {
                await ClonerBridge.uninstallClone(clone.pkg);
                onSnack('Uninstall requested for ${clone.label}');
                onRefresh();
              }),
            ],
          ),
        ],
      ),
    );
  }

  Widget _iconAction(IconData icon, Color color, String tooltip, Future<void> Function() onTap) {
    return Tooltip(
      message: tooltip,
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(11),
        child: Container(
          padding: const EdgeInsets.all(10),
          decoration: BoxDecoration(
            color: color.withValues(alpha: 0.12),
            borderRadius: BorderRadius.circular(11),
            border: Border.all(color: color.withValues(alpha: 0.35)),
          ),
          child: Icon(icon, size: 18, color: color),
        ),
      ),
    );
  }

  Widget _buildEmptyState() {
    return Container(
      padding: const EdgeInsets.all(24),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(20),
        border: Border.all(color: CyberColors.border),
      ),
      child: Column(
        children: [
          Icon(Icons.layers_clear_rounded, size: 48, color: CyberColors.cyan.withValues(alpha: 0.7)),
          const SizedBox(height: 12),
          const Text(
            'No Cloned Roblox Slots Yet',
            style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 16),
          ),
          const SizedBox(height: 6),
          const Text(
            'Open Cloner Studio to clone Roblox Delta into floating slots (clienv, clienw, clienx, clieny) with custom badges & built-in floating windows.',
            textAlign: TextAlign.center,
            style: TextStyle(color: CyberColors.textSecondary, fontSize: 12.5, height: 1.4),
          ),
          const SizedBox(height: 16),
          ElevatedButton.icon(
            onPressed: onOpenStudio,
            style: ElevatedButton.styleFrom(
              backgroundColor: CyberColors.cyan,
              foregroundColor: CyberColors.bg,
              padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 12),
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
            ),
            icon: const Icon(Icons.add_box_rounded, size: 18),
            label: const Text('Open Cloner Studio', style: TextStyle(fontWeight: FontWeight.w800)),
          ),
        ],
      ),
    );
  }
}
