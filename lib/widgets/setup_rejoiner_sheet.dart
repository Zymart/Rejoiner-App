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
    description: 'Clear the selection. Saving removes these ReLife scripts from Autoexecute.',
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
  final bool showModeTabs;
  final bool initialLiveMode;

  const SetupRejoinerSheet({
    super.key,
    required this.initialConfig,
    required this.clones,
    this.knownUsernames = const {},
    this.showModeTabs = false,
    this.initialLiveMode = false,
  });

  @override
  State<SetupRejoinerSheet> createState() => _SetupRejoinerSheetState();
}

class _ModeDraft {
  String gameMode;
  final TextEditingController samePlaceCtrl;
  final TextEditingController sameVipCtrl;
  String sameGameName;
  final Map<String, TextEditingController> clonePlaceCtrls = {};
  final Map<String, TextEditingController> cloneVipCtrls = {};
  final Map<String, String> cloneGameNames = {};
  String scriptMode;
  bool hasIndividualChoices;
  final Map<String, bool> scripts;
  final Map<String, Map<String, bool>> cloneScripts = {};

  _ModeDraft.fromProfile(RejoinerModeProfile prof, List<InstalledClone> clones)
      : gameMode = prof.gameMode == 'different' ? 'different' : 'same',
        samePlaceCtrl = TextEditingController(text: prof.targetPlaceId),
        sameVipCtrl = TextEditingController(text: prof.privateServerUrl),
        sameGameName = prof.targetGameName,
        scriptMode = prof.scriptMode == 'different' ? 'different' : 'same',
        hasIndividualChoices = prof.scriptMode == 'different',
        scripts = {...prof.scripts} {
    for (final c in clones) {
      final existing = prof.perCloneTargets[c.pkg];
      clonePlaceCtrls[c.pkg] = TextEditingController(text: existing?.placeId ?? prof.targetPlaceId);
      cloneVipCtrls[c.pkg] = TextEditingController(text: existing?.privateServerUrl ?? '');
      cloneGameNames[c.pkg] = existing?.gameName ?? prof.targetGameName;
      cloneScripts[c.pkg] = Map.of(prof.perCloneScripts[c.pkg]?.scripts ?? scripts);
    }
  }

  bool usesKey(String id) => scriptMode == 'same'
      ? scripts[id] == true
      : cloneScripts.values.any((s) => s[id] == true);

  RejoinerModeProfile toProfile(List<InstalledClone> clones, Map<String, CloneScriptConfig> prevPerCloneScripts) {
    final nextTargets = <String, CloneTargetConfig>{};
    for (final c in clones) {
      final pid = clonePlaceCtrls[c.pkg]?.text.trim() ?? '';
      final vip = cloneVipCtrls[c.pkg]?.text.trim() ?? '';
      final presetMatch = kFamousGames.where((g) => g.placeId.isNotEmpty && g.placeId == pid).firstOrNull;
      final gName = presetMatch?.name ?? cloneGameNames[c.pkg] ?? '';
      nextTargets[c.pkg] = CloneTargetConfig(
        placeId: pid,
        privateServerUrl: vip,
        gameName: pid.isEmpty && vip.isEmpty ? '' : gName,
      );
    }
    final samePid = samePlaceCtrl.text.trim();
    final sameVip = sameVipCtrl.text.trim();
    final samePreset = kFamousGames.where((g) => g.placeId.isNotEmpty && g.placeId == samePid).firstOrNull;
    final nextScripts = <String, CloneScriptConfig>{
      ...prevPerCloneScripts,
      if (scriptMode == 'different')
        for (final entry in cloneScripts.entries)
          entry.key: CloneScriptConfig(scripts: Map.of(entry.value)),
    };
    return RejoinerModeProfile(
      gameMode: gameMode,
      targetPlaceId: samePid,
      targetGameName: samePreset?.name ?? (samePid.isEmpty && sameVip.isEmpty ? '' : sameGameName),
      privateServerUrl: sameVip,
      perCloneTargets: nextTargets,
      scriptMode: scriptMode,
      scripts: Map.of(scripts),
      perCloneScripts: nextScripts,
    );
  }

