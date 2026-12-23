import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../models/clone_models.dart';
import '../theme/cyber_theme.dart';
import 'cyber_chrome.dart';

class _ScriptChoice {
  final String id;
  final String name;
  final String badge;
  final Color accent;
  final String description;
  final bool supportsAutoExecute;
  final bool requiresKey;
  final String loader;
  final String? getKeyUrl;
  final String? getKeyLabel;

  const _ScriptChoice({
    required this.id,
    required this.name,
    required this.badge,
    required this.accent,
    required this.description,
    required this.supportsAutoExecute,
    required this.requiresKey,
    required this.loader,
    this.getKeyUrl,
    this.getKeyLabel,
  });
}

const List<_ScriptChoice> kScriptChoices = [
  _ScriptChoice(
    id: 'nousigi',
    name: 'Nousigi',
    badge: 'AUTOEXECUTE READY',
    accent: CyberColors.emerald,
    description: 'Supports Delta AutoExecute with your Nousigi key.',
    supportsAutoExecute: true,
    requiresKey: true,
    loader: 'loadstring(game:HttpGet("https://nousigi.com/loader.lua"))()',
    getKeyUrl: 'https://ads.luarmor.net/get_key?for=-dkAHbyOeBCOT',
    getKeyLabel: 'Get Nousigi Key',
  ),
  _ScriptChoice(
    id: 'buang',
    name: 'Buang',
    badge: 'MANUAL ONLY',
    accent: CyberColors.amber,
    description: 'AutoExecute does not work for Buang. Copy loader manually.',
    supportsAutoExecute: false,
    requiresKey: false,
    loader: 'loadstring(game:HttpGet("https://raw.githubusercontent.com/buang5516/buanghub/main/BUANGHUB.lua"))()',
  ),
  _ScriptChoice(
    id: 'bigfroot',
    name: 'BigFroot',
    badge: 'NO KEY NEEDED',
    accent: CyberColors.cyan,
    description: 'No key required — supports Delta AutoExecute.',
    supportsAutoExecute: true,
    requiresKey: false,
    loader: 'loadstring(game:HttpGet("https://raw.githubusercontent.com/hanniii1/Loader/refs/heads/main/BFLoader.lua"))()',
  ),
  _ScriptChoice(
    id: 'hinahub',
    name: 'Hina Hub',
    badge: 'EXPERIMENTAL',
    accent: CyberColors.violet,
    description: 'Requires key. AutoExecute may vary depending on game.',
    supportsAutoExecute: true,
    requiresKey: true,
    loader: 'loadstring(game:HttpGet("https://raw.githubusercontent.com/Threeeps/acc/refs/heads/main/HINAHUB"))()',
  ),
  _ScriptChoice(
    id: 'none',
    name: 'None / Skip',
    badge: 'OPTIONAL',
    accent: CyberColors.textSecondary,
    description: 'Do not auto-execute any script.',
    supportsAutoExecute: false,
    requiresKey: false,
    loader: '',
  ),
];

/// Console-style 3-step Setup Rejoiner wizard opened from the Configure tab.
/// Step 1: Same Game for all clones OR Different Game for each clone.
/// Step 2: Built-in game presets or custom Place ID / VIP link (shared or per-clone).
/// Step 3: Script selector (Nousigi / Buang / BigFroot / Hina Hub / None) with AutoExecute & key copy.
class SetupRejoinerSheet extends StatefulWidget {
  final RejoinerConfig initialConfig;
  final List<InstalledClone> clones;
  final Map<String, String> knownUsernames;

  const SetupRejoinerSheet({
    super.key,
    required this.initialConfig,
    required this.clones,
    this.knownUsernames = const {},
  });

  @override
  State<SetupRejoinerSheet> createState() => _SetupRejoinerSheetState();
}

class _SetupRejoinerSheetState extends State<SetupRejoinerSheet> {
  int _step = 0; // 0 = mode, 1 = games, 2 = script
  late String _gameMode;

  // Shared mode state
  late TextEditingController _samePlaceCtrl;
  late TextEditingController _sameVipCtrl;
  String _sameGameName = '';

  // Per-clone mode state
  late Map<String, TextEditingController> _clonePlaceCtrls;
  late Map<String, TextEditingController> _cloneVipCtrls;
  late Map<String, String> _cloneGameNames;

