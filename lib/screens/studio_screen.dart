import 'package:flutter/material.dart';
import '../models/clone_models.dart';
import '../services/cloner_bridge.dart';
import '../theme/cyber_theme.dart';
import '../widgets/cyber_chrome.dart';

class StudioScreen extends StatefulWidget {
  final List<SourceApkInfo> installedSources;
  final List<SourceApkInfo> storageApks;
  final List<InstalledClone> existingClones;
  final VoidCallback onCloneCompleted;
  final void Function(String msg, {bool error}) onSnack;

  const StudioScreen({
    super.key,
    required this.installedSources,
    required this.storageApks,
    required this.existingClones,
    required this.onCloneCompleted,
    required this.onSnack,
  });

  @override
  State<StudioScreen> createState() => _StudioScreenState();
}

class _StudioScreenState extends State<StudioScreen> {
  SourceApkInfo? _selectedSource;
  int _slotNumber = 1;
  String _pkgSuffix = 'clienv';
  final TextEditingController _labelCtrl = TextEditingController(text: 'Rolbox Delta Global 1');
  final TextEditingController _suffixCtrl = TextEditingController(text: 'clienv');
  Color _badgeColor = CyberColors.cyan;
  double _hueShiftDeg = 0.0;

  bool _floatingEnabled = true;
  bool _spoofIdentity = true;
  bool _keepAwake = true;
  bool _autoInstall = true;
  int _tileTotal = 4;

  bool _building = false;
  int _progressPct = 0;
  String _progressDetail = 'Ready to build & sign Roblox clone APK';
  final List<String> _buildLogs = [];

  @override
  void initState() {
    super.initState();
    _pickDefaultSourceAndFreeSlot();
  }

  @override
  void didUpdateWidget(covariant StudioScreen oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (_selectedSource == null) {
      _pickDefaultSourceAndFreeSlot();
    }
  }

  void _pickDefaultSourceAndFreeSlot() {
    if (widget.installedSources.isNotEmpty) {
      final base = widget.installedSources.firstWhere(
        (s) => s.pkg == 'com.roblox.client',
        orElse: () => widget.installedSources.first,
      );
      _selectedSource = base;
    } else if (widget.storageApks.isNotEmpty) {
      _selectedSource = widget.storageApks.first;
    }

    final installedPkgs = widget.existingClones.map((c) => c.pkg).toSet();
    final freePreset = kRobloxSlotPresets.firstWhere(
      (p) => !installedPkgs.contains(p.fullPkg),
      orElse: () => kRobloxSlotPresets.first,
    );
    _applyPreset(freePreset);
  }

  void _applyPreset(SlotPreset p) {
    _slotNumber = p.slotNumber;
    _pkgSuffix = p.pkgSuffix;
    _suffixCtrl.text = p.pkgSuffix;
    _labelCtrl.text = p.defaultLabel;
    _badgeColor = p.color;
  }

  Future<void> _pickApkFromDevice() async {
    try {
      final picked = await ClonerBridge.pickApkFile();
      if (picked != null && mounted) {
        setState(() => _selectedSource = picked);
        widget.onSnack('Selected APK: ${picked.label}');
      }
    } catch (e) {
      widget.onSnack('Picker error: $e', error: true);
    }
  }

