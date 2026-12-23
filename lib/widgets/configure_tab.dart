import 'package:flutter/material.dart';
import '../models/clone_models.dart';
import '../services/cloner_bridge.dart';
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
  late TextEditingController _webhookCtrl;
  late TextEditingController _driveCtrl;
  bool _saving = false;
  bool _testingWebhook = false;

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
    if (oldWidget.initialConfig.targetPlaceId != widget.initialConfig.targetPlaceId ||
        oldWidget.initialConfig.gameMode != widget.initialConfig.gameMode ||
        oldWidget.initialConfig.scriptMode != widget.initialConfig.scriptMode ||
        oldWidget.initialConfig.perCloneScripts != widget.initialConfig.perCloneScripts ||
        oldWidget.initialConfig.selectedScript != widget.initialConfig.selectedScript ||
        oldWidget.initialConfig.scriptAutoExecute != widget.initialConfig.scriptAutoExecute) {
      _cfg = widget.initialConfig;
    }
  }

  Future<void> _openSetupWizard() async {
    final result = await showModalBottomSheet<RejoinerConfig>(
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
    setState(() => _cfg = result);
    await widget.onSetupSaveAndStart(result);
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

  Widget _keyButton(String label, Color accent, Widget dialog) {
    return OutlinedButton.icon(
      onPressed: () => showDialog<void>(context: context, builder: (_) => dialog),
      icon: const Icon(Icons.key_rounded, size: 16),
      label: Text(label),
      style: OutlinedButton.styleFrom(
        padding: const EdgeInsets.symmetric(horizontal: 6),
        foregroundColor: accent,
        side: const BorderSide(color: CyberColors.border),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
      ),
    );
  }

  String _setupSummaryText() {
    final gamePart = _cfg.gameMode == 'different'
        ? 'Per-clone games (${widget.clones.length})'
        : (_cfg.targetGameName.isNotEmpty
            ? _cfg.targetGameName
            : (_cfg.targetPlaceId.isNotEmpty ? 'Place ${_cfg.targetPlaceId}' : 'Pick game'));
    final scriptPart = _cfg.scriptMode == 'different'
        ? ' • Per-clone scripts (${widget.clones.length})'
        : (_cfg.selectedScript == 'none'
            ? ''
            : ' • ${_cfg.selectedScript.toUpperCase()}${_cfg.scriptAutoExecute ? " (AutoExec)" : ""}');
    return '$gamePart$scriptPart';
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
        const SizedBox(height: 10),
        Row(
          children: [
            Expanded(child: _keyButton('Delta license', CyberColors.cyan, const _DeltaLicenseDialog())),
            const SizedBox(width: 8),
            Expanded(child: _keyButton('Buang key', CyberColors.amber, const _BuangKeyDialog())),
          ],
        ),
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
              title: 'Auto-Start on Device Boot',
              subtitle: 'Resumes monitoring automatically after UGPhone / phone restart',
              value: _cfg.autoStartOnBoot,
              onChanged: (v) => setState(() => _cfg = _cfg.copyWith(autoStartOnBoot: v)),
            ),
            _switchTile(
              title: 'Pre-Tile Windows on Launch',
              subtitle: 'Fits each window to the current portrait or landscape layout',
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
              children: ['Stack', '1x1', '1x2', '2x2', '3x2'].map((preset) {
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

class _DeltaLicenseDialog extends StatefulWidget {
  const _DeltaLicenseDialog();

  @override
  State<_DeltaLicenseDialog> createState() => _DeltaLicenseDialogState();
}

class _DeltaLicenseDialogState extends State<_DeltaLicenseDialog> {
  final _key = TextEditingController();
  bool _busy = false;
  String _report = '';

  @override
  void dispose() {
    _key.dispose();
    super.dispose();
  }

  Future<void> _apply() async {
    if (_busy) return;
    FocusScope.of(context).unfocus();
    setState(() {
      _busy = true;
      _report = '';
    });
    final key = _key.text.trim();
    _key.clear();
    String report;
    try {
      report = await ClonerBridge.syncDeltaLicense(key);
    } catch (_) {
      report = 'Could not check clone folders. Try again.';
    }
    if (mounted) {
      setState(() {
        _report = report;
        _busy = false;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      scrollable: true,
      backgroundColor: CyberColors.surface,
      title: const Text('Delta license'),
      content: SizedBox(
        width: 420,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            const Text('Leave blank to fill missing files from matching clones or your saved key. Enter a new key to save it and replace all clone licenses.'),
            const SizedBox(height: 14),
            TextField(
              controller: _key,
              enabled: !_busy,
              obscureText: true,
              enableSuggestions: false,
              autocorrect: false,
              enableIMEPersonalizedLearning: false,
              decoration: const InputDecoration(labelText: 'Delta key (optional)'),
              onSubmitted: (_) => _apply(),
            ),
            if (_report.isNotEmpty) ...[
              const SizedBox(height: 16),
              Text(_report, style: const TextStyle(fontSize: 13, height: 1.4)),
            ],
          ],
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.of(context).pop(), child: const Text('Close')),
        FilledButton(
          onPressed: _busy ? null : _apply,
          child: Text(_busy ? 'Checking…' : 'Apply & verify'),
        ),
      ],
    );
  }
}

class _BuangKeyDialog extends StatefulWidget {
  const _BuangKeyDialog();

  @override
  State<_BuangKeyDialog> createState() => _BuangKeyDialogState();
}

class _BuangKeyDialogState extends State<_BuangKeyDialog> {
  String _status = '';
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    _run('status');
  }

  Future<void> _run(String action) async {
    if (_busy) return;
    setState(() => _busy = true);
    final result = await ClonerBridge.buangKeyFile(action)
        .catchError((_) => 'Could not check the Buang file.');
    if (!mounted) return;
    setState(() {
      _status = result;
      _busy = false;
    });
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      scrollable: true,
      backgroundColor: CyberColors.surface,
      title: const Text('Buang key'),
      content: SizedBox(
        width: 390,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            const Text('Use the key in Buang first. Then select the file Buang saved.'),
            const SizedBox(height: 8),
            const Text('Workspace/Buang/10611639_key.json',
                style: TextStyle(color: CyberColors.amber, fontSize: 12)),
            const SizedBox(height: 12),
            const Text('ReLife keeps a private copy on this phone and fills missing files for Buang AutoExecute clones. Requires root.'),
            const SizedBox(height: 12),
            const BuangKeyLink(),
            FilledButton.icon(
              onPressed: _busy ? null : () => _run('import'),
              icon: const Icon(Icons.file_open_outlined, size: 17),
              label: const Text('Import key file'),
            ),
            const SizedBox(height: 8),
            if (_busy)
              const LinearProgressIndicator()
            else
              Text(_status, style: const TextStyle(fontSize: 13, height: 1.4)),
          ],
        ),
      ),
      actions: [
        TextButton(onPressed: _busy ? null : () => _run('forget'), child: const Text('Forget import')),
        TextButton(onPressed: _busy ? null : () => _run('sync'), child: const Text('Sync now')),
        TextButton(onPressed: () => Navigator.of(context).pop(), child: const Text('Close')),
      ],
    );
  }
}
