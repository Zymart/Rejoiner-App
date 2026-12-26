import 'package:flutter/material.dart';
import '../models/clone_models.dart';
import '../theme/cyber_theme.dart';
import 'cyber_chrome.dart';
import 'fullscreen_lite.dart';
import 'setup_rejoiner_sheet.dart';

/// Complete configuration tab for ReLife Rejoiner, Performance, Webhooks, and Updates.
class ConfigureTab extends StatefulWidget {
  final RejoinerConfig initialConfig;
  final String driveSourceUrl;
  final List<InstalledClone> clones;
  final Map<String, String> knownUsernames;
  final Future<void> Function(RejoinerConfig cfg, String driveUrl) onSave;
  final Future<void> Function(RejoinerConfig cfg, Map<String, String> keyEdits) onSetupSave;
  final Future<void> Function(String url) onTestWebhook;
  final Future<void> Function(String preset) onApplyGrid;
  final Future<void> Function() onGrantPermissions;
  final Future<void> Function() onCheckUpdates;
  final Future<void> Function()? onOptimizeDevice;
  final Future<void> Function()? onRestoreDevice;
  final VoidCallback? onOpenFileManager;

  const ConfigureTab({
    super.key,
    required this.initialConfig,
    required this.driveSourceUrl,
    required this.clones,
    this.knownUsernames = const {},
    required this.onSave,
    required this.onSetupSave,
    required this.onTestWebhook,
    required this.onApplyGrid,
    required this.onGrantPermissions,
    required this.onCheckUpdates,
    this.onOptimizeDevice,
    this.onRestoreDevice,
    this.onOpenFileManager,
  });

  @override
  State<ConfigureTab> createState() => _ConfigureTabState();
}

class _ConfigureTabState extends State<ConfigureTab> {
  late RejoinerConfig _cfg;
  late TextEditingController _webhookCtrl;
  late TextEditingController _driveCtrl;
  bool _saving = false;
  bool _testingWebhook = false;
  bool _optimizingDevice = false;

  @override
  void initState() {
    super.initState();
    _cfg = widget.initialConfig;
    _webhookCtrl = TextEditingController(text: _cfg.webhookUrl);
    _driveCtrl = TextEditingController(text: widget.driveSourceUrl);
  }