  Future<void> _startCloneBuild() async {
    final src = _selectedSource;
    if (src == null) {
      widget.onSnack('Pick a Roblox or Delta APK source first!', error: true);
      return;
    }
    final cleanSuffix = _suffixCtrl.text.trim().replaceAll(RegExp(r'[^a-zA-Z0-9_]'), '').toLowerCase();
    if (cleanSuffix.length < 3) {
      widget.onSnack('Package suffix must be at least 3 letters/digits (e.g., clienv)', error: true);
      return;
    }
    final targetPkg = 'com.roblox.$cleanSuffix';
    final label = _labelCtrl.text.trim().isEmpty ? 'Rolbox Delta $_slotNumber' : _labelCtrl.text.trim();

    setState(() {
      _building = true;
      _progressPct = 3;
      _progressDetail = 'Initializing APK patch pipeline...';
      _buildLogs
        ..clear()
        ..add('[INIT] Source: ${src.label} (${src.pkg})')
        ..add('[TARGET] $targetPkg — "$label" (Slot #$_slotNumber)');
    });

    final sub = ClonerBridge.progressStream().listen((ev) {
      if (!mounted) return;
      setState(() {
        _progressPct = ev.percent;
        _progressDetail = ev.detail;
        if (ev.detail.isNotEmpty && (_buildLogs.isEmpty || _buildLogs.last != ev.detail)) {
          _buildLogs.add('[${ev.stage.toUpperCase()} ${ev.percent}%] ${ev.detail}');
        }
      });
    });

    try {
      final res = await ClonerBridge.cloneApk(
        CloneBuildRequest(
          sourceType: src.sourceType,
          sourceValue: src.sourceValue,
          targetPkg: targetPkg,
          cloneLabel: label,
          slotNumber: _slotNumber,
          floatingEnabled: _floatingEnabled,
          spoofIdentity: _spoofIdentity,
          keepAwake: _keepAwake,
          badgeColorArgb: _badgeColor.toARGB32(),
          hueShiftDeg: _hueShiftDeg,
          tileIndex: (_slotNumber - 1).clamp(0, _tileTotal - 1),
          tileTotal: _tileTotal,
          autoInstall: _autoInstall,
        ),
      );

      if (!mounted) return;
      setState(() {
        _building = false;
        _progressPct = res.ok ? 100 : 0;
        _progressDetail = res.message;
        _buildLogs.add(res.ok ? '[SUCCESS] ${res.message}' : '[ERROR] ${res.message}');
      });
      widget.onSnack(res.message, error: !res.ok);
      if (res.ok) {
        widget.onCloneCompleted();
      }
    } finally {
      await sub.cancel();
    }
  }