  // Script step state
  late String _scriptMode; // "same" | "different"
  late String _selectedScript;
  late bool _scriptAutoExecute;
  late TextEditingController _scriptKeyCtrl;
  late Map<String, String> _cloneScriptIds;
  late Map<String, bool> _cloneScriptAutoExec;
  late Map<String, TextEditingController> _cloneScriptKeyCtrls;
  String _copiedNotice = '';

  @override
  void initState() {
    super.initState();
    final cfg = widget.initialConfig;
    _gameMode = cfg.gameMode == 'different' ? 'different' : 'same';
    _samePlaceCtrl = TextEditingController(text: cfg.targetPlaceId);
    _sameVipCtrl = TextEditingController(text: cfg.privateServerUrl);
    _sameGameName = cfg.targetGameName;

    _scriptMode = cfg.scriptMode == 'different' ? 'different' : 'same';
    _selectedScript = cfg.selectedScript.isNotEmpty ? cfg.selectedScript : 'none';
    _scriptAutoExecute = cfg.scriptAutoExecute;
    _scriptKeyCtrl = TextEditingController(text: cfg.scriptKey);

    _cloneScriptIds = {};
    _cloneScriptAutoExec = {};
    _cloneScriptKeyCtrls = {};
    _clonePlaceCtrls = {};
    _cloneVipCtrls = {};
    _cloneGameNames = {};
    for (final c in widget.clones) {
      final existing = cfg.perCloneTargets[c.pkg];
      _clonePlaceCtrls[c.pkg] = TextEditingController(text: existing?.placeId ?? cfg.targetPlaceId);
      _cloneVipCtrls[c.pkg] = TextEditingController(text: existing?.privateServerUrl ?? '');
      _cloneGameNames[c.pkg] = existing?.gameName ?? cfg.targetGameName;

      final existingSc = cfg.perCloneScripts[c.pkg];
      _cloneScriptIds[c.pkg] = (existingSc?.scriptId.isNotEmpty == true)
          ? existingSc!.scriptId
          : _selectedScript;
      _cloneScriptAutoExec[c.pkg] = existingSc?.autoExecute ?? _scriptAutoExecute;
      _cloneScriptKeyCtrls[c.pkg] = TextEditingController(
        text: existingSc?.scriptKey ?? cfg.scriptKey,
      );
    }
  }

  @override
  void dispose() {
    _samePlaceCtrl.dispose();
    _sameVipCtrl.dispose();
    _scriptKeyCtrl.dispose();
    for (final ctrl in _clonePlaceCtrls.values) {
      ctrl.dispose();
    }
    for (final ctrl in _cloneVipCtrls.values) {
      ctrl.dispose();
    }
    for (final ctrl in _cloneScriptKeyCtrls.values) {
      ctrl.dispose();
    }
    super.dispose();
  }

  Future<void> _copyToClipboard(String text, String label) async {
    await Clipboard.setData(ClipboardData(text: text));
    if (!mounted) return;
    setState(() => _copiedNotice = 'Copied $label!');
    Future.delayed(const Duration(seconds: 2), () {
      if (mounted && _copiedNotice == 'Copied $label!') {
        setState(() => _copiedNotice = '');
      }
    });
  }

  void _finish() {
    final nextTargets = <String, CloneTargetConfig>{};
    for (final c in widget.clones) {
      final pid = _clonePlaceCtrls[c.pkg]?.text.trim() ?? '';
      final vip = _cloneVipCtrls[c.pkg]?.text.trim() ?? '';
      final presetMatch = kFamousGames.where((g) => g.placeId.isNotEmpty && g.placeId == pid).firstOrNull;
      final gName = presetMatch?.name ?? _cloneGameNames[c.pkg] ?? '';
      nextTargets[c.pkg] = CloneTargetConfig(
        placeId: pid,
        privateServerUrl: vip,
        gameName: pid.isEmpty && vip.isEmpty ? '' : gName,
      );
    }

    final samePid = _samePlaceCtrl.text.trim();
    final sameVip = _sameVipCtrl.text.trim();
    final samePreset = kFamousGames.where((g) => g.placeId.isNotEmpty && g.placeId == samePid).firstOrNull;
    final cleanKey = _scriptKeyCtrl.text.replaceAll(RegExp(r'\s+'), '');
    final choice = kScriptChoices.firstWhere(
      (s) => s.id == _selectedScript,
      orElse: () => kScriptChoices.last,
    );

    final nextScripts = <String, CloneScriptConfig>{};
    for (final c in widget.clones) {
      final sid = _cloneScriptIds[c.pkg] ?? 'none';
      final scChoice = kScriptChoices.firstWhere(
        (s) => s.id == sid,
        orElse: () => kScriptChoices.last,
      );
      final scKey = (_cloneScriptKeyCtrls[c.pkg]?.text ?? '').replaceAll(RegExp(r'\s+'), '');
      nextScripts[c.pkg] = CloneScriptConfig(
        scriptId: scChoice.id,
        autoExecute: scChoice.supportsAutoExecute ? (_cloneScriptAutoExec[c.pkg] == true) : false,
        scriptKey: scKey,
      );
    }

    final updated = widget.initialConfig.copyWith(
      gameMode: _gameMode,
      targetPlaceId: samePid,
      targetGameName: samePreset?.name ?? (samePid.isEmpty && sameVip.isEmpty ? '' : _sameGameName),
      privateServerUrl: sameVip,
      perCloneTargets: nextTargets,
      scriptMode: _scriptMode,
      selectedScript: choice.id,
      scriptAutoExecute: choice.supportsAutoExecute ? _scriptAutoExecute : false,
      scriptKey: cleanKey,
      perCloneScripts: nextScripts,
      autoRelaunchCrashed: true,
    );
    Navigator.of(context).pop(updated);
  }

