import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../models/clone_models.dart';
import '../services/cloner_bridge.dart';
import '../theme/cyber_theme.dart';
import 'cyber_chrome.dart';

typedef SetupResult = ({RejoinerConfig config, Map<String, String> keyEdits});

const _keyLinks = {
  'buang': 'https://ads.luarmor.net/get_key?for=Anime_Adventures_Buang_Hub-LiMMKaxChzTK',
  'nousigi': 'https://ads.luarmor.net/get_key?for=-dkAHbyOeBCOT',
};

class _ScriptKeyLink extends StatelessWidget {
  const _ScriptKeyLink(this.choice);
  final _ScriptChoice choice;

  @override
  Widget build(BuildContext context) {
    final url = _keyLinks[choice.id]!;
    return OutlinedButton.icon(
      icon: const Icon(Icons.open_in_new_rounded, size: 15),
      label: Text('Get ${choice.name} Key'),
      style: OutlinedButton.styleFrom(
        foregroundColor: choice.accent,
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
        side: BorderSide(color: choice.accent.withValues(alpha: 0.55)),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
      ),
      onPressed: () async {
        final opened = await ClonerBridge.openExternalUrl(url).catchError((_) => false);
        if (!opened && context.mounted) {
          await Clipboard.setData(ClipboardData(text: url));
          if (!context.mounted) return;
          ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(content: Text('Could not open a browser. ${choice.name} link copied.')),
          );
        }
      },
    );
  }
}

class _ScriptChoice {
  final String id;
  final String name;
  final String badge;
  final Color accent;
  final String description;
  final bool supportsAutoExecute;
  final String loader;

  const _ScriptChoice({
    required this.id,
    required this.name,
    required this.badge,
    required this.accent,
    required this.description,
    required this.supportsAutoExecute,
    required this.loader,
  });
}

const List<_ScriptChoice> kScriptChoices = [
  _ScriptChoice(
    id: 'nousigi',
    name: 'Nousigi',
    badge: 'AUTOEXECUTE READY',
    accent: CyberColors.emerald,
    description: 'Use your Nousigi key with AutoExecute.',
    supportsAutoExecute: true,
    loader: 'loadstring(game:HttpGet("https://nousigi.com/loader.lua"))()',
  ),
  _ScriptChoice(
    id: 'buang',
    name: 'Buang',
    badge: 'AUTOEXECUTE READY',
    accent: CyberColors.amber,
    description: 'Use your Buang key with AutoExecute.',
    supportsAutoExecute: true,
    loader: 'loadstring(game:HttpGet("https://raw.githubusercontent.com/buang5516/buanghub/main/BUANGHUB.lua"))()',
  ),
  _ScriptChoice(
    id: 'bigfroot',
    name: 'BigFroot',
    badge: 'NO KEY NEEDED',
    accent: CyberColors.cyan,
    description: 'No key required — supports Delta AutoExecute.',
    supportsAutoExecute: true,
    loader: 'loadstring(game:HttpGet("https://raw.githubusercontent.com/hanniii1/Loader/refs/heads/main/BFLoader.lua"))()',
  ),
  _ScriptChoice(
    id: 'hinahub',
    name: 'Hina Hub',
    badge: 'AUTOEXECUTE READY',
    accent: CyberColors.violet,
    description: 'Complete the key prompt in Hina Hub after launch.',
    supportsAutoExecute: true,
    loader: 'loadstring(game:HttpGet("https://raw.githubusercontent.com/Threeeps/acc/refs/heads/main/HINAHUB"))()',
  ),
  _ScriptChoice(
    id: 'none',
    name: 'None / Skip',
    badge: 'OPTIONAL',
    accent: CyberColors.textSecondary,
    description: 'Do not auto-execute any script.',
    supportsAutoExecute: false,
    loader: '',
  ),
];