  @override
  void didUpdateWidget(covariant ConfigureTab oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.driveSourceUrl != widget.driveSourceUrl && _driveCtrl.text != widget.driveSourceUrl) {
      _driveCtrl.text = widget.driveSourceUrl;
    }
    if (oldWidget.initialConfig.savedScriptKeys != widget.initialConfig.savedScriptKeys ||
        oldWidget.initialConfig.targetPlaceId != widget.initialConfig.targetPlaceId ||
        oldWidget.initialConfig.privateServerUrl != widget.initialConfig.privateServerUrl ||
        oldWidget.initialConfig.perCloneTargets != widget.initialConfig.perCloneTargets ||
        oldWidget.initialConfig.joinLowPopServers != widget.initialConfig.joinLowPopServers ||
        oldWidget.initialConfig.potatoFFlagsEnabled != widget.initialConfig.potatoFFlagsEnabled ||
        oldWidget.initialConfig.targetFpsCap != widget.initialConfig.targetFpsCap ||
        oldWidget.initialConfig.startupGraceSec != widget.initialConfig.startupGraceSec ||
        oldWidget.initialConfig.wipeCacheBeforeLaunch != widget.initialConfig.wipeCacheBeforeLaunch ||
        oldWidget.initialConfig.slimCloneApk != widget.initialConfig.slimCloneApk ||
        oldWidget.initialConfig.gameMode != widget.initialConfig.gameMode ||
        oldWidget.initialConfig.scriptMode != widget.initialConfig.scriptMode ||
        oldWidget.initialConfig.perCloneScripts != widget.initialConfig.perCloneScripts ||
        oldWidget.initialConfig.customScript != widget.initialConfig.customScript ||
        oldWidget.initialConfig.scripts != widget.initialConfig.scripts) {
      _cfg = widget.initialConfig;
    }
  }

  Future<void> _openSetupWizard() async {
    final result = await showModalBottomSheet<SetupResult>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => SetupRejoinerSheet(
        initialConfig: _cfg.copyWith(
          webhookUrl: _webhookCtrl.text.trim(),
        ),
        clones: widget.clones,
        knownUsernames: widget.knownUsernames,
      ),
    );
    if (result == null || !mounted) return;
    await widget.onSetupSave(result.config, result.keyEdits);
  }

  @override
  void dispose() {
    _webhookCtrl.dispose();
    _driveCtrl.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    if (_saving) return;
    setState(() => _saving = true);
    try {
      final next = _cfg.copyWith(
        webhookUrl: _webhookCtrl.text.trim(),
      );
      await widget.onSave(next, _driveCtrl.text.trim());
      if (mounted) setState(() => _cfg = next);
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  String _setupSummaryText() {
    final gamePart = _cfg.gameMode == 'different'
        ? 'Per-clone games (${widget.clones.length})'
        : (_cfg.targetGameName.isNotEmpty
            ? _cfg.targetGameName
            : (_cfg.targetPlaceId.isNotEmpty
                ? 'Place ${_cfg.targetPlaceId}'
                : (_cfg.privateServerUrl.isNotEmpty ? 'Custom link' : 'Pick game')));
    final lowPopPart = _cfg.joinLowPopServers ? ' • Low-pop' : '';
    final deltaCount = widget.clones.where((c) => c.isDelta).length;
    if (deltaCount == 0 && widget.clones.isNotEmpty) return '$gamePart$lowPopPart';
    final scriptPart = _cfg.scriptMode == 'different'
        ? ' • Per-clone scripts ($deltaCount)'
        : (_cfg.scripts.isEmpty
            ? ''
            : ' • ${_cfg.scripts.keys.map((id) => id.toUpperCase()).join(" + ")}');
    return '$gamePart$lowPopPart$scriptPart';
  }

  @override
  Widget build(BuildContext context) {
    return ListView(
      padding: const EdgeInsets.fromLTRB(18, 18, 18, 44),
      children: [
        Container(
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(18),
            gradient: const LinearGradient(
              begin: Alignment.topLeft,
              end: Alignment.bottomRight,
              colors: [CyberColors.emerald, CyberColors.cyan],
            ),
            boxShadow: [
              BoxShadow(
                color: CyberColors.emerald.withValues(alpha: 0.25),
                blurRadius: 18,
                offset: const Offset(0, 6),
              ),
            ],
          ),
          child: Material(
            color: Colors.transparent,
            child: InkWell(
              onTap: _openSetupWizard,
              borderRadius: BorderRadius.circular(18),
              child: Padding(
                padding: const EdgeInsets.symmetric(vertical: 18, horizontal: 18),
                child: Row(
                  children: [
                    Container(
                      padding: const EdgeInsets.all(10),
                      decoration: BoxDecoration(
                        color: CyberColors.bg.withValues(alpha: 0.16),
                        borderRadius: BorderRadius.circular(12),
                      ),
                      child: const Icon(Icons.terminal_rounded, color: CyberColors.bg, size: 24),
                    ),
                    const SizedBox(width: 14),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const Text(
                            'SETUP REJOINER',
                            style: TextStyle(
                              color: CyberColors.bg,
                              fontSize: 16,
                              fontWeight: FontWeight.w900,
                              letterSpacing: 0.9,
                            ),
                          ),
                          const SizedBox(height: 2),
                          Text(
                            _setupSummaryText(),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              color: CyberColors.bg.withValues(alpha: 0.85),
                              fontSize: 11.5,
                              fontWeight: FontWeight.w700,
                            ),
                          ),
                        ],
                      ),
                    ),
                    const Icon(Icons.arrow_forward_ios_rounded, color: CyberColors.bg, size: 18),
                  ],
                ),
              ),
            ),
          ),
        ),
        if (widget.onOpenFileManager != null) ...[
          const SizedBox(height: 12),
          Container(
            decoration: BoxDecoration(
              color: CyberColors.surface.withValues(alpha: 0.94),
              borderRadius: BorderRadius.circular(16),
              border: Border.all(color: CyberColors.cyan.withValues(alpha: 0.5)),
            ),
            child: Material(
              color: Colors.transparent,
              child: InkWell(
                onTap: widget.onOpenFileManager,
                borderRadius: BorderRadius.circular(16),
                child: Padding(
                  padding: const EdgeInsets.symmetric(vertical: 14, horizontal: 16),
                  child: Row(
                    children: [
                      Container(
                        padding: const EdgeInsets.all(9),
                        decoration: BoxDecoration(
                          color: CyberColors.cyan.withValues(alpha: 0.14),
                          borderRadius: BorderRadius.circular(11),
                        ),
                        child: const Icon(Icons.folder_special_rounded, color: CyberColors.cyan, size: 22),
                      ),
                      const SizedBox(width: 13),
                      const Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              'FILE MANAGER (ROOT)',
                              style: TextStyle(
                                color: CyberColors.textPrimary,
                                fontSize: 14,
                                fontWeight: FontWeight.w900,
                                letterSpacing: 0.7,
                              ),
                            ),
                            SizedBox(height: 2),
                            Text(
                              'Full MT/ZArchiver root browser, ZIP/APK tools, editor & Delta sync',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(color: CyberColors.textSecondary, fontSize: 11.5),
                            ),
                          ],
                        ),
                      ),
                      const Icon(Icons.arrow_forward_ios_rounded, color: CyberColors.cyan, size: 16),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ],
        const SizedBox(height: 16),
        _sectionCard(
          icon: Icons.shield_rounded,
          title: 'REJOINER PROTECTION & TIMING',
          accent: CyberColors.emerald,
          children: [
            _switchTile(
              title: 'Auto-Relaunch Crashed Clones',
              subtitle: 'Rejoins only closed/crashed clones without touching healthy ones',
              value: _cfg.autoRelaunchCrashed,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(autoRelaunchCrashed: v)),
            ),
            _switchTile(
              title: 'Anti-Freeze CPU Guard',
              subtitle: 'Kills & relaunches a clone if its CPU stalls 3 checks in a row',
              value: _cfg.antiFreezeEnabled,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(antiFreezeEnabled: v)),
            ),
            _switchTile(
              title: 'Join Low-Population Servers',
              subtitle: 'Auto-joins the least crowded public server for lower lag (keeps private/VIP links)',
              value: _cfg.joinLowPopServers,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(joinLowPopServers: v)),
            ),
            _switchTile(
              title: 'Auto-Start on Device Boot',
              subtitle: 'Resumes monitoring automatically after UGPhone / phone restart',
              value: _cfg.autoStartOnBoot,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(autoStartOnBoot: v)),
            ),
            const Divider(color: CyberColors.border, height: 22),
            _sliderTile(
              label: 'Launch Stagger Delay (Anti-Lag)',
              valueLabel: '${_cfg.staggerDelaySec}s',
              value: _cfg.staggerDelaySec.toDouble(),
              min: 5,
              max: 60,
              divisions: 11,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(staggerDelaySec: v.round())),
            ),
            _sliderTile(
              label: 'Startup Load Grace Period',
              valueLabel: _cfg.startupGraceSec % 60 == 0
                  ? '${_cfg.startupGraceSec ~/ 60} min'
                  : '${_cfg.startupGraceSec ~/ 60}m ${_cfg.startupGraceSec % 60}s',
              value: _cfg.startupGraceSec.toDouble(),
              min: 45,
              max: 900,
              divisions: 57,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(startupGraceSec: v.round())),
            ),
            const Text(
              'Allows time for the first ping on slow launches. Confirmed crashes and disconnects can still retry sooner.',
              style: TextStyle(color: CyberColors.textSecondary, fontSize: 12, height: 1.4),
            ),
            _sliderTile(
              label: 'Monitor Check Interval',
              valueLabel: '${_cfg.checkIntervalSec}s',
              value: _cfg.checkIntervalSec.toDouble(),
              min: 10,
              max: 60,
              divisions: 10,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(checkIntervalSec: v.round())),
            ),
          ],
        ),
        const SizedBox(height: 14),
        _sectionCard(
          icon: Icons.tune_rounded,
          title: 'PERFORMANCE & PERMISSIONS',
          accent: CyberColors.violet,
          children: [
            const FullscreenLiteButton.expanded(),
            const SizedBox(height: 6),
            const Text(
              'Playing from your home screen? Preview a lower phone resolution before opening Roblox or a clone.',
              style: TextStyle(color: CyberColors.textSecondary, fontSize: 12, height: 1.4),
            ),
            const SizedBox(height: 12),
            _switchTile(
              title: 'Low-Lag FPS Optimization',
              subtitle: 'Starts games at LITE (512×288) on low-RAM or 4 GB phones and FAST (640×360) on others. Change quality in Live.',
              value: _cfg.fpsOptimization,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(fpsOptimization: v)),
            ),
            _switchTile(
              title: 'Potato FFlags (ClientAppSettings.json)',
              subtitle: _cfg.potatoFFlagsEnabled && _cfg.targetFpsCap < 30
                  ? 'Your ${_cfg.targetFpsCap} FPS limit can make fullscreen Delta clones look choppy. Try 30 FPS or turn this off.'
                  : 'Requests lower graphics settings and an FPS cap for Delta clones, including fullscreen.',
              value: _cfg.potatoFFlagsEnabled,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(potatoFFlagsEnabled: v)),
            ),
            if (_cfg.potatoFFlagsEnabled)
              _sliderTile(
                label: 'Target FPS Cap (FFlags)',
                valueLabel: '${_cfg.targetFpsCap} FPS',
                value: _cfg.targetFpsCap.toDouble(),
                min: 5,
                max: 60,
                divisions: 11,
                onChanged: (v) => setState(() => _cfg = _cfg.copyWith(targetFpsCap: v.round())),
              ),
            _switchTile(
              title: 'Wipe Cache & Logs Before Launch',
              subtitle: 'Clear cache and logs before opening Delta clones. Leave off to reuse cached files.',
              value: _cfg.wipeCacheBeforeLaunch,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(wipeCacheBeforeLaunch: v)),
            ),
            _switchTile(
              title: 'Slim Clone APKs (1 ABI + Lite Assets)',
              subtitle: 'Strips unused CPU ABIs & slims skybox/terrain textures & WAV sounds when cloning',
              value: _cfg.slimCloneApk,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(slimCloneApk: v)),
            ),
            _switchTile(
              title: 'Keep Service Awake',
              subtitle: 'Holds partial wake lock while Rejoiner is active',
              value: _cfg.keepAwake,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(keepAwake: v)),
            ),
            if (widget.onOptimizeDevice != null) ...[
              const SizedBox(height: 10),
              Row(
                children: [
                  Expanded(
                    flex: 3,
                    child: OutlinedButton.icon(
                      onPressed: _optimizingDevice
                          ? null
                          : () async {
                              setState(() => _optimizingDevice = true);
                              try {
                                await widget.onOptimizeDevice!();
                              } finally {
                                if (mounted) setState(() => _optimizingDevice = false);
                              }
                            },
                      style: OutlinedButton.styleFrom(
                        side: BorderSide(color: CyberColors.cyan.withValues(alpha: 0.65)),
                        foregroundColor: CyberColors.cyan,
                        padding: const EdgeInsets.symmetric(vertical: 12, horizontal: 10),
                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                      ),
                      icon: _optimizingDevice
                          ? const SizedBox(
                              width: 15,
                              height: 15,
                              child: CircularProgressIndicator(strokeWidth: 2, color: CyberColors.cyan),
                            )
                          : const Icon(Icons.rocket_launch_rounded, size: 17),
                      label: Text(
                        _optimizingDevice ? 'Optimizing...' : 'Boost RAM (Disable Play Bloat)',
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(fontWeight: FontWeight.w800, fontSize: 11.5),
                      ),
                    ),
                  ),
                  if (widget.onRestoreDevice != null) ...[
                    const SizedBox(width: 8),
                    Expanded(
                      child: OutlinedButton(
                        onPressed: _optimizingDevice
                            ? null
                            : () async {
                                setState(() => _optimizingDevice = true);
                                try {
                                  await widget.onRestoreDevice!();
                                } finally {
                                  if (mounted) setState(() => _optimizingDevice = false);
                                }
                              },
                        style: OutlinedButton.styleFrom(
                          side: BorderSide(color: CyberColors.border),
                          foregroundColor: CyberColors.textSecondary,
                          padding: const EdgeInsets.symmetric(vertical: 12, horizontal: 6),
                          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                        ),
                        child: const Text(
                          'Restore',
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(fontWeight: FontWeight.w800, fontSize: 11.5),
                        ),
                      ),
                    ),
                  ],
                ],
              ),
            ],
            const SizedBox(height: 10),
            SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: widget.onGrantPermissions,
                style: OutlinedButton.styleFrom(
                  side: BorderSide(color: CyberColors.emerald.withValues(alpha: 0.55)),
                  foregroundColor: CyberColors.emerald,
                  padding: const EdgeInsets.symmetric(vertical: 12),
                  shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                ),
                icon: const Icon(Icons.admin_panel_settings_rounded, size: 18),
                label: const Text('Grant Root / Overlay / Battery Whitelist', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12)),
              ),
            ),
          ],
        ),
        const SizedBox(height: 14),
        _sectionCard(
          icon: Icons.webhook_rounded,
          title: 'DISCORD WEBHOOK ALERTS',
          accent: CyberColors.magenta,
          children: [
            _switchTile(
              title: 'Send Rejoin & Status Alerts',
              subtitle: 'Posts Start, Stop, Crash & Relaunch notifications to Discord',
              value: _cfg.webhookEnabled,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(webhookEnabled: v)),
            ),
            const SizedBox(height: 8),
            TextField(
              controller: _webhookCtrl,
              style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 12),
              decoration: const InputDecoration(
                labelText: 'Discord Webhook URL',
                hintText: 'https://discord.com/api/webhooks/...',
                prefixIcon: Icon(Icons.notifications_active_rounded, color: CyberColors.textMuted, size: 19),
              ),
            ),
            const SizedBox(height: 10),
            Align(
              alignment: Alignment.centerRight,
              child: OutlinedButton.icon(
                onPressed: _testingWebhook
                    ? null
                    : () async {
                        setState(() => _testingWebhook = true);
                        try {
                          await widget.onTestWebhook(_webhookCtrl.text.trim());
                        } finally {
                          if (mounted) setState(() => _testingWebhook = false);
                        }
                      },
                style: OutlinedButton.styleFrom(
                  side: BorderSide(color: CyberColors.magenta.withValues(alpha: 0.6)),
                  foregroundColor: CyberColors.magenta,
                  shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                ),
                icon: _testingWebhook
                    ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2, color: CyberColors.magenta))
                    : const Icon(Icons.send_rounded, size: 16),
                label: const Text('Test Webhook', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12)),
              ),
            ),
          ],
        ),
        const SizedBox(height: 14),
        _sectionCard(
          icon: Icons.system_update_rounded,
          title: 'DELTA APK & AUTO-UPDATE',
          accent: CyberColors.amber,
          children: [
            _switchTile(
              title: 'Auto-Update Delta Clones',
              subtitle: 'Downloads new Drive APKs for Delta slots only.',
              value: _cfg.autoUpdateClones,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(autoUpdateClones: v)),
            ),
            const SizedBox(height: 8),
            TextField(
              controller: _driveCtrl,
              style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 12),
              decoration: const InputDecoration(
                labelText: 'Google Drive Folder / APK Link',
                hintText: 'https://drive.google.com/drive/folders/...',
                prefixIcon: Icon(Icons.add_to_drive_rounded, color: CyberColors.textMuted, size: 19),
              ),
            ),
            const SizedBox(height: 10),
            Align(
              alignment: Alignment.centerRight,
              child: TextButton.icon(
                onPressed: widget.onCheckUpdates,
                icon: const Icon(Icons.refresh_rounded, size: 17, color: CyberColors.amber),
                label: const Text('Check Updates Now', style: TextStyle(color: CyberColors.amber, fontWeight: FontWeight.w800, fontSize: 12)),
              ),
            ),
          ],
        ),
        const SizedBox(height: 20),
        SizedBox(
          width: double.infinity,
          child: ElevatedButton.icon(
            onPressed: _saving ? null : _save,
            style: ElevatedButton.styleFrom(
              backgroundColor: CyberColors.cyan,
              foregroundColor: CyberColors.bg,
              padding: const EdgeInsets.symmetric(vertical: 16),
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
            ),
            icon: _saving
                ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2.4, color: CyberColors.bg))
                : const Icon(Icons.save_rounded, size: 20),
            label: Text(
              _saving ? 'SAVING SETTINGS...' : 'SAVE CONFIGURATION',
              style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 14, letterSpacing: 0.9),
            ),
          ),
        ),
      ],
    );
  }

  Widget _sectionCard({
    required IconData icon,
    required String title,
    required Color accent,
    required List<Widget> children,
  }) {
    return Container(
      padding: const EdgeInsets.all(15),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: CyberColors.border),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(icon, color: accent, size: 18),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  title,
                  style: TextStyle(
                    color: accent,
                    fontSize: 11.5,
                    fontWeight: FontWeight.w900,
                    letterSpacing: 1.0,
                  ),
                ),
              ),
              CyberTag(text: 'LIVE', color: accent),
            ],
          ),
          const SizedBox(height: 14),
          ...children,
        ],
      ),
    );
  }

  Widget _switchTile({
    required String title,
    required String subtitle,
    required bool value,
    required ValueChanged<bool> onChanged,
  }) {
    return Material(
      type: MaterialType.transparency,
      child: SwitchListTile(
        contentPadding: EdgeInsets.zero,
        activeColor: CyberColors.cyan,
        title: Text(title, style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w700)),
        subtitle: Text(subtitle, style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.5)),
        value: value,
        onChanged: onChanged,
      ),
    );
  }

  Widget _sliderTile({
    required String label,
    required String valueLabel,
    required double value,
    required double min,
    required double max,
    required int divisions,
    required ValueChanged<double> onChanged,
  }) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 4),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(label, style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5, fontWeight: FontWeight.w700)),
              ),
              Text(valueLabel, style: const TextStyle(color: CyberColors.cyan, fontFamily: 'monospace', fontWeight: FontWeight.w800, fontSize: 12)),
            ],
          ),
          Slider(
            value: value.clamp(min, max),
            min: min,
            max: max,
            divisions: divisions,
            activeColor: CyberColors.cyan,
            inactiveColor: CyberColors.border,
            onChanged: onChanged,
          ),
        ],
      ),
    );
  }
}
