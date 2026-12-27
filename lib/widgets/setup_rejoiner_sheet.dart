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
    id: 'antilag',
    name: 'ReLife Anti-Lag',
    badge: 'PRIORITY #1 • REAL PURGE',
    accent: Color(0xFF22D3EE),
    description:
        'Runs first (00_). Actually deletes map parts, Terrain, VFX, textures, lighting, sounds, and other players locally to cut RAM/GPU lag while keeping your character, portals, UI, and farm scripts safe.',
    supportsAutoExecute: true,
    loader: '',
  ),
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
    id: 'custom',
    name: 'Custom Script',
    badge: 'CUSTOM LUA',
    accent: Color(0xFF38BDF8),
    description: 'Paste your own Lua loader or script to auto-run via Delta AutoExecute.',
    supportsAutoExecute: true,
    loader: '',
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
  Iterable<InstalledClone> get _deltaClones => widget.clones.where((c) => c.isDelta);
  int get _lastStep => widget.clones.isEmpty || _deltaClones.isNotEmpty ? 2 : 1;
  late String _gameMode;

  // Shared mode state
  late TextEditingController _samePlaceCtrl;
  late TextEditingController _sameVipCtrl;
  String _sameGameName = '';
  late bool _joinLowPopServers;

  // Per-clone mode state
  late Map<String, TextEditingController> _clonePlaceCtrls;
  late Map<String, TextEditingController> _cloneVipCtrls;
  late Map<String, String> _cloneGameNames;

  // Script step state
  late String _scriptMode; // "same" | "different"
  late bool _hasIndividualChoices;
  late Map<String, bool> _scripts;
  final _cloneScripts = <String, Map<String, bool>>{};
  late TextEditingController _customScriptCtrl;
  final _cloneCustomCtrls = <String, TextEditingController>{};
  String _copiedNotice = '';
  final _keyFields = {for (final id in _keyLinks.keys) id: TextEditingController()};
  final _cleared = <String>{};

  bool _usesKey(String id) => _scriptMode == 'same'
      ? _scripts[id] == true
      : _cloneScripts.values.any((scripts) => scripts[id] == true);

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
    _gameMode = cfg.gameMode == 'different' ? 'different' : 'same';
    _samePlaceCtrl = TextEditingController(text: cfg.targetPlaceId);
    _sameVipCtrl = TextEditingController(text: cfg.privateServerUrl);
    _sameGameName = cfg.targetGameName;
    _joinLowPopServers = cfg.joinLowPopServers;

    _scriptMode = cfg.scriptMode == 'different' ? 'different' : 'same';
    _hasIndividualChoices = _scriptMode == 'different';
    _scripts = {...cfg.scripts};
    _customScriptCtrl = TextEditingController(text: cfg.customScript);
    _clonePlaceCtrls = {};
    _cloneVipCtrls = {};
    _cloneGameNames = {};
    for (final c in widget.clones) {
      final existing = cfg.perCloneTargets[c.pkg];
      _clonePlaceCtrls[c.pkg] = TextEditingController(text: existing?.placeId ?? cfg.targetPlaceId);
      _cloneVipCtrls[c.pkg] = TextEditingController(text: existing?.privateServerUrl ?? '');
      _cloneGameNames[c.pkg] = existing?.gameName ?? cfg.targetGameName;

      if (!c.isDelta) continue;
      final existingScript = cfg.perCloneScripts[c.pkg];
      _cloneScripts[c.pkg] = Map.of(existingScript?.scripts ?? _scripts);
      _cloneCustomCtrls[c.pkg] = TextEditingController(
        text: existingScript != null ? existingScript.customScript : cfg.customScript,
      );
    }
  }

  @override
  void dispose() {
    for (final ctrl in _keyFields.values) {
      ctrl.dispose();
    }
    _customScriptCtrl.dispose();
    for (final ctrl in _cloneCustomCtrls.values) {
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

  static String _extractPlaceIdFromLink(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return '';
    final gamesMatch = RegExp(r'/games/(\d+)', caseSensitive: false).firstMatch(trimmed);
    if (gamesMatch != null) return gamesMatch.group(1) ?? '';
    final paramMatch = RegExp(r'[?&]placeId=(\d+)', caseSensitive: false).firstMatch(trimmed);
    if (paramMatch != null) return paramMatch.group(1) ?? '';
    return '';
  }

  void _applyCustomLinkChange(
    String raw,
    TextEditingController placeCtrl,
    void Function(String name) onGameName,
  ) {
    final extracted = _extractPlaceIdFromLink(raw);
    if (extracted.isNotEmpty && placeCtrl.text.trim().isEmpty) {
      placeCtrl.text = extracted;
      final match = kFamousGames.where((g) => g.placeId == extracted).firstOrNull;
      onGameName(match?.name ?? '');
    }
    setState(() {});
  }

  Future<void> _pasteCustomLink(
    TextEditingController linkCtrl,
    TextEditingController placeCtrl,
    void Function(String name) onGameName,
  ) async {
    final data = await Clipboard.getData(Clipboard.kTextPlain);
    final text = data?.text?.trim() ?? '';
    if (text.isEmpty || !mounted) return;
    linkCtrl.text = text;
    _applyCustomLinkChange(text, placeCtrl, onGameName);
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
    final nextScripts = <String, CloneScriptConfig>{
      ...widget.initialConfig.perCloneScripts,
      if (_scriptMode == 'different')
        for (final entry in _cloneScripts.entries)
          entry.key: CloneScriptConfig(
            scripts: Map.of(entry.value),
            customScript: _cloneCustomCtrls[entry.key]?.text.trim() ?? '',
          ),
    };

    final updated = widget.initialConfig.copyWith(
      gameMode: _gameMode,
      targetPlaceId: samePid,
      targetGameName: samePreset?.name ?? (samePid.isEmpty && sameVip.isEmpty ? '' : _sameGameName),
      privateServerUrl: sameVip,
      perCloneTargets: nextTargets,
      joinLowPopServers: _joinLowPopServers,
      scriptMode: _scriptMode,
      scripts: Map.of(_scripts),
      customScript: _customScriptCtrl.text.trim(),
      perCloneScripts: nextScripts,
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
                ? '> Select a built-in game, enter a Place ID, or paste a custom / VIP link.'
                : '> Assign a game, Place ID, or custom / VIP link for each of your ${widget.clones.length} clone(s).')
            : 'Scripts apply only to Delta Roblox. Tap a selection again to remove it.');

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
              CyberTag(text: 'STEP ${_step + 1}/${_lastStep + 1}', color: CyberColors.emerald),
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
                    if (_step < _lastStep) {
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
                  icon: Icon(_step < _lastStep ? Icons.arrow_forward_rounded : Icons.save_rounded, size: 20),
                  label: Text(
                    _step < _lastStep ? 'NEXT' : 'SAVE SETUP',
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

  Widget _buildLowPopToggleCard() {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
      decoration: BoxDecoration(
        color: CyberColors.bg,
        borderRadius: BorderRadius.circular(12),
        border: Border.all(
          color: _joinLowPopServers
              ? CyberColors.emerald.withValues(alpha: 0.5)
              : CyberColors.border,
        ),
      ),
      child: Material(
        type: MaterialType.transparency,
        child: SwitchListTile(
          key: const ValueKey('low-pop-servers-switch'),
          contentPadding: EdgeInsets.zero,
          dense: true,
          activeColor: CyberColors.emerald,
          secondary: Icon(
            Icons.groups_2_rounded,
            color: _joinLowPopServers ? CyberColors.emerald : CyberColors.textMuted,
            size: 20,
          ),
          title: const Text(
            'Join Low-Population Servers',
            style: TextStyle(color: CyberColors.textPrimary, fontSize: 12.5, fontWeight: FontWeight.w800),
          ),
          subtitle: const Text(
            'Auto-joins the least crowded public server for lower lag (private/VIP links stay unchanged)',
            style: TextStyle(color: CyberColors.textSecondary, fontSize: 11, height: 1.3),
          ),
          value: _joinLowPopServers,
          onChanged: (v) => setState(() => _joinLowPopServers = v),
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
          key: const ValueKey('same-place-id'),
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
          key: const ValueKey('custom-link-same'),
          controller: _sameVipCtrl,
          style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 12),
          decoration: InputDecoration(
            labelText: 'Custom Link / Private Server (Optional)',
            hintText: 'https://www.roblox.com/share?code=... or roblox://...',
            helperText: 'Supports share links, private/VIP URLs, game URLs, or roblox:// deep links.',
            helperMaxLines: 2,
            prefixIcon: const Icon(Icons.link_rounded, color: CyberColors.cyan, size: 18),
            suffixIcon: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (_sameVipCtrl.text.isNotEmpty)
                  IconButton(
                    tooltip: 'Clear link',
                    icon: const Icon(Icons.clear_rounded, size: 17, color: CyberColors.textMuted),
                    onPressed: () => setState(() => _sameVipCtrl.clear()),
                  ),
                IconButton(
                  tooltip: 'Paste link',
                  icon: const Icon(Icons.content_paste_rounded, size: 17, color: CyberColors.cyan),
                  onPressed: () => _pasteCustomLink(
                    _sameVipCtrl,
                    _samePlaceCtrl,
                    (name) => _sameGameName = name,
                  ),
                ),
              ],
            ),
          ),
          onChanged: (v) => _applyCustomLinkChange(
            v,
            _samePlaceCtrl,
            (name) => _sameGameName = name,
          ),
        ),
        const SizedBox(height: 12),
        _buildLowPopToggleCard(),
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
      children: [
        _buildLowPopToggleCard(),
        const SizedBox(height: 12),
        ...widget.clones.map((c) {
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
              TextField(
                key: ValueKey('place-id-${c.pkg}'),
                controller: placeCtrl,
                keyboardType: TextInputType.number,
                style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 12),
                decoration: const InputDecoration(
                  labelText: 'Place ID',
                  isDense: true,
                  hintText: 'e.g. 2753915549',
                  prefixIcon: Icon(Icons.tag_rounded, color: CyberColors.emerald, size: 16),
                ),
                onChanged: (v) {
                  final match = kFamousGames.where((g) => g.placeId == v.trim()).firstOrNull;
                  setState(() => _cloneGameNames[c.pkg] = match?.name ?? '');
                },
              ),
              const SizedBox(height: 8),
              TextField(
                key: ValueKey('custom-link-${c.pkg}'),
                controller: vipCtrl,
                style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 11.5),
                decoration: InputDecoration(
                  labelText: 'Custom Link / Private Server (Opt)',
                  isDense: true,
                  hintText: 'https://www.roblox.com/share?code=... or roblox://...',
                  prefixIcon: const Icon(Icons.link_rounded, color: CyberColors.cyan, size: 16),
                  suffixIcon: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      if (vipCtrl.text.isNotEmpty)
                        IconButton(
                          tooltip: 'Clear link',
                          icon: const Icon(Icons.clear_rounded, size: 16, color: CyberColors.textMuted),
                          onPressed: () => setState(() => vipCtrl.clear()),
                        ),
                      IconButton(
                        tooltip: 'Paste link',
                        icon: const Icon(Icons.content_paste_rounded, size: 16, color: CyberColors.cyan),
                        onPressed: () => _pasteCustomLink(
                          vipCtrl,
                          placeCtrl,
                          (name) => _cloneGameNames[c.pkg] = name,
                        ),
                      ),
                    ],
                  ),
                ),
                onChanged: (v) => _applyCustomLinkChange(
                  v,
                  placeCtrl,
                  (name) => _cloneGameNames[c.pkg] = name,
                ),
              ),
            ],
          ),
        );
      }),
      ],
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
                  for (final clone in _deltaClones) {
                    _cloneScripts[clone.pkg] = Map.of(_scripts);
                    _cloneCustomCtrls[clone.pkg]?.text = _customScriptCtrl.text;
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

  Widget _customScriptEditor({
    required Key fieldKey,
    required TextEditingController controller,
    required String label,
    required Color accent,
  }) {
    return Padding(
      padding: const EdgeInsets.only(top: 6, bottom: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          TextField(
            key: fieldKey,
            controller: controller,
            minLines: 3,
            maxLines: 7,
            autocorrect: false,
            enableSuggestions: false,
            keyboardType: TextInputType.multiline,
            style: const TextStyle(color: CyberColors.textPrimary, fontFamily: 'monospace', fontSize: 11.5),
            decoration: InputDecoration(
              labelText: label,
              hintText: 'loadstring(game:HttpGet("https://..."))()',
              alignLabelWithHint: true,
              helperText: 'Saved as relife_custom.lua in Delta Autoexecute when AutoExecute is ON.',
              helperMaxLines: 2,
            ),
            onChanged: (_) {
              if (_scriptMode == 'same') _hasIndividualChoices = false;
            },
          ),
          const SizedBox(height: 6),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: [
              OutlinedButton.icon(
                onPressed: () async {
                  final clip = (await Clipboard.getData('text/plain'))?.text?.trim() ?? '';
                  if (clip.isEmpty || !mounted) return;
                  setState(() {
                    controller.text = clip;
                    if (_scriptMode == 'same') _hasIndividualChoices = false;
                  });
                },
                style: OutlinedButton.styleFrom(
                  side: BorderSide(color: accent.withValues(alpha: 0.55)),
                  foregroundColor: accent,
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                  shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                ),
                icon: const Icon(Icons.content_paste_rounded, size: 14),
                label: const Text('Paste', style: TextStyle(fontSize: 11.5, fontWeight: FontWeight.w800)),
              ),
              OutlinedButton.icon(
                onPressed: () {
                  if (controller.text.trim().isNotEmpty) {
                    _copyToClipboard(controller.text.trim(), label);
                  }
                },
                style: OutlinedButton.styleFrom(
                  side: const BorderSide(color: CyberColors.border),
                  foregroundColor: CyberColors.textSecondary,
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                  shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                ),
                icon: const Icon(Icons.copy_rounded, size: 14),
                label: const Text('Copy', style: TextStyle(fontSize: 11.5, fontWeight: FontWeight.w700)),
              ),
              OutlinedButton.icon(
                onPressed: () => setState(() {
                  controller.clear();
                  if (_scriptMode == 'same') _hasIndividualChoices = false;
                }),
                style: OutlinedButton.styleFrom(
                  side: const BorderSide(color: CyberColors.border),
                  foregroundColor: CyberColors.crimson,
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                  shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                ),
                icon: const Icon(Icons.delete_outline_rounded, size: 14),
                label: const Text('Clear', style: TextStyle(fontSize: 11.5, fontWeight: FontWeight.w700)),
              ),
            ],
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
        ..._deltaClones.map((c) {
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
                      if (choice.loader.isNotEmpty)
                        IconButton(
                          tooltip: 'Copy ${choice.name} loader',
                          color: choice.accent,
                          icon: const Icon(Icons.copy_rounded, size: 16),
                          onPressed: () => _copyToClipboard(choice.loader, '${c.label} ${choice.name} Loader'),
                        ),
                    ],
                  ),
                if (scripts.containsKey('custom'))
                  _customScriptEditor(
                    fieldKey: ValueKey('custom-script-${c.pkg}'),
                    controller: _cloneCustomCtrls[c.pkg]!,
                    label: '${c.label} Custom Lua Script',
                    accent: const Color(0xFF38BDF8),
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
                      if (s.id == 'custom')
                        _customScriptEditor(
                          fieldKey: const ValueKey('custom-script-shared'),
                          controller: _customScriptCtrl,
                          label: 'Custom Lua Script',
                          accent: s.accent,
                        ),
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