  @override
  Widget build(BuildContext context) {
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;
    final total = widget.clones.length;
    final enabled = _scriptMode == 'same'
        ? (_scriptAutoExecute ? total : 0)
        : _cloneScriptAutoExec.values.where((on) => on).length;
    final promptText = _step == 0
        ? 'Should all clones join the same game?'
        : _step == 1
            ? (_gameMode == 'same'
                ? 'Choose a game or enter a Place ID or VIP link.'
                : 'Choose a game for each clone.')
            : 'AutoExecute enabled for $enabled of $total ${total == 1 ? "clone" : "clones"}';

    return Container(
      constraints: BoxConstraints(maxHeight: MediaQuery.of(context).size.height * 0.90),
      padding: EdgeInsets.fromLTRB(18, 12, 18, 18 + bottomInset),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: const BorderRadius.vertical(top: Radius.circular(24)),
        border: Border.all(color: CyberColors.emerald.withValues(alpha: 0.35), width: 1.2),
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Container(
            width: 42,
            height: 4,
            decoration: BoxDecoration(color: CyberColors.border, borderRadius: BorderRadius.circular(4)),
          ),
          const SizedBox(height: 14),
          Row(
            children: [
              Icon([Icons.layers_rounded, Icons.sports_esports_rounded, Icons.code_rounded][_step], color: CyberColors.emerald, size: 24),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  ['Game mode', 'Choose games', 'Script setup'][_step],
                  style: const TextStyle(
                    color: CyberColors.textPrimary,
                    fontSize: 18,
                    fontWeight: FontWeight.w800,
                  ),
                ),
              ),
              CyberTag(text: 'STEP ${_step + 1}/3', color: CyberColors.emerald),
              const SizedBox(width: 6),
              IconButton(
                visualDensity: VisualDensity.compact,
                onPressed: () => Navigator.of(context).pop(),
                icon: const Icon(Icons.close_rounded, color: CyberColors.textSecondary, size: 20),
              ),
            ],
          ),
          Row(
            children: List.generate(3, (i) => Expanded(
              child: AnimatedContainer(
                duration: const Duration(milliseconds: 200),
                margin: EdgeInsets.only(right: i < 2 ? 5 : 0),
                height: 4,
                decoration: BoxDecoration(
                  color: i <= _step ? CyberColors.emerald : CyberColors.border,
                  borderRadius: BorderRadius.circular(4),
                ),
              ),
            )),
          ),
          const SizedBox(height: 12),
          Align(
            alignment: Alignment.centerLeft,
            child: Text(
              promptText,
              style: TextStyle(
                color: _step == 2 && enabled > 0 ? CyberColors.emerald : CyberColors.textSecondary,
                fontSize: 13,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
          if (_copiedNotice.isNotEmpty) ...[
            const SizedBox(height: 8),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
              decoration: BoxDecoration(
                color: CyberColors.emerald.withValues(alpha: 0.14),
                borderRadius: BorderRadius.circular(8),
                border: Border.all(color: CyberColors.emerald.withValues(alpha: 0.5)),
              ),
              child: Text(
                _copiedNotice,
                textAlign: TextAlign.center,
                style: const TextStyle(color: CyberColors.emerald, fontSize: 11.5, fontWeight: FontWeight.w800),
              ),
            ),
          ],
          const SizedBox(height: 14),
          Flexible(
            child: SingleChildScrollView(
              key: ValueKey(_step),
              child: _step == 0
                  ? _buildModeStep()
                  : (_step == 1
                      ? (_gameMode == 'same' ? _buildSameGameStep() : _buildDifferentGamesStep())
                      : _buildScriptStep()),
            ),
          ),
          const SizedBox(height: 14),
          Row(
            children: [
              if (_step > 0) ...[
                Expanded(
                  child: OutlinedButton.icon(
                    onPressed: () => setState(() => _step--),
                    style: OutlinedButton.styleFrom(
                      side: const BorderSide(color: CyberColors.border),
                      foregroundColor: CyberColors.textPrimary,
                      padding: const EdgeInsets.symmetric(vertical: 14),
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                    ),
                    icon: const Icon(Icons.arrow_back_rounded, size: 18),
                    label: const Text('BACK', style: TextStyle(fontWeight: FontWeight.w800)),
                  ),
                ),
                const SizedBox(width: 10),
              ],
              Expanded(
                flex: 2,
                child: ElevatedButton.icon(
                  onPressed: () {
                    if (_step < 2) {
                      setState(() => _step++);
                    } else {
                      _finish();
                    }
                  },
                  style: ElevatedButton.styleFrom(
                    backgroundColor: CyberColors.emerald,
                    foregroundColor: CyberColors.bg,
                    padding: const EdgeInsets.symmetric(vertical: 14),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                  ),
                  icon: Icon(_step < 2 ? Icons.arrow_forward_rounded : Icons.play_arrow_rounded, size: 20),
                  label: Text(
                    ['Next', 'Choose scripts', 'Save & start'][_step],
                    style: const TextStyle(fontWeight: FontWeight.w900, letterSpacing: 0.7),
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _buildModeStep() {
    return Column(
      children: [
        _modeCard(
          selected: _gameMode == 'same',
          icon: Icons.groups_rounded,
          accent: CyberColors.emerald,
          title: 'Same Place / Game for all clones',
          subtitle: 'Every clone (${widget.clones.length}) will automatically join and rejoin the same game or private server.',
          onTap: () => setState(() {
            _gameMode = 'same';
            _step = 1;
          }),
        ),
        const SizedBox(height: 12),
        _modeCard(
          selected: _gameMode == 'different',
          icon: Icons.account_tree_rounded,
          accent: CyberColors.cyan,
          title: 'Different Place / Game for each clone',
          subtitle: 'Pick a custom game, Place ID, or VIP link individually for each of your ${widget.clones.length} installed clone(s).',
          onTap: () => setState(() {
            _gameMode = 'different';
            _step = 1;
          }),
        ),
      ],
    );
  }

  Widget _modeCard({
    required bool selected,
    required IconData icon,
    required Color accent,
    required String title,
    required String subtitle,
    required VoidCallback onTap,
  }) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(16),
      child: Container(
        width: double.infinity,
        padding: const EdgeInsets.all(16),
        decoration: BoxDecoration(
          color: selected ? accent.withValues(alpha: 0.12) : CyberColors.bg,
          borderRadius: BorderRadius.circular(16),
          border: Border.all(
            color: selected ? accent : CyberColors.border,
            width: selected ? 1.8 : 1,
          ),
        ),
        child: Row(
          children: [
            Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: accent.withValues(alpha: 0.15),
                borderRadius: BorderRadius.circular(12),
              ),
              child: Icon(icon, color: accent, size: 26),
            ),
            const SizedBox(width: 14),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(title, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 14)),
                  const SizedBox(height: 4),
                  Text(subtitle, style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.5, height: 1.35)),
                ],
              ),
            ),
            Icon(Icons.chevron_right_rounded, color: selected ? accent : CyberColors.textMuted),
          ],
        ),
      ),
    );
  }

  Widget _buildSameGameStep() {
    final currentPid = _samePlaceCtrl.text.trim();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const Text(
          'BUILT-IN GAMES',
          style: TextStyle(color: CyberColors.textSecondary, fontSize: 11, fontWeight: FontWeight.w800, letterSpacing: 1.0),
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          runSpacing: 8,
          children: kFamousGames.where((g) => g.placeId.isNotEmpty).map((g) {
            final selected = currentPid == g.placeId;
            return ChoiceChip(
              label: Text(g.name, style: const TextStyle(fontSize: 11.5, fontWeight: FontWeight.w700)),
              selected: selected,
              selectedColor: CyberColors.emerald.withValues(alpha: 0.22),
              backgroundColor: CyberColors.bg,
              side: BorderSide(color: selected ? CyberColors.emerald : CyberColors.border),
              labelStyle: TextStyle(color: selected ? CyberColors.emerald : CyberColors.textPrimary),
              onSelected: (_) {
                setState(() {
                  _samePlaceCtrl.text = g.placeId;
                  _sameGameName = g.name;
                });
              },
            );
          }).toList(),
        ),
        const SizedBox(height: 16),
        TextField(
          controller: _samePlaceCtrl,
          keyboardType: TextInputType.number,
          style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 13),
          decoration: const InputDecoration(
            labelText: 'Custom Place ID',
            hintText: 'e.g. 2753915549',
            prefixIcon: Icon(Icons.tag_rounded, color: CyberColors.emerald, size: 18),
          ),
          onChanged: (v) {
            final match = kFamousGames.where((g) => g.placeId == v.trim()).firstOrNull;
            setState(() => _sameGameName = match?.name ?? '');
          },
        ),
        const SizedBox(height: 12),
        TextField(
          controller: _sameVipCtrl,
          style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 12),
          decoration: const InputDecoration(
            labelText: 'Private Server / VIP Link (Optional)',
            hintText: 'https://www.roblox.com/share?code=...',
            prefixIcon: Icon(Icons.link_rounded, color: CyberColors.cyan, size: 18),
          ),
        ),
      ],
    );
  }

  Widget _buildDifferentGamesStep() {
    if (widget.clones.isEmpty) {
      return Container(
        width: double.infinity,
        padding: const EdgeInsets.all(20),
        decoration: BoxDecoration(
          color: CyberColors.bg,
          borderRadius: BorderRadius.circular(14),
          border: Border.all(color: CyberColors.border),
        ),
        child: const Text(
          'No clones installed yet.\nCreate clones in the Cloner tab first, then come back to assign each clone its own game.',
          textAlign: TextAlign.center,
          style: TextStyle(color: CyberColors.textSecondary, fontSize: 12.5, height: 1.5),
        ),
      );
    }

    return Column(
      children: widget.clones.map((c) {
        final palette = CyberColors.slotPalette[(c.slotNumber - 1).clamp(0, CyberColors.slotPalette.length - 1)];
        final user = widget.knownUsernames[c.pkg] ?? '';
        final placeCtrl = _clonePlaceCtrls[c.pkg]!;
        final vipCtrl = _cloneVipCtrls[c.pkg]!;
        final matchingPreset = kFamousGames.any((g) => g.placeId == placeCtrl.text.trim())
            ? placeCtrl.text.trim()
            : null;

        return Container(
          margin: const EdgeInsets.only(bottom: 12),
          padding: const EdgeInsets.all(13),
          decoration: BoxDecoration(
            color: CyberColors.bg,
            borderRadius: BorderRadius.circular(14),
            border: Border.all(color: palette.withValues(alpha: 0.45)),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  BadgedCloneIcon(
                    iconBytes: c.iconBytes,
                    slotNumber: c.slotNumber,
                    badgeColor: palette,
                    size: 36,
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          user.isNotEmpty ? '${c.label} • @$user' : c.label,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 13),
                        ),
                        Text(
                          c.pkg,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(color: CyberColors.textMuted, fontFamily: 'monospace', fontSize: 10.5),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 10),
              DropdownButtonFormField<String>(
                value: matchingPreset,
                isExpanded: true,
                dropdownColor: CyberColors.surfaceElevated,
                decoration: const InputDecoration(
                  labelText: 'Game Preset',
                  isDense: true,
                  prefixIcon: Icon(Icons.gamepad_rounded, color: CyberColors.cyan, size: 17),
                ),
                hint: const Text('Custom Place ID', style: TextStyle(color: CyberColors.textMuted, fontSize: 12)),
                items: kFamousGames
                    .map(
                      (g) => DropdownMenuItem<String>(
                        value: g.placeId,
                        child: Text(
                          g.placeId.isEmpty ? g.name : '${g.name} (${g.placeId})',
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5),
                        ),
                      ),
                    )
                    .toList(),
                onChanged: (val) {
                  if (val == null) return;
                  final preset = kFamousGames.where((g) => g.placeId == val).firstOrNull;
                  setState(() {
                    placeCtrl.text = val;
                    _cloneGameNames[c.pkg] = preset?.name ?? '';
                  });
                },
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  Expanded(
                    child: TextField(
                      controller: placeCtrl,
                      keyboardType: TextInputType.number,
                      style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 12),
                      decoration: const InputDecoration(
                        labelText: 'Place ID',
                        isDense: true,
                        hintText: 'e.g. 2753915549',
                      ),
                      onChanged: (v) {
                        final match = kFamousGames.where((g) => g.placeId == v.trim()).firstOrNull;
                        setState(() => _cloneGameNames[c.pkg] = match?.name ?? '');
                      },
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: TextField(
                      controller: vipCtrl,
                      style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 11.5),
                      decoration: const InputDecoration(
                        labelText: 'VIP Link (Opt)',
                        isDense: true,
                        hintText: 'https://...',
                      ),
                    ),
                  ),
                ],
              ),
            ],
          ),
        );
      }).toList(),
    );
  }

  Widget _buildScriptModeToggle() {
    Widget option(String id, String title, String detail, IconData icon, Color color) {
      final selected = _scriptMode == id;
      return Semantics(
        selected: selected,
        button: true,
        child: InkWell(
          borderRadius: BorderRadius.circular(14),
          onTap: () => setState(() => _scriptMode = id),
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 180),
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(14),
              border: Border.all(color: selected ? color : CyberColors.border),
              gradient: LinearGradient(colors: [
                selected ? color.withValues(alpha: 0.19) : CyberColors.surfaceElevated,
                CyberColors.bg,
              ]),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [
                    Icon(icon, color: color, size: 22),
                    Icon(selected ? Icons.check_circle_rounded : Icons.circle_outlined,
                        color: selected ? color : CyberColors.textMuted, size: 19),
                  ],
                ),
                const SizedBox(height: 10),
                Text(title, style: const TextStyle(color: CyberColors.textPrimary,
                    fontWeight: FontWeight.w800, fontSize: 14)),
                const SizedBox(height: 3),
                Text(detail, style: const TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
              ],
            ),
          ),
        ),
      );
    }

    final shared = option('same', 'Same script', 'One setup for all clones',
        Icons.layers_rounded, CyberColors.emerald);
    final separate = option('different', 'Per clone', 'Pick scripts and keys individually',
        Icons.tune_rounded, CyberColors.violet);
    return LayoutBuilder(builder: (context, bounds) {
      if (bounds.maxWidth < 290 || MediaQuery.textScalerOf(context).scale(14) > 19) {
        return Column(children: [shared, const SizedBox(height: 8), separate]);
      }
      return IntrinsicHeight(
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [Expanded(child: shared), const SizedBox(width: 10), Expanded(child: separate)],
        ),
      );
    });
  }

  Widget _buildPerCloneScripts() {
    if (widget.clones.isEmpty) {
      return Container(
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: CyberColors.bg,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: CyberColors.border),
        ),
        child: const Text(
          'No cloned Roblox apps detected yet.',
          style: TextStyle(color: CyberColors.textMuted, fontSize: 12),
        ),
      );
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        ...widget.clones.map((c) {
          final sid = _cloneScriptIds[c.pkg] ?? 'none';
          final choice = kScriptChoices.firstWhere(
            (s) => s.id == sid,
            orElse: () => kScriptChoices.last,
          );
          final autoExec = _cloneScriptAutoExec[c.pkg] == true;
          final username = widget.knownUsernames[c.pkg] ?? '';
          final keyCtrl = _cloneScriptKeyCtrls[c.pkg]!;
          return Container(
            margin: const EdgeInsets.only(bottom: 10),
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: CyberColors.bg,
              borderRadius: BorderRadius.circular(14),
              border: Border.all(
                color: choice.id == 'none' ? CyberColors.border : choice.accent.withValues(alpha: 0.6),
                width: choice.id == 'none' ? 1 : 1.3,
              ),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    CyberTag(text: '#${c.slotNumber}', color: choice.accent),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(username.isEmpty ? c.label : '@$username',
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(color: CyberColors.textPrimary,
                                  fontWeight: FontWeight.w800, fontSize: 14)),
                          Text(c.pkg, overflow: TextOverflow.ellipsis,
                              style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11)),
                        ],
                      ),
                    ),
                    if (autoExec)
                      const Icon(Icons.bolt_rounded, color: CyberColors.emerald, size: 20),
                  ],
                ),
                const SizedBox(height: 8),
                Wrap(
                  spacing: 6,
                  runSpacing: 6,
                  children: kScriptChoices.map((s) {
                    final active = sid == s.id;
                    return InkWell(
                      borderRadius: BorderRadius.circular(8),
                      onTap: () {
                        setState(() {
                          _cloneScriptIds[c.pkg] = s.id;
                          if (!s.supportsAutoExecute) _cloneScriptAutoExec[c.pkg] = false;
                        });
                      },
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
                        decoration: BoxDecoration(
                          color: active ? s.accent.withValues(alpha: 0.18) : CyberColors.surface,
                          borderRadius: BorderRadius.circular(8),
                          border: Border.all(
                            color: active ? s.accent : CyberColors.border,
                            width: active ? 1.4 : 1,
                          ),
                        ),
                        child: Text(
                          active ? '✓ ${s.name}' : s.name,
                          style: TextStyle(
                            color: active ? s.accent : CyberColors.textSecondary,
                            fontSize: 11,
                            fontWeight: FontWeight.w800,
                          ),
                        ),
                      ),
                    );
                  }).toList(),
                ),
                if (choice.id != 'none')
                  Padding(
                    padding: const EdgeInsets.only(top: 10),
                    child: Text(choice.description,
                        style: const TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
                  ),
                if (choice.id != 'none' && choice.supportsAutoExecute)
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    dense: true,
                    activeColor: choice.accent,
                    title: const Text(
                      'Enable AutoExecute',
                      style: TextStyle(color: CyberColors.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w700),
                    ),
                    value: autoExec,
                    onChanged: (v) => setState(() => _cloneScriptAutoExec[c.pkg] = v),
                  ),
                if (choice.requiresKey && (autoExec || choice.id == 'hinahub')) ...[
                  const SizedBox(height: 4),
                  TextField(
                    controller: keyCtrl,
                    style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 11.5),
                    decoration: InputDecoration(
                      labelText: '${choice.name} Key for ${c.label}',
                      hintText: 'Paste key (no spaces)',
                      isDense: true,
                      prefixIcon: Icon(Icons.key_rounded, color: choice.accent, size: 16),
                    ),
                  ),
                ],
                if (choice.id != 'none' && ((choice.getKeyUrl != null && autoExec) || choice.loader.isNotEmpty)) ...[
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 8,
                    runSpacing: 6,
                    children: [
                      if (choice.getKeyUrl != null && autoExec)
                        ElevatedButton.icon(
                          onPressed: () => _copyToClipboard(choice.getKeyUrl!, '${choice.name} Key Link'),
                          style: ElevatedButton.styleFrom(
                            backgroundColor: choice.accent,
                            foregroundColor: CyberColors.bg,
                            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(8)),
                          ),
                          icon: const Icon(Icons.key_rounded, size: 13),
                          label: Text(choice.getKeyLabel ?? 'Get Key', style: const TextStyle(fontSize: 10.5, fontWeight: FontWeight.w900)),
                        ),
                      if (choice.loader.isNotEmpty)
                        OutlinedButton.icon(
                          onPressed: () {
                            final cleanKey = keyCtrl.text.replaceAll(RegExp(r'\s+'), '');
                            final copyText = choice.requiresKey
                                ? 'getgenv().Key = "$cleanKey" ${choice.loader}'
                                : choice.loader;
                            _copyToClipboard(copyText, '${c.label} ${choice.name} Loader');
                          },
                          style: OutlinedButton.styleFrom(
                            side: BorderSide(color: choice.accent.withValues(alpha: 0.55)),
                            foregroundColor: choice.accent,
                            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(8)),
                          ),
                          icon: const Icon(Icons.copy_rounded, size: 13),
                          label: const Text('Copy Loader', style: TextStyle(fontSize: 10.5, fontWeight: FontWeight.w800)),
                        ),
                    ],
                  ),
                ],
              ],
            ),
          );
        }),
      ],
    );
  }

  Widget _buildScriptStep() {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        _buildScriptModeToggle(),
        const Padding(
          padding: EdgeInsets.symmetric(vertical: 14),
          child: Row(
            children: [
              Icon(Icons.folder_open_rounded, color: CyberColors.violet, size: 19),
              SizedBox(width: 10),
              Expanded(
                child: Text(
                  'Root required for AutoExecute. Only existing autoexecute folders '
                  'under Android/data/<clone>/ are used. Missing folders are skipped.',
                  style: TextStyle(color: CyberColors.textSecondary, fontSize: 12, height: 1.4),
                ),
              ),
            ],
          ),
        ),
        if (_scriptMode == 'different')
          _buildPerCloneScripts()
        else
          ...kScriptChoices.map((s) {
        final selected = _selectedScript == s.id;
        return Container(
          margin: const EdgeInsets.only(bottom: 10),
          decoration: BoxDecoration(
            color: selected ? s.accent.withValues(alpha: 0.10) : CyberColors.bg,
            borderRadius: BorderRadius.circular(14),
            border: Border.all(
              color: selected ? s.accent : CyberColors.border,
              width: selected ? 1.6 : 1,
            ),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              InkWell(
                borderRadius: BorderRadius.circular(14),
                onTap: () {
                  setState(() {
                    _selectedScript = s.id;
                    if (!s.supportsAutoExecute) _scriptAutoExecute = false;
                  });
                },
                child: Padding(
                  padding: const EdgeInsets.all(13),
                  child: Row(
                    children: [
                      Icon(
                        selected ? Icons.radio_button_checked_rounded : Icons.radio_button_off_rounded,
                        color: selected ? s.accent : CyberColors.textMuted,
                        size: 20,
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Row(
                              children: [
                                Text(
                                  s.name,
                                  style: const TextStyle(
                                    color: CyberColors.textPrimary,
                                    fontWeight: FontWeight.w800,
                                    fontSize: 13.5,
                                  ),
                                ),
                                const SizedBox(width: 8),
                                Flexible(child: CyberTag(text: s.badge, color: s.accent)),
                              ],
                            ),
                            const SizedBox(height: 3),
                            Text(
                              s.description,
                              style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11),
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
              ),
              if (selected && s.id != 'none')
                Padding(
                  padding: const EdgeInsets.fromLTRB(13, 0, 13, 13),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const Divider(color: CyberColors.border, height: 14),
                      if (s.supportsAutoExecute)
                        SwitchListTile(
                          contentPadding: EdgeInsets.zero,
                          dense: true,
                          activeColor: s.accent,
                          title: Text(
                            'Enable AutoExecute',
                            style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5, fontWeight: FontWeight.w700),
                          ),
                          subtitle: const Text(
                            'Use this loader for all installed clones',
                            style: TextStyle(color: CyberColors.textMuted, fontSize: 10.5),
                          ),
                          value: _scriptAutoExecute,
                          onChanged: (v) => setState(() => _scriptAutoExecute = v),
                        ),
                      if (s.requiresKey && (_scriptAutoExecute || s.id == 'hinahub')) ...[
                        const SizedBox(height: 6),
                        TextField(
                          controller: _scriptKeyCtrl,
                          style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 12),
                          decoration: InputDecoration(
                            labelText: '${s.name} Key (no spaces)',
                            hintText: 'Paste your key here',
                            isDense: true,
                            prefixIcon: Icon(Icons.key_rounded, color: s.accent, size: 17),
                          ),
                        ),
                      ],
                      const SizedBox(height: 8),
                      Wrap(
                        spacing: 8,
                        runSpacing: 8,
                        children: [
                          if (s.getKeyUrl != null && _scriptAutoExecute)
                            ElevatedButton.icon(
                              onPressed: () => _copyToClipboard(s.getKeyUrl!, '${s.name} Key Link'),
                              style: ElevatedButton.styleFrom(
                                backgroundColor: s.accent,
                                foregroundColor: CyberColors.bg,
                                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                              ),
                              icon: const Icon(Icons.key_rounded, size: 15),
                              label: Text(
                                s.getKeyLabel ?? 'Get Key Link',
                                style: const TextStyle(fontSize: 11.5, fontWeight: FontWeight.w900),
                              ),
                            ),
                          if (s.loader.isNotEmpty)
                            OutlinedButton.icon(
                              onPressed: () {
                                final cleanKey = _scriptKeyCtrl.text.replaceAll(RegExp(r'\s+'), '');
                                final copyText = s.requiresKey
                                    ? 'getgenv().Key = "$cleanKey" ${s.loader}'
                                    : s.loader;
                                _copyToClipboard(copyText, '${s.name} Loader');
                              },
                              style: OutlinedButton.styleFrom(
                                side: BorderSide(color: s.accent.withValues(alpha: 0.55)),
                                foregroundColor: s.accent,
                                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                              ),
                              icon: const Icon(Icons.copy_rounded, size: 14),
                              label: const Text('Copy Loader', style: TextStyle(fontSize: 11.5, fontWeight: FontWeight.w800)),
                            ),
                        ],
                      ),
                    ],
                  ),
                ),
            ],
          ),
        );
      }),
      ],
    );
  }
}