/// Console-style 3-step Setup Rejoiner wizard opened from the Configure tab.
/// Step 1: Same Game for all clones OR Different Game for each clone.
/// Step 2: Built-in game presets or custom Place ID / VIP link (shared or per-clone).
/// Step 3: Script selector (Nousigi / Buang / BigFroot / Hina Hub / None) with optional AutoExecute.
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
  late bool _hasIndividualChoices;
  late String _selectedScript;
  late bool _scriptAutoExecute;
  late Map<String, String> _cloneScriptIds;
  late Map<String, bool> _cloneScriptAutoExec;
  String _copiedNotice = '';
  final _keyFields = {for (final id in _keyLinks.keys) id: TextEditingController()};
  final _cleared = <String>{};

  bool _usesKey(String id) => _scriptMode == 'same'
      ? _selectedScript == id && _scriptAutoExecute
      : widget.clones.any((c) => _cloneScriptIds[c.pkg] == id && _cloneScriptAutoExec[c.pkg] == true);

  Widget _keyField(_ScriptChoice choice) {
    final id = choice.id;
    final saved = widget.initialConfig.savedScriptKeys.contains(id);
    final removed = _cleared.contains(id);
    return Padding(
      padding: const EdgeInsets.only(top: 8, bottom: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          TextField(
            key: ValueKey('script-key-$id'),
            controller: _keyFields[id],
            obscureText: true,
            enableSuggestions: false,
            autocorrect: false,
            enableIMEPersonalizedLearning: false,
            keyboardType: TextInputType.visiblePassword,
            inputFormatters: [
              FilteringTextInputFormatter.allow(RegExp(r'[!-~]')),
              LengthLimitingTextInputFormatter(256),
            ],
            decoration: InputDecoration(
              prefixIcon: Icon(Icons.key_rounded, color: choice.accent, size: 18),
              labelText: '${choice.name} key',
              hintText: 'Paste your ${choice.name} key here',
              helperText: removed
                  ? 'Key will be removed when you save.'
                  : saved
                      ? 'Saved. Paste a new key to replace it.'
                      : 'Optional. Leave blank to enter it in the script.',
              helperMaxLines: 2,
              suffixIcon: saved ? IconButton(
                tooltip: removed ? 'Keep saved key' : 'Remove saved key',
                icon: Icon(removed ? Icons.undo : Icons.delete_outline, size: 18),
                onPressed: () => setState(() {
                  _keyFields[id]!.clear();
                  if (removed) {
                    _cleared.remove(id);
                  } else {
                    _cleared.add(id);
                  }
                }),
              ) : null,
            ),
            onChanged: (_) {
              if (removed) setState(() => _cleared.remove(id));
            },
          ),
          _ScriptKeyLink(choice),
        ],
      ),
    );
  }

  @override
  void initState() {
    super.initState();
    final cfg = widget.initialConfig;
    _gameMode = cfg.gameMode == 'different' ? 'different' : 'same';
    _samePlaceCtrl = TextEditingController(text: cfg.targetPlaceId);
    _sameVipCtrl = TextEditingController(text: cfg.privateServerUrl);
    _sameGameName = cfg.targetGameName;

    _scriptMode = cfg.scriptMode == 'different' ? 'different' : 'same';
    _hasIndividualChoices = _scriptMode == 'different';
    _selectedScript = cfg.selectedScript.isNotEmpty ? cfg.selectedScript : 'none';
    _scriptAutoExecute = cfg.scriptAutoExecute;

    _cloneScriptIds = {};
    _cloneScriptAutoExec = {};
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
    }
  }

  @override
  void dispose() {
    for (final ctrl in _keyFields.values) {
      ctrl.dispose();
    }
    _samePlaceCtrl.dispose();
    _sameVipCtrl.dispose();
    for (final ctrl in _clonePlaceCtrls.values) {
      ctrl.dispose();
    }
    for (final ctrl in _cloneVipCtrls.values) {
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
    final choice = kScriptChoices.firstWhere(
      (s) => s.id == _selectedScript,
      orElse: () => kScriptChoices.last,
    );

    final nextScripts = <String, CloneScriptConfig>{...widget.initialConfig.perCloneScripts};
    for (final c in widget.clones) {
      final sid = _cloneScriptIds[c.pkg] ?? 'none';
      final scChoice = kScriptChoices.firstWhere(
        (s) => s.id == sid,
        orElse: () => kScriptChoices.last,
      );
      nextScripts[c.pkg] = CloneScriptConfig(
        scriptId: scChoice.id,
        autoExecute: scChoice.supportsAutoExecute ? (_cloneScriptAutoExec[c.pkg] == true) : false,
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
      perCloneScripts: nextScripts,
      autoRelaunchCrashed: true,
    );
    final edits = <String, String>{
      for (final entry in _keyFields.entries)
        if (_cleared.contains(entry.key))
          entry.key: ''
        else if (_usesKey(entry.key) && entry.value.text.isNotEmpty)
          entry.key: entry.value.text,
    };
    Navigator.of(context).pop((config: updated, keyEdits: edits));
  }

  @override
  Widget build(BuildContext context) {
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;
    final promptText = _step == 0
        ? '> Choose whether all clones join the same game or separate games.'
        : (_step == 1
            ? (_gameMode == 'same'
                ? '> Select a built-in game or paste a custom Place ID / VIP link.'
                : '> Assign a game / Place ID for each of your ${widget.clones.length} clone(s).')
            : '> AutoExecute waits for each clone to create its folders on first launch.');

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
              const Icon(Icons.terminal_rounded, color: CyberColors.emerald, size: 22),
              const SizedBox(width: 8),
              const Expanded(
                child: Text(
                  'SETUP REJOINER',
                  style: TextStyle(
                    color: CyberColors.textPrimary,
                    fontSize: 15,
                    fontWeight: FontWeight.w900,
                    letterSpacing: 1.1,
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
          if (bottomInset == 0) ...[
            const SizedBox(height: 10),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
              decoration: BoxDecoration(
                color: CyberColors.bg,
                borderRadius: BorderRadius.circular(10),
                border: Border.all(color: CyberColors.border),
              ),
              child: Text(
                promptText,
                style: const TextStyle(color: CyberColors.emerald, fontFamily: 'monospace', fontSize: 11.5),
              ),
            ),
          ],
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
                    _step < 2 ? 'NEXT' : 'SAVE & START REJOIN',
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
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: Wrap(
        spacing: 8,
        children: [
          for (final mode in ['same', 'different'])
            ChoiceChip(
              label: Text(mode == 'same' ? 'Same script for all' : 'Per clone'),
              selected: _scriptMode == mode,
              onSelected: (_) => setState(() {
                // Start with the current shared selection, not stale overrides from an earlier save.
                if (mode == 'different' && !_hasIndividualChoices) {
                  for (final clone in widget.clones) {
                    _cloneScriptIds[clone.pkg] = _selectedScript;
                    _cloneScriptAutoExec[clone.pkg] = _scriptAutoExecute;
                  }
                  _hasIndividualChoices = true;
                }
                _scriptMode = mode;
              }),
            ),
        ],
      ),
    );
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
                          if (!active) _cloneScriptAutoExec[c.pkg] = s.supportsAutoExecute;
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
                  Material(
                    type: MaterialType.transparency,
                    child: SwitchListTile(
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
                  ),
                if (choice.loader.isNotEmpty) ...[
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 8,
                    runSpacing: 6,
                    children: [
                        OutlinedButton.icon(
                          onPressed: () {
                            _copyToClipboard(choice.loader, '${c.label} ${choice.name} Loader');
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
        if (_keyLinks.keys.any(_usesKey))
          const Padding(
            padding: EdgeInsets.only(bottom: 8),
            child: Text('Each key is saved in the AutoExecute files of clones using that script.',
                style: TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
          ),
        if (_scriptMode == 'different') ...[
          for (final choice in kScriptChoices)
            if (_keyLinks.containsKey(choice.id) && _usesKey(choice.id)) _keyField(choice),
          _buildPerCloneScripts(),
        ] else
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
                    if (_selectedScript != s.id) {
                      _hasIndividualChoices = false;
                      _scriptAutoExecute = s.supportsAutoExecute;
                    }
                    _selectedScript = s.id;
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
                            Wrap(
                              spacing: 8,
                              runSpacing: 4,
                              crossAxisAlignment: WrapCrossAlignment.center,
                              children: [
                                Text(
                                  s.name,
                                  style: const TextStyle(
                                    color: CyberColors.textPrimary,
                                    fontWeight: FontWeight.w800,
                                    fontSize: 13.5,
                                  ),
                                ),
                                FittedBox(fit: BoxFit.scaleDown, child: CyberTag(text: s.badge, color: s.accent)),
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
                        Material(
                          type: MaterialType.transparency,
                          child: SwitchListTile(
                            contentPadding: EdgeInsets.zero,
                            dense: true,
                            activeColor: s.accent,
                            title: Text(
                              'Enable AutoExecute',
                              style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5, fontWeight: FontWeight.w700),
                            ),
                            subtitle: Text(
                              'Save relife_${s.id}.lua when each clone creates Autoexecute',
                              style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5),
                            ),
                            value: _scriptAutoExecute,
                            onChanged: (v) => setState(() {
                              _scriptAutoExecute = v;
                              _hasIndividualChoices = false;
                            }),
                          ),
                        ),
                      if (_keyLinks.containsKey(s.id) && _scriptAutoExecute) _keyField(s),
                      const SizedBox(height: 8),
                      Wrap(
                        spacing: 8,
                        runSpacing: 8,
                        children: [
                          if (s.loader.isNotEmpty)
                            OutlinedButton.icon(
                              onPressed: () {
                                _copyToClipboard(s.loader, '${s.name} Loader');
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