  void dispose() {
    samePlaceCtrl.dispose();
    sameVipCtrl.dispose();
    for (final ctrl in clonePlaceCtrls.values) {
      ctrl.dispose();
    }
    for (final ctrl in cloneVipCtrls.values) {
      ctrl.dispose();
    }
  }
}

class _SetupRejoinerSheetState extends State<SetupRejoinerSheet> {
  int _step = 0; // 0 = mode, 1 = games, 2 = script
  late bool _editingLive;
  late _ModeDraft _normalDraft;
  late _ModeDraft _liveDraft;
  String _copiedNotice = '';
  final _keyFields = {for (final id in _keyLinks.keys) id: TextEditingController()};
  final _cleared = <String>{};

  _ModeDraft get _draft => _editingLive ? _liveDraft : _normalDraft;
  List<InstalledClone> get _activeClones {
    if (!widget.showModeTabs) return widget.clones;
    return widget.clones.where((c) => _editingLive ? c.isHeadless : !c.isHeadless).toList();
  }

  String get _gameMode => _draft.gameMode;
  set _gameMode(String v) => _draft.gameMode = v;
  TextEditingController get _samePlaceCtrl => _draft.samePlaceCtrl;
  TextEditingController get _sameVipCtrl => _draft.sameVipCtrl;
  String get _sameGameName => _draft.sameGameName;
  set _sameGameName(String v) => _draft.sameGameName = v;
  Map<String, TextEditingController> get _clonePlaceCtrls => _draft.clonePlaceCtrls;
  Map<String, TextEditingController> get _cloneVipCtrls => _draft.cloneVipCtrls;
  Map<String, String> get _cloneGameNames => _draft.cloneGameNames;
  String get _scriptMode => _draft.scriptMode;
  set _scriptMode(String v) => _draft.scriptMode = v;
  bool get _hasIndividualChoices => _draft.hasIndividualChoices;
  set _hasIndividualChoices(bool v) => _draft.hasIndividualChoices = v;
  Map<String, bool> get _scripts => _draft.scripts;
  Map<String, Map<String, bool>> get _cloneScripts => _draft.cloneScripts;

  bool _usesKey(String id) => _draft.usesKey(id);
  bool _anyDraftUsesKey(String id) =>
      _normalDraft.usesKey(id) || (widget.showModeTabs && _liveDraft.usesKey(id));

