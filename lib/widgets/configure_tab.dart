import 'package:flutter/material.dart';
import '../models/clone_models.dart';
import '../theme/cyber_theme.dart';
import 'cyber_chrome.dart';
import 'setup_rejoiner_sheet.dart';

/// Complete configuration tab for ReLife Rejoiner, Performance, Webhooks, and Updates.
class ConfigureTab extends StatefulWidget {
  final RejoinerConfig initialConfig;
  final String driveSourceUrl;
  final List<InstalledClone> clones;
  final Map<String, String> knownUsernames;
  final Future<void> Function(RejoinerConfig cfg, String driveUrl) onSave;
  final Future<void> Function(RejoinerConfig cfg) onSetupSaveAndStart;
  final Future<void> Function(String url) onTestWebhook;
  final Future<void> Function(String preset) onApplyGrid;
  final Future<void> Function() onGrantPermissions;
  final Future<void> Function() onCheckUpdates;

  const ConfigureTab({
    super.key,
    required this.initialConfig,
    required this.driveSourceUrl,
    required this.clones,
    this.knownUsernames = const {},
    required this.onSave,
    required this.onSetupSaveAndStart,
    required this.onTestWebhook,
    required this.onApplyGrid,
    required this.onGrantPermissions,
    required this.onCheckUpdates,
  });

  @override
  State<ConfigureTab> createState() => _ConfigureTabState();
}

class _ConfigureTabState extends State<ConfigureTab> {
  late RejoinerConfig _cfg;
  late TextEditingController _placeCtrl;
  late TextEditingController _vipCtrl;
  late TextEditingController _webhookCtrl;
  late TextEditingController _driveCtrl;
  bool _saving = false;
  bool _testingWebhook = false;

  @override
  void initState() {
    super.initState();
    _cfg = widget.initialConfig;
    _placeCtrl = TextEditingController(text: _cfg.targetPlaceId);
    _vipCtrl = TextEditingController(text: _cfg.privateServerUrl);
    _webhookCtrl = TextEditingController(text: _cfg.webhookUrl);
    _driveCtrl = TextEditingController(text: widget.driveSourceUrl);
  }