  @override
  void dispose() {
    _labelCtrl.dispose();
    _suffixCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final allSources = [...widget.installedSources, ...widget.storageApks];
    final existingSet = widget.existingClones.map((c) => c.pkg).toSet();

    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 12, 16, 100),
      children: [
        _sectionTitle('1. SOURCE ROBLOX / DELTA APK'),
        const SizedBox(height: 8),
        _buildSourceCard(allSources),
        const SizedBox(height: 18),
        _sectionTitle('2. SLOT IDENTITY & BADGED ICON'),
        const SizedBox(height: 8),
        _buildIdentityCard(existingSet),
        const SizedBox(height: 18),
        _sectionTitle('3. DELTA FLOATING & PRIVACY ENGINE'),
        const SizedBox(height: 8),
        _buildModifiersCard(),
        const SizedBox(height: 18),
        _sectionTitle('4. ON-DEVICE BUILD & INSTALL'),
        const SizedBox(height: 8),
        _buildDeployCard(),
      ],
    );
  }

  Widget _sectionTitle(String text) {
    return Text(
      text,
      style: const TextStyle(
        color: CyberColors.textSecondary,
        fontSize: 11,
        fontWeight: FontWeight.w800,
        letterSpacing: 1.2,
      ),
    );
  }

  Widget _buildSourceCard(List<SourceApkInfo> allSources) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: CyberColors.border),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (_selectedSource != null)
            Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: CyberColors.surfaceElevated,
                borderRadius: BorderRadius.circular(14),
                border: Border.all(color: CyberColors.cyan.withValues(alpha: 0.45)),
              ),
              child: Row(
                children: [
                  BadgedCloneIcon(
                    iconBytes: _selectedSource!.iconBytes,
                    slotNumber: _slotNumber,
                    badgeColor: _badgeColor,
                    hueShiftDeg: _hueShiftDeg,
                    size: 50,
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
                                _selectedSource!.label,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 14),
                              ),
                            ),
                            const SizedBox(width: 6),
                            if (_selectedSource!.isDelta) const CyberTag(text: 'DELTA', color: CyberColors.cyan),
                          ],
                        ),
                        const SizedBox(height: 3),
                        Text(
                          '${_selectedSource!.pkg}  •  v${_selectedSource!.versionName}',
                          style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11, fontFamily: 'monospace'),
                        ),
                        if (_selectedSource!.sizeMb > 0)
                          Text(
                            '${_selectedSource!.sizeMb.toStringAsFixed(1)} MB${_selectedSource!.splitCount > 0 ? ' + ${_selectedSource!.splitCount} splits' : ''}',
                            style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5),
                          ),
                      ],
                    ),
                  ),
                ],
              ),
            )
          else
            const Text(
              'No Roblox / Delta APK detected yet. Pick an APK file below.',
              style: TextStyle(color: CyberColors.textSecondary, fontSize: 12.5),
            ),
          if (allSources.isNotEmpty) ...[
            const SizedBox(height: 12),
            const Text('Detected Sources:', style: TextStyle(color: CyberColors.textMuted, fontSize: 11)),
            const SizedBox(height: 6),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              child: Row(
                children: allSources.map((s) {
                  final active = _selectedSource?.sourceValue == s.sourceValue && _selectedSource?.sourceType == s.sourceType;
                  return Padding(
                    padding: const EdgeInsets.only(right: 8),
                    child: ChoiceChip(
                      selected: active,
                      onSelected: (_) => setState(() => _selectedSource = s),
                      selectedColor: CyberColors.cyan.withValues(alpha: 0.22),
                      backgroundColor: CyberColors.surfaceElevated,
                      side: BorderSide(color: active ? CyberColors.cyan : CyberColors.border),
                      label: Text(
                        '${s.label}${s.isDelta ? " ★" : ""}',
                        style: TextStyle(
                          color: active ? CyberColors.cyan : CyberColors.textPrimary,
                          fontSize: 12,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                  );
                }).toList(),
              ),
            ),
          ],
          const SizedBox(height: 12),
          SizedBox(
            width: double.infinity,
            child: OutlinedButton.icon(
              onPressed: _pickApkFromDevice,
              style: OutlinedButton.styleFrom(
                side: const BorderSide(color: CyberColors.violet),
                foregroundColor: CyberColors.violet,
                padding: const EdgeInsets.symmetric(vertical: 11),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
              ),
              icon: const Icon(Icons.folder_open_rounded, size: 18),
              label: const Text('Browse Storage / Pick Delta .APK File', style: TextStyle(fontWeight: FontWeight.w700)),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildIdentityCard(Set<String> existingSet) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: CyberColors.border),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text('Quick Slot Presets (Compatible with UGPhone & Pilot)', style: TextStyle(color: CyberColors.textMuted, fontSize: 11)),
          const SizedBox(height: 8),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: kRobloxSlotPresets.map((p) {
              final selected = _pkgSuffix == p.pkgSuffix && _slotNumber == p.slotNumber;
              final exists = existingSet.contains(p.fullPkg);
              return ChoiceChip(
                selected: selected,
                onSelected: (_) => setState(() => _applyPreset(p)),
                selectedColor: p.color.withValues(alpha: 0.22),
                backgroundColor: CyberColors.surfaceElevated,
                side: BorderSide(color: selected ? p.color : CyberColors.border),
                label: Text(
                  'Slot ${p.slotNumber} · ${p.pkgSuffix}${exists ? " ✓" : ""}',
                  style: TextStyle(
                    color: selected ? p.color : CyberColors.textPrimary,
                    fontSize: 11.5,
                    fontWeight: FontWeight.w700,
                    fontFamily: 'monospace',
                  ),
                ),
              );
            }).toList(),
          ),
          const SizedBox(height: 14),
          Row(
            children: [
              BadgedCloneIcon(
                iconBytes: _selectedSource?.iconBytes,
                slotNumber: _slotNumber,
                badgeColor: _badgeColor,
                hueShiftDeg: _hueShiftDeg,
                size: 62,
              ),
              const SizedBox(width: 14),
              Expanded(
                child: Column(
                  children: [
                    TextField(
                      controller: _labelCtrl,
                      style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w600),
                      decoration: const InputDecoration(labelText: 'Clone App Name'),
                    ),
                    const SizedBox(height: 10),
                    TextField(
                      controller: _suffixCtrl,
                      onChanged: (v) => setState(() => _pkgSuffix = v.trim()),
                      style: const TextStyle(color: CyberColors.cyan, fontSize: 13, fontFamily: 'monospace'),
                      decoration: const InputDecoration(
                        labelText: 'Package Suffix',
                        prefixText: 'com.roblox.',
                        prefixStyle: TextStyle(color: CyberColors.textMuted, fontFamily: 'monospace'),
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
          const SizedBox(height: 14),
          Row(
            children: [
              const Text('Badge Accent:', style: TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
              const SizedBox(width: 10),
              ...CyberColors.slotPalette.map((c) {
                final sel = c.toARGB32() == _badgeColor.toARGB32();
                return GestureDetector(
                  onTap: () => setState(() => _badgeColor = c),
                  child: Container(
                    width: 24,
                    height: 24,
                    margin: const EdgeInsets.only(right: 8),
                    decoration: BoxDecoration(
                      color: c,
                      shape: BoxShape.circle,
                      border: Border.all(color: sel ? Colors.white : Colors.transparent, width: 2.2),
                    ),
                  ),
                );
              }),
            ],
          ),
          const SizedBox(height: 10),
          Row(
            children: [
              Text('Icon Hue Shift: ${_hueShiftDeg.toInt()}°', style: const TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
              Expanded(
                child: Slider(
                  value: _hueShiftDeg,
                  min: -180,
                  max: 180,
                  divisions: 24,
                  activeColor: _badgeColor,
                  inactiveColor: CyberColors.border,
                  onChanged: (v) => setState(() => _hueShiftDeg = v),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _buildModifiersCard() {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: CyberColors.border),
      ),
      child: Column(
        children: [
          _switchTile(
            'Floating Multi-Window Mode',
            '40dp cyber title bar, drag/resize, [−] bubble, [□] max/restore & grid layout',
            Icons.picture_in_picture_alt_rounded,
            CyberColors.cyan,
            _floatingEnabled,
            (v) => setState(() => _floatingEnabled = v),
          ),
          const Divider(color: CyberColors.border, height: 18),
          _switchTile(
            'Per-Clone Unique ANDROID_ID Spoof',
            'Isolates device fingerprint per slot + proxies com.roblox.client package checks',
            Icons.fingerprint_rounded,
            CyberColors.violet,
            _spoofIdentity,
            (v) => setState(() => _spoofIdentity = v),
          ),
          const Divider(color: CyberColors.border, height: 18),
          _switchTile(
            'Keep Screen Awake During Farm',
            'Adds FLAG_KEEP_SCREEN_ON inside cloned Roblox activity windows',
            Icons.wb_sunny_outlined,
            CyberColors.amber,
            _keepAwake,
            (v) => setState(() => _keepAwake = v),
          ),
          const Divider(color: CyberColors.border, height: 18),
          _switchTile(
            'Auto-Install + Grant Overlay & Storage',
            'Silent root install when SU is present, otherwise opens Android installer',
            Icons.install_mobile_rounded,
            CyberColors.emerald,
            _autoInstall,
            (v) => setState(() => _autoInstall = v),
          ),
          if (_floatingEnabled) ...[
            const Divider(color: CyberColors.border, height: 18),
            Row(
              children: [
                const Text('Default Window Grid:', style: TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
                const Spacer(),
                for (final total in [1, 2, 4, 6])
                  Padding(
                    padding: const EdgeInsets.only(left: 6),
                    child: ChoiceChip(
                      selected: _tileTotal == total,
                      onSelected: (_) => setState(() => _tileTotal = total),
                      selectedColor: CyberColors.cyan.withValues(alpha: 0.2),
                      backgroundColor: CyberColors.surfaceElevated,
                      label: Text(
                        total == 1 ? '1×1' : (total == 2 ? '1×2' : (total == 4 ? '2×2' : '3×2')),
                        style: TextStyle(
                          color: _tileTotal == total ? CyberColors.cyan : CyberColors.textPrimary,
                          fontSize: 11,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                  ),
              ],
            ),
          ],
        ],
      ),
    );
  }

  Widget _switchTile(String title, String sub, IconData icon, Color accent, bool val, ValueChanged<bool> onChanged) {
    return Row(
      children: [
        Container(
          padding: const EdgeInsets.all(8),
          decoration: BoxDecoration(
            color: accent.withValues(alpha: 0.12),
            borderRadius: BorderRadius.circular(10),
          ),
          child: Icon(icon, size: 18, color: accent),
        ),
        const SizedBox(width: 12),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(title, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w700, fontSize: 13)),
              const SizedBox(height: 2),
              Text(sub, style: const TextStyle(color: CyberColors.textMuted, fontSize: 11)),
            ],
          ),
        ),
        Switch(
          value: val,
          activeThumbColor: accent,
          onChanged: onChanged,
        ),
      ],
    );
  }

  Widget _buildDeployCard() {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: _building ? CyberColors.cyan : CyberColors.border),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  _progressDetail,
                  style: const TextStyle(color: CyberColors.textSecondary, fontSize: 12, fontWeight: FontWeight.w600),
                ),
              ),
              Text(
                '$_progressPct%',
                style: const TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w900, fontFamily: 'monospace'),
              ),
            ],
          ),
          const SizedBox(height: 8),
          ClipRRect(
            borderRadius: BorderRadius.circular(8),
            child: LinearProgressIndicator(
              value: _progressPct / 100.0,
              minHeight: 8,
              backgroundColor: CyberColors.surfaceElevated,
              valueColor: AlwaysStoppedAnimation<Color>(_badgeColor),
            ),
          ),
          if (_buildLogs.isNotEmpty) ...[
            const SizedBox(height: 12),
            Container(
              width: double.infinity,
              constraints: const BoxConstraints(maxHeight: 140),
              padding: const EdgeInsets.all(10),
              decoration: BoxDecoration(
                color: CyberColors.bg,
                borderRadius: BorderRadius.circular(10),
                border: Border.all(color: CyberColors.border),
              ),
              child: SingleChildScrollView(
                reverse: true,
                child: Text(
                  _buildLogs.join('\n'),
                  style: const TextStyle(color: CyberColors.emerald, fontSize: 10.5, fontFamily: 'monospace', height: 1.35),
                ),
              ),
            ),
          ],
          const SizedBox(height: 14),
          SizedBox(
            width: double.infinity,
            child: ElevatedButton.icon(
              onPressed: _building ? null : _startCloneBuild,
              style: ElevatedButton.styleFrom(
                backgroundColor: _badgeColor,
                foregroundColor: CyberColors.bg,
                disabledBackgroundColor: CyberColors.surfaceElevated,
                padding: const EdgeInsets.symmetric(vertical: 15),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
              ),
              icon: _building
                  ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2.2, color: CyberColors.cyan))
                  : const Icon(Icons.rocket_launch_rounded, size: 20),
              label: Text(
                _building ? 'PATCHING & SIGNING CLONE APK...' : 'CLONE, SIGN & INSTALL SLOT #$_slotNumber',
                style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 13.5, letterSpacing: 0.6),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