  void _toggleScript(Map<String, bool> scripts, _ScriptChoice choice) {
    setState(() {
      if (choice.id == 'none') {
        scripts.clear();
      } else if (scripts.containsKey(choice.id)) {
        scripts.remove(choice.id);
      } else {
        scripts[choice.id] = choice.supportsAutoExecute;
      }
      if (_scriptMode == 'same') _hasIndividualChoices = false;
    });
  }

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
    _editingLive = widget.showModeTabs && widget.initialLiveMode;
    final normalClones = widget.showModeTabs
        ? widget.clones.where((c) => !c.isHeadless).toList()
        : widget.clones;
    final liveClones = widget.clones.where((c) => c.isHeadless).toList();
    _normalDraft = _ModeDraft.fromProfile(cfg.normalProfile(), normalClones);
    _liveDraft = _ModeDraft.fromProfile(cfg.effectiveLiveProfile(), liveClones);
  }

  @override
  void dispose() {
    for (final ctrl in _keyFields.values) {
      ctrl.dispose();
    }
    _normalDraft.dispose();
    _liveDraft.dispose();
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
    final normalClones = widget.showModeTabs
        ? widget.clones.where((c) => !c.isHeadless).toList()
        : widget.clones;
    final liveClones = widget.clones.where((c) => c.isHeadless).toList();
    final normalProf = _normalDraft.toProfile(normalClones, widget.initialConfig.perCloneScripts);
    final liveProf = widget.showModeTabs
        ? _liveDraft.toProfile(liveClones, widget.initialConfig.liveProfile?.perCloneScripts ?? const {})
        : widget.initialConfig.liveProfile;

    final updated = widget.initialConfig.copyWith(
      gameMode: normalProf.gameMode,
      targetPlaceId: normalProf.targetPlaceId,
      targetGameName: normalProf.targetGameName,
      privateServerUrl: normalProf.privateServerUrl,
      perCloneTargets: normalProf.perCloneTargets,
      scriptMode: normalProf.scriptMode,
      scripts: normalProf.scripts,
      perCloneScripts: normalProf.perCloneScripts,
      liveProfile: liveProf,
    );
    final edits = <String, String>{
      for (final entry in _keyFields.entries)
        if (_cleared.contains(entry.key))
          entry.key: ''
        else if (_anyDraftUsesKey(entry.key) && entry.value.text.isNotEmpty)
          entry.key: entry.value.text,
    };
    Navigator.of(context).pop((config: updated, keyEdits: edits));
  }

  Widget _buildModeProfileTabs() {
    final normalCount = widget.clones.where((c) => !c.isHeadless).length;
    final liveCount = widget.clones.where((c) => c.isHeadless).length;
    Widget pill({
      required bool selected,
      required bool isCurrentActive,
      required IconData icon,
      required String label,
      required Color accent,
      required VoidCallback onTap,
    }) {
      return Expanded(
        child: InkWell(
          onTap: onTap,
          borderRadius: BorderRadius.circular(11),
          child: Container(
            padding: const EdgeInsets.symmetric(vertical: 9, horizontal: 10),
            decoration: BoxDecoration(
              color: selected ? accent.withValues(alpha: 0.16) : CyberColors.bg,
              borderRadius: BorderRadius.circular(11),
              border: Border.all(
                color: selected ? accent : CyberColors.border,
                width: selected ? 1.5 : 1,
              ),
            ),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Icon(icon, size: 15, color: selected ? accent : CyberColors.textSecondary),
                const SizedBox(width: 6),
                Flexible(
                  child: Text(
                    label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: selected ? accent : CyberColors.textSecondary,
                      fontSize: 11.5,
                      fontWeight: FontWeight.w800,
                    ),
                  ),
                ),
                if (isCurrentActive) ...[
                  const SizedBox(width: 5),
                  Container(
                    width: 6,
                    height: 6,
                    decoration: BoxDecoration(color: accent, shape: BoxShape.circle),
                  ),
                ],
              ],
            ),
          ),
        ),
      );
    }

    return Padding(
      padding: const EdgeInsets.only(top: 10),
      child: Column(
        children: [
          Row(
            children: [
              pill(
                selected: !_editingLive,
                isCurrentActive: !widget.initialLiveMode,
                icon: Icons.layers_rounded,
                label: 'Normal ($normalCount)',
                accent: CyberColors.cyan,
                onTap: () => setState(() => _editingLive = false),
              ),
              const SizedBox(width: 8),
              pill(
                selected: _editingLive,
                isCurrentActive: widget.initialLiveMode,
                icon: Icons.grid_view_rounded,
                label: 'Live ($liveCount)',
                accent: CyberColors.emerald,
                onTap: () => setState(() => _editingLive = true),
              ),
            ],
          ),
          const SizedBox(height: 6),
          Text(
            _editingLive
                ? 'Editing Live Dashboard profile • Only the active mode runs when you Start Rejoiner.'
                : 'Editing Normal Mode profile • Only the active mode runs when you Start Rejoiner.',
            textAlign: TextAlign.center,
            style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;
    final promptText = _step == 0
        ? '> Choose whether all clones join the same game or separate games.'
        : (_step == 1
            ? (_gameMode == 'same'
                ? '> Select a built-in game or paste a custom Place ID / VIP link.'
                : '> Assign a game / Place ID for each of your ${_activeClones.length} clone(s).')
            : 'Select one or more scripts. Tap again to remove one. Save to sync existing Autoexecute folders.');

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
          if (widget.showModeTabs) _buildModeProfileTabs(),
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
                  icon: Icon(_step < 2 ? Icons.arrow_forward_rounded : Icons.save_rounded, size: 20),
                  label: Text(
                    _step < 2 ? 'NEXT' : 'SAVE SETUP',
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
          subtitle: 'Every clone (${_activeClones.length}) will automatically join and rejoin the same game or private server.',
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
          subtitle: 'Pick a custom game, Place ID, or VIP link individually for each of your ${_activeClones.length} installed clone(s).',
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
    final list = _activeClones;
    if (list.isEmpty) {
      return Container(
        width: double.infinity,
        padding: const EdgeInsets.all(20),
        decoration: BoxDecoration(
          color: CyberColors.bg,
          borderRadius: BorderRadius.circular(14),
          border: Border.all(color: CyberColors.border),
        ),
        child: Text(
          widget.showModeTabs && _editingLive
              ? 'No Live In-App (Hidden) clones installed yet.\nCreate hidden clones in the Cloner tab first, then assign each one its own game.'
              : 'No clones installed yet.\nCreate clones in the Cloner tab first, then come back to assign each clone its own game.',
          textAlign: TextAlign.center,
          style: const TextStyle(color: CyberColors.textSecondary, fontSize: 12.5, height: 1.5),
        ),
      );
    }

    return Column(
      children: list.map((c) {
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
              label: Text(mode == 'same' ? 'Same scripts for all' : 'Per clone'),
              selected: _scriptMode == mode,
              onSelected: (_) => setState(() {
                // Start with the current shared selection, not stale overrides from an earlier save.
                if (mode == 'different' && !_hasIndividualChoices) {
                  for (final clone in _activeClones) {
                    _cloneScripts[clone.pkg] = Map.of(_scripts);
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
    final list = _activeClones;
    if (list.isEmpty) {
      return Container(
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: CyberColors.bg,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: CyberColors.border),
        ),
        child: Text(
          widget.showModeTabs && _editingLive
              ? 'No Live In-App (Hidden) clones detected yet.'
              : 'No cloned Roblox apps detected yet.',
          style: const TextStyle(color: CyberColors.textMuted, fontSize: 12),
        ),
      );
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        ...list.map((c) {
          final scripts = _cloneScripts[c.pkg]!;
          final selected = kScriptChoices.where((s) => scripts.containsKey(s.id));
          final accent = selected.firstOrNull?.accent ?? CyberColors.textSecondary;
          final username = widget.knownUsernames[c.pkg] ?? '';
          return Container(
            margin: const EdgeInsets.only(bottom: 10),
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: CyberColors.bg,
              borderRadius: BorderRadius.circular(14),
              border: Border.all(
                color: scripts.isEmpty ? CyberColors.border : accent.withValues(alpha: 0.6),
                width: scripts.isEmpty ? 1 : 1.3,
              ),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    CyberTag(text: '#${c.slotNumber}', color: accent),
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
                    final active = s.id == 'none' ? scripts.isEmpty : scripts.containsKey(s.id);
                    return InkWell(
                      borderRadius: BorderRadius.circular(8),
                      onTap: () => _toggleScript(scripts, s),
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
                for (final choice in selected)
                  Row(
                    children: [
                      Expanded(
                        child: Material(
                          type: MaterialType.transparency,
                          child: SwitchListTile(
                            contentPadding: EdgeInsets.zero,
                            dense: true,
                            activeColor: choice.accent,
                            title: Text('${choice.name} AutoExecute', style: const TextStyle(fontSize: 12)),
                            value: scripts[choice.id] == true,
                            onChanged: (v) => setState(() => scripts[choice.id] = v),
                          ),
                        ),
                      ),
                      IconButton(
                        tooltip: 'Copy ${choice.name} loader',
                        color: choice.accent,
                        icon: const Icon(Icons.copy_rounded, size: 16),
                        onPressed: () => _copyToClipboard(choice.loader, '${c.label} ${choice.name} Loader'),
                      ),
                    ],
                  ),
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
        final selected = s.id == 'none' ? _scripts.isEmpty : _scripts.containsKey(s.id);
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
                onTap: () => _toggleScript(_scripts, s),
                child: Padding(
                  padding: const EdgeInsets.all(13),
                  child: Row(
                    children: [
                      Icon(
                        selected ? Icons.check_box_rounded : Icons.check_box_outline_blank_rounded,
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
                            value: _scripts[s.id] == true,
                            onChanged: (v) => setState(() {
                              _scripts[s.id] = v;
                              _hasIndividualChoices = false;
                            }),
                          ),
                        ),
                      if (_keyLinks.containsKey(s.id) && _scripts[s.id] == true) _keyField(s),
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