  @override
  void didUpdateWidget(covariant ConfigureTab oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.driveSourceUrl != widget.driveSourceUrl && _driveCtrl.text != widget.driveSourceUrl) {
      _driveCtrl.text = widget.driveSourceUrl;
    }
    if (oldWidget.initialConfig.targetPlaceId != widget.initialConfig.targetPlaceId ||
        oldWidget.initialConfig.gameMode != widget.initialConfig.gameMode) {
      _cfg = widget.initialConfig;
      _placeCtrl.text = _cfg.targetPlaceId;
      _vipCtrl.text = _cfg.privateServerUrl;
    }
  }

  Future<void> _openSetupWizard() async {
    final result = await showModalBottomSheet<RejoinerConfig>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => SetupRejoinerSheet(
        initialConfig: _cfg.copyWith(
          targetPlaceId: _placeCtrl.text.trim(),
          privateServerUrl: _vipCtrl.text.trim(),
          webhookUrl: _webhookCtrl.text.trim(),
        ),
        clones: widget.clones,
        knownUsernames: widget.knownUsernames,
      ),
    );
    if (result == null || !mounted) return;
    setState(() {
      _cfg = result;
      _placeCtrl.text = result.targetPlaceId;
      _vipCtrl.text = result.privateServerUrl;
    });
    await widget.onSetupSaveAndStart(result);
  }

  @override
  void dispose() {
    _placeCtrl.dispose();
    _vipCtrl.dispose();
    _webhookCtrl.dispose();
    _driveCtrl.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    if (_saving) return;
    setState(() => _saving = true);
    try {
      final next = _cfg.copyWith(
        targetPlaceId: _placeCtrl.text.trim(),
        privateServerUrl: _vipCtrl.text.trim(),
        webhookUrl: _webhookCtrl.text.trim(),
      );
      await widget.onSave(next, _driveCtrl.text.trim());
      if (mounted) setState(() => _cfg = next);
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final matchingPreset = kFamousGames.any((g) => g.placeId == _placeCtrl.text.trim())
        ? _placeCtrl.text.trim()
        : null;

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
                            _cfg.gameMode == 'different'
                                ? 'Per-clone games (${widget.clones.length} clone(s)) • Tap to configure'
                                : (_cfg.targetGameName.isNotEmpty
                                    ? 'Same game: ${_cfg.targetGameName}'
                                    : (_cfg.targetPlaceId.isNotEmpty
                                        ? 'Same Place ID: ${_cfg.targetPlaceId}'
                                        : 'Choose Same or Different games for each clone')),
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
        const SizedBox(height: 16),
        _sectionCard(
          icon: Icons.sports_esports_rounded,
          title: 'TARGET GAME & SERVER',
          accent: CyberColors.cyan,
          children: [
            DropdownButtonFormField<String>(
              value: matchingPreset,
              isExpanded: true,
              dropdownColor: CyberColors.surfaceElevated,
              decoration: const InputDecoration(
                labelText: 'Game Preset',
                prefixIcon: Icon(Icons.gamepad_rounded, color: CyberColors.cyan, size: 19),
              ),
              hint: const Text('Custom Place ID', style: TextStyle(color: CyberColors.textMuted, fontSize: 13)),
              items: kFamousGames
                  .map(
                    (g) => DropdownMenuItem<String>(
                      value: g.placeId,
                      child: Text(
                        g.placeId.isEmpty ? g.name : '${g.name} (${g.placeId})',
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13),
                      ),
                    ),
                  )
                  .toList(),
              onChanged: (val) {
                if (val == null) return;
                setState(() => _placeCtrl.text = val);
              },
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _placeCtrl,
              keyboardType: TextInputType.number,
              style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 13),
              decoration: const InputDecoration(
                labelText: 'Place ID (leave empty for Auto)',
                hintText: 'e.g. 2753915549',
                prefixIcon: Icon(Icons.tag_rounded, color: CyberColors.textMuted, size: 19),
              ),
              onChanged: (_) => setState(() {}),
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _vipCtrl,
              style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 12),
              decoration: const InputDecoration(
                labelText: 'Private Server / VIP Link (Optional)',
                hintText: 'https://www.roblox.com/share?code=...',
                prefixIcon: Icon(Icons.link_rounded, color: CyberColors.textMuted, size: 19),
              ),
            ),
          ],
        ),
        const SizedBox(height: 14),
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
              title: 'Auto-Start on Device Boot',
              subtitle: 'Resumes monitoring automatically after UGPhone / phone restart',
              value: _cfg.autoStartOnBoot,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(autoStartOnBoot: v)),
            ),
            _switchTile(
              title: 'Pre-Tile Windows on Launch',
              subtitle: 'Arranges floating windows automatically before relaunching',
              value: _cfg.autoTileOnLaunch,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(autoTileOnLaunch: v)),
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
              valueLabel: '${_cfg.startupGraceSec}s',
              value: _cfg.startupGraceSec.toDouble(),
              min: 45,
              max: 360,
              divisions: 21,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(startupGraceSec: v.round())),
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
          title: 'PERFORMANCE & WINDOW LAYOUT',
          accent: CyberColors.violet,
          children: [
            _switchTile(
              title: 'Low-Lag FPS Optimization',
              subtitle: 'Disables Android system animations for smoother multi-clone AFK',
              value: _cfg.fpsOptimization,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(fpsOptimization: v)),
            ),
            _switchTile(
              title: 'Keep Service Awake',
              subtitle: 'Holds partial wake lock while Rejoiner is active',
              value: _cfg.keepAwake,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(keepAwake: v)),
            ),
            const SizedBox(height: 8),
            const Text(
              'Quick Arrange Clones',
              style: TextStyle(color: CyberColors.textSecondary, fontSize: 11.5, fontWeight: FontWeight.w700),
            ),
            const SizedBox(height: 8),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: ['1x1', '1x2', '2x2', '3x2'].map((preset) {
                return OutlinedButton(
                  onPressed: widget.clones.isEmpty ? null : () => widget.onApplyGrid(preset),
                  style: OutlinedButton.styleFrom(
                    side: const BorderSide(color: CyberColors.border),
                    foregroundColor: CyberColors.cyan,
                    padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                  ),
                  child: Text(preset, style: const TextStyle(fontFamily: 'monospace', fontWeight: FontWeight.w800)),
                );
              }).toList(),
            ),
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
              title: 'Auto-Update Clones In-Place',
              subtitle: 'Auto-downloads new Drive APKs & updates clones without clearing accounts',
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
    return SwitchListTile(
      contentPadding: EdgeInsets.zero,
      activeColor: CyberColors.cyan,
      title: Text(title, style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w700)),
      subtitle: Text(subtitle, style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.5)),
      value: value,
      onChanged: onChanged,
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
