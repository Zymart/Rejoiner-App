import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../services/cloner_bridge.dart';
import '../theme/cyber_theme.dart';
import 'cyber_chrome.dart';

/// Built-in root-powered Delta File Manager for ReLife Shared Master & Android/data clones.
class DeltaFileManagerScreen extends StatefulWidget {
  const DeltaFileManagerScreen({super.key});

  @override
  State<DeltaFileManagerScreen> createState() => _DeltaFileManagerScreenState();
}

class _DeltaFileManagerScreenState extends State<DeltaFileManagerScreen> {
  bool _loading = true;
  bool _syncing = false;
  Map<String, dynamic> _overview = const {};

  // Browser state (when browsing inside a folder)
  String? _currentPath;
  String? _currentRootPath;
  String _currentTitle = '';
  bool _loadingDir = false;
  List<Map<String, dynamic>> _entries = const [];
  String _dirError = '';

  @override
  void initState() {
    super.initState();
    _loadOverview();
  }

  Future<void> _loadOverview() async {
    setState(() => _loading = true);
    try {
      final data = await ClonerBridge.fmGetOverview();
      if (!mounted) return;
      setState(() {
        _overview = data;
        _loading = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _loading = false);
      _snack('Load error: $e', error: true);
    }
  }

  Future<void> _openFolder(String path, {String? rootPath, String? title}) async {
    setState(() {
      _currentPath = path;
      if (rootPath != null) _currentRootPath = rootPath;
      if (title != null) _currentTitle = title;
      _loadingDir = true;
      _dirError = '';
    });
    try {
      final res = await ClonerBridge.fmListDir(path);
      if (!mounted) return;
      if (res['ok'] == true) {
        final raw = (res['entries'] as List<dynamic>?) ?? const [];
        setState(() {
          _entries = raw
              .whereType<Map>()
              .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
              .toList();
          _loadingDir = false;
        });
      } else {
        setState(() {
          _entries = const [];
          _dirError = res['error']?.toString() ?? 'Could not open folder.';
          _loadingDir = false;
        });
      }
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _entries = const [];
        _dirError = '$e';
        _loadingDir = false;
      });
    }
  }

  void _navigateUp() {
    final cur = _currentPath;
    final root = _currentRootPath;
    if (cur == null) return;
    if (root == null || cur == root || !cur.startsWith('$root/')) {
      setState(() {
        _currentPath = null;
        _currentRootPath = null;
        _entries = const [];
      });
      _loadOverview();
      return;
    }
    final parent = cur.substring(0, cur.lastIndexOf('/'));
    _openFolder(parent);
  }

  Future<void> _syncAllNow() async {
    if (_syncing) return;
    setState(() => _syncing = true);
    try {
      final res = await ClonerBridge.fmSyncAllNow();
      if (!mounted) return;
      _snack(
        res['message']?.toString() ?? 'Synced!',
        error: res['ok'] != true,
      );
      if (_currentPath != null) {
        await _openFolder(_currentPath!);
      } else {
        await _loadOverview();
      }
    } catch (e) {
      if (mounted) _snack('Sync error: $e', error: true);
    } finally {
      if (mounted) setState(() => _syncing = false);
    }
  }

  Future<void> _openFileEditor(String path, {String? displayName}) async {
    final res = await ClonerBridge.fmReadFile(path);
    if (!mounted) return;
    if (res['ok'] != true) {
      _snack(res['error']?.toString() ?? 'Could not open file.', error: true);
      return;
    }
    final initial = res['content']?.toString() ?? '';
    final name = displayName ?? path.split('/').last;
    final ctrl = TextEditingController(text: initial);
    bool saving = false;

    final saved = await showDialog<bool>(
      context: context,
      barrierDismissible: false,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => AlertDialog(
          backgroundColor: CyberColors.surface,
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(18),
            side: const BorderSide(color: CyberColors.border),
          ),
          title: Row(
            children: [
              const Icon(Icons.description_rounded, color: CyberColors.cyan, size: 20),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  name,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15),
                ),
              ),
              IconButton(
                tooltip: 'Copy all',
                onPressed: () {
                  Clipboard.setData(ClipboardData(text: ctrl.text));
                  _snack('Copied to clipboard');
                },
                icon: const Icon(Icons.copy_rounded, color: CyberColors.textSecondary, size: 18),
              ),
            ],
          ),
          content: SizedBox(
            width: double.maxFinite,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  path,
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5, fontFamily: 'monospace'),
                ),
                const SizedBox(height: 10),
                TextField(
                  controller: ctrl,
                  maxLines: 12,
                  minLines: 6,
                  style: const TextStyle(
                    color: CyberColors.textPrimary,
                    fontSize: 12,
                    fontFamily: 'monospace',
                    height: 1.35,
                  ),
                  decoration: InputDecoration(
                    filled: true,
                    fillColor: CyberColors.bg,
                    hintText: 'Paste key or Lua script here...',
                    hintStyle: const TextStyle(color: CyberColors.textMuted),
                    border: OutlineInputBorder(
                      borderRadius: BorderRadius.circular(12),
                      borderSide: const BorderSide(color: CyberColors.border),
                    ),
                    enabledBorder: OutlineInputBorder(
                      borderRadius: BorderRadius.circular(12),
                      borderSide: const BorderSide(color: CyberColors.border),
                    ),
                    focusedBorder: OutlineInputBorder(
                      borderRadius: BorderRadius.circular(12),
                      borderSide: const BorderSide(color: CyberColors.cyan),
                    ),
                  ),
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: saving ? null : () => Navigator.pop(ctx, false),
              child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary, fontWeight: FontWeight.w700)),
            ),
            ElevatedButton.icon(
              onPressed: saving
                  ? null
                  : () async {
                      setDlg(() => saving = true);
                      final wr = await ClonerBridge.fmWriteFile(path, ctrl.text);
                      if (!ctx.mounted) return;
                      if (wr['ok'] == true) {
                        Navigator.pop(ctx, true);
                      } else {
                        setDlg(() => saving = false);
                        _snack(wr['error']?.toString() ?? 'Save failed', error: true);
                      }
                    },
              style: ElevatedButton.styleFrom(
                backgroundColor: CyberColors.emerald,
                foregroundColor: CyberColors.bg,
              ),
              icon: saving
                  ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2, color: CyberColors.bg))
                  : const Icon(Icons.save_rounded, size: 17),
              label: const Text('SAVE', style: TextStyle(fontWeight: FontWeight.w900)),
            ),
          ],
        ),
      ),
    );
    ctrl.dispose();
    if (saved == true && mounted) {
      _snack('Saved $name!');
      if (_currentPath != null) {
        await _openFolder(_currentPath!);
      } else {
        await _loadOverview();
      }
    }
  }

  Future<void> _promptNewItem({required bool isDir, String? targetDir}) async {
    final dir = targetDir ?? _currentPath;
    if (dir == null || dir.isEmpty) return;
    final nameCtrl = TextEditingController(text: isDir ? '' : 'custom_script.lua');
    final name = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: const BorderSide(color: CyberColors.border),
        ),
        title: Text(
          isDir ? 'New Folder' : 'New File',
          style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15),
        ),
        content: TextField(
          controller: nameCtrl,
          autofocus: true,
          style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5),
          decoration: InputDecoration(
            filled: true,
            fillColor: CyberColors.bg,
            hintText: isDir ? 'folder_name' : 'script.lua',
            hintStyle: const TextStyle(color: CyberColors.textMuted),
            border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary)),
          ),
          ElevatedButton(
            onPressed: () => Navigator.pop(ctx, nameCtrl.text.trim()),
            style: ElevatedButton.styleFrom(backgroundColor: CyberColors.cyan, foregroundColor: CyberColors.bg),
            child: const Text('Create', style: TextStyle(fontWeight: FontWeight.w900)),
          ),
        ],
      ),
    );
    nameCtrl.dispose();
    if (name == null || name.isEmpty || !mounted) return;
    if (name.contains('/') || name.contains('..')) {
      _snack('Invalid name.', error: true);
      return;
    }
    final fullPath = '${dir.trimRight()}/$name';
    if (isDir) {
      final res = await ClonerBridge.fmCreateDir(fullPath);
      if (!mounted) return;
      _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
      if (_currentPath != null) await _openFolder(_currentPath!);
    } else {
      await _openFileEditor(fullPath, displayName: name);
    }
  }

  Future<void> _confirmDelete(Map<String, dynamic> entry) async {
    final name = entry['name']?.toString() ?? '';
    final path = entry['path']?.toString() ?? '';
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: const BorderSide(color: CyberColors.crimson),
        ),
        title: const Text('Delete item?', style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900)),
        content: Text(
          'Permanently delete "$name"?',
          style: const TextStyle(color: CyberColors.textSecondary, fontSize: 13),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary)),
          ),
          ElevatedButton(
            onPressed: () => Navigator.pop(ctx, true),
            style: ElevatedButton.styleFrom(backgroundColor: CyberColors.crimson, foregroundColor: Colors.white),
            child: const Text('Delete', style: TextStyle(fontWeight: FontWeight.w900)),
          ),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    final res = await ClonerBridge.fmDeletePath(path);
    if (!mounted) return;
    _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
    if (_currentPath != null) await _openFolder(_currentPath!);
  }

  void _snack(String msg, {bool error = false}) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(
        SnackBar(
          behavior: SnackBarBehavior.floating,
          backgroundColor: error ? CyberColors.crimson : CyberColors.surfaceElevated,
          content: Text(msg, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w600, fontSize: 12.5)),
        ),
      );
  }

  String _formatSize(int bytes) {
    if (bytes < 1024) return '${bytes}B';
    if (bytes < 1024 * 1024) return '${(bytes / 1024).toStringAsFixed(1)}KB';
    return '${(bytes / (1024 * 1024)).toStringAsFixed(1)}MB';
  }

  @override
  Widget build(BuildContext context) {
    final inBrowser = _currentPath != null;
    return PopScope(
      canPop: !inBrowser,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && inBrowser) _navigateUp();
      },
      child: CyberGridBackground(
        child: Scaffold(
          backgroundColor: Colors.transparent,
          appBar: AppBar(
            backgroundColor: CyberColors.surface.withValues(alpha: 0.94),
            elevation: 0,
            leading: IconButton(
              onPressed: inBrowser ? _navigateUp : () => Navigator.pop(context),
              icon: const Icon(Icons.arrow_back_rounded, color: CyberColors.textPrimary),
            ),
            title: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  inBrowser ? _currentTitle : 'DELTA FILE MANAGER',
                  style: const TextStyle(
                    color: CyberColors.textPrimary,
                    fontWeight: FontWeight.w900,
                    fontSize: 14.5,
                    letterSpacing: 0.7,
                  ),
                ),
                if (inBrowser)
                  Text(
                    _currentPath!,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5, fontFamily: 'monospace'),
                  ),
              ],
            ),
            actions: [
              if (inBrowser) ...[
                IconButton(
                  tooltip: 'New File',
                  onPressed: () => _promptNewItem(isDir: false),
                  icon: const Icon(Icons.note_add_rounded, color: CyberColors.emerald, size: 21),
                ),
                IconButton(
                  tooltip: 'New Folder',
                  onPressed: () => _promptNewItem(isDir: true),
                  icon: const Icon(Icons.create_new_folder_rounded, color: CyberColors.cyan, size: 21),
                ),
              ],
              IconButton(
                tooltip: 'Refresh',
                onPressed: () => inBrowser ? _openFolder(_currentPath!) : _loadOverview(),
                icon: const Icon(Icons.refresh_rounded, color: CyberColors.cyan, size: 21),
              ),
            ],
            bottom: PreferredSize(
              preferredSize: const Size.fromHeight(1),
              child: Container(height: 1, color: CyberColors.border),
            ),
          ),
          body: inBrowser ? _buildBrowserBody() : _buildOverviewBody(),
        ),
      ),
    );
  }

  Widget _buildOverviewBody() {
    if (_loading) {
      return const Center(child: CircularProgressIndicator(color: CyberColors.cyan));
    }
    final rootOk = _overview['rootAvailable'] == true;
    final hasOrig = _overview['hasOriginalSharedDelta'] == true;
    final origPath = _overview['originalSharedPath']?.toString() ?? '';
    final origAuto = _overview['originalSharedAutoPath']?.toString() ?? '';
    final origLic = _overview['originalSharedLicensePath']?.toString() ?? '';
    final origHasLic = _overview['originalSharedHasLicense'] == true;
    final origAutoCount = (_overview['originalSharedAutoCount'] as num?)?.toInt() ?? 0;

    final masterPath = _overview['masterPath']?.toString() ?? '';
    final masterAuto = _overview['masterAutoPath']?.toString() ?? '';
    final masterLic = _overview['masterLicensePath']?.toString() ?? '';
    final masterHasLic = _overview['masterHasLicense'] == true;
    final masterScripts = (_overview['masterScripts'] as List<dynamic>?)?.map((e) => e.toString()).toList() ?? const [];

    final clones = ((_overview['clones'] as List<dynamic>?) ?? const [])
        .whereType<Map>()
        .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
        .toList();

    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 16, 16, 36),
      children: [
        if (!rootOk)
          Container(
            margin: const EdgeInsets.only(bottom: 14),
            padding: const EdgeInsets.all(14),
            decoration: BoxDecoration(
              color: CyberColors.crimson.withValues(alpha: 0.14),
              borderRadius: BorderRadius.circular(14),
              border: Border.all(color: CyberColors.crimson.withValues(alpha: 0.7)),
            ),
            child: const Row(
              children: [
                Icon(Icons.warning_amber_rounded, color: CyberColors.crimson, size: 22),
                SizedBox(width: 10),
                Expanded(
                  child: Text(
                    'Root (su) is not granted. Enable Root on your cloud phone to inspect or edit clone Android/data folders.',
                    style: TextStyle(color: CyberColors.textPrimary, fontSize: 12, fontWeight: FontWeight.w600),
                  ),
                ),
              ],
            ),
          ),

        // Storage rule status + Sync All Now CTA
        Container(
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: CyberColors.surface.withValues(alpha: 0.94),
            borderRadius: BorderRadius.circular(16),
            border: Border.all(color: CyberColors.cyan.withValues(alpha: 0.45)),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  const Icon(Icons.hub_rounded, color: CyberColors.cyan, size: 20),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Text(
                      hasOrig ? 'ORIGINAL SHARED DELTA DETECTED' : 'RELIFE SHARED MASTER ACTIVE',
                      style: const TextStyle(color: CyberColors.cyan, fontSize: 12.5, fontWeight: FontWeight.w900, letterSpacing: 0.6),
                    ),
                  ),
                  CyberTag(text: hasOrig ? 'SHARED' : 'PER-CLONE', color: hasOrig ? CyberColors.emerald : CyberColors.violet),
                ],
              ),
              const SizedBox(height: 6),
              Text(
                hasOrig
                    ? 'Found built-in $origPath. ReLife syncs both your shared Delta folder and any per-clone folders.'
                    : 'No built-in /sdcard/Delta folder found. ReLife Shared Master holds your Delta key & scripts and auto-syncs into every detected or newly spawned clone folder.',
                style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.8, height: 1.4),
              ),
              const SizedBox(height: 12),
              SizedBox(
                width: double.infinity,
                child: ElevatedButton.icon(
                  onPressed: (_syncing || !rootOk) ? null : _syncAllNow,
                  style: ElevatedButton.styleFrom(
                    backgroundColor: CyberColors.emerald,
                    foregroundColor: CyberColors.bg,
                    padding: const EdgeInsets.symmetric(vertical: 12),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                  ),
                  icon: _syncing
                      ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2, color: CyberColors.bg))
                      : const Icon(Icons.sync_rounded, size: 19),
                  label: Text(
                    _syncing ? 'SYNCING ALL CLONES...' : 'SYNC KEY & SCRIPTS TO ALL CLONES NOW',
                    style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 12.5),
                  ),
                ),
              ),
            ],
          ),
        ),

        const SizedBox(height: 14),

        // ReLife Shared Master Card
        _sectionHeader('RELIFE SHARED MASTER (SOURCE OF TRUTH)', CyberColors.emerald),
        const SizedBox(height: 8),
        Container(
          padding: const EdgeInsets.all(14),
          decoration: BoxDecoration(
            color: CyberColors.surface.withValues(alpha: 0.92),
            borderRadius: BorderRadius.circular(15),
            border: Border.all(color: CyberColors.border),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  const Icon(Icons.folder_special_rounded, color: CyberColors.emerald, size: 22),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Text(
                          'ReLife Shared Delta Vault',
                          style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 13.5),
                        ),
                        Text(
                          '${masterScripts.length} script(s) • ${masterHasLic ? "Delta Key saved" : "No Delta Key saved yet"}',
                          style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.5),
                        ),
                      ],
                    ),
                  ),
                  CyberTag(
                    text: masterHasLic ? 'KEY OK' : 'NO KEY',
                    color: masterHasLic ? CyberColors.emerald : CyberColors.amber,
                  ),
                ],
              ),
              const SizedBox(height: 10),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  _quickChip(
                    icon: Icons.vpn_key_rounded,
                    label: 'Edit License Key',
                    color: CyberColors.amber,
                    onTap: () => _openFileEditor(masterLic, displayName: 'Master Delta License'),
                  ),
                  _quickChip(
                    icon: Icons.code_rounded,
                    label: 'AutoExecute (${masterScripts.length})',
                    color: CyberColors.cyan,
                    onTap: () => _openFolder(masterAuto, rootPath: masterPath, title: 'Master AutoExecute'),
                  ),
                  _quickChip(
                    icon: Icons.note_add_rounded,
                    label: 'Add Custom .lua',
                    color: CyberColors.emerald,
                    onTap: () => _promptNewItem(isDir: false, targetDir: masterAuto),
                  ),
                ],
              ),
            ],
          ),
        ),

        if (hasOrig) ...[
          const SizedBox(height: 14),
          _sectionHeader('ORIGINAL SHARED DELTA (/sdcard/Delta)', CyberColors.cyan),
          const SizedBox(height: 8),
          Container(
            padding: const EdgeInsets.all(14),
            decoration: BoxDecoration(
              color: CyberColors.surface.withValues(alpha: 0.92),
              borderRadius: BorderRadius.circular(15),
              border: Border.all(color: CyberColors.border),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Icon(Icons.sd_storage_rounded, color: CyberColors.cyan, size: 20),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        origPath,
                        style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 12.5, fontFamily: 'monospace'),
                      ),
                    ),
                    CyberTag(text: origHasLic ? 'KEY OK' : 'NO KEY', color: origHasLic ? CyberColors.emerald : CyberColors.amber),
                  ],
                ),
                const SizedBox(height: 10),
                Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    _quickChip(
                      icon: Icons.folder_open_rounded,
                      label: 'Browse Delta',
                      color: CyberColors.cyan,
                      onTap: () => _openFolder(origPath, rootPath: origPath, title: 'Shared Delta'),
                    ),
                    if (origAuto.isNotEmpty)
                      _quickChip(
                        icon: Icons.code_rounded,
                        label: 'AutoExecute ($origAutoCount)',
                        color: CyberColors.emerald,
                        onTap: () => _openFolder(origAuto, rootPath: origPath, title: 'Shared AutoExecute'),
                      ),
                    if (origLic.isNotEmpty)
                      _quickChip(
                        icon: Icons.vpn_key_rounded,
                        label: 'License',
                        color: CyberColors.amber,
                        onTap: () => _openFileEditor(origLic, displayName: 'Shared Delta License'),
                      ),
                  ],
                ),
              ],
            ),
          ),
        ],

        const SizedBox(height: 16),
        _sectionHeader('DETECTED CLONE FOLDERS (${clones.length})', CyberColors.violet),
        const SizedBox(height: 8),
        if (clones.isEmpty)
          const Padding(
            padding: EdgeInsets.symmetric(vertical: 16),
            child: Text(
              'No Roblox/Delta clones installed yet.',
              style: TextStyle(color: CyberColors.textMuted, fontSize: 12.5),
            ),
          )
        else
          ...clones.map((c) {
            final pkg = c['pkg']?.toString() ?? '';
            final label = c['label']?.toString() ?? pkg;
            final isLive = c['isLive'] == true;
            final spawned = c['folderSpawned'] == true;
            final deltaRoot = c['deltaRoot']?.toString() ?? '';
            final autoPath = c['autoexecutePath']?.toString() ?? '';
            final licPath = c['licensePath']?.toString() ?? '';
            final wsPath = c['workspacePath']?.toString() ?? '';
            final hasLic = c['hasLicense'] == true;
            final autoCount = (c['autoexecuteCount'] as num?)?.toInt() ?? 0;

            return Container(
              margin: const EdgeInsets.only(bottom: 10),
              padding: const EdgeInsets.all(13),
              decoration: BoxDecoration(
                color: CyberColors.surface.withValues(alpha: 0.92),
                borderRadius: BorderRadius.circular(14),
                border: Border.all(
                  color: spawned
                      ? (hasLic ? CyberColors.emerald.withValues(alpha: 0.4) : CyberColors.amber.withValues(alpha: 0.45))
                      : CyberColors.border,
                ),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      CyberTag(text: isLive ? 'LIVE' : 'FLOAT', color: isLive ? CyberColors.cyan : CyberColors.violet),
                      const SizedBox(width: 8),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              label,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 13),
                            ),
                            Text(
                              pkg,
                              style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5, fontFamily: 'monospace'),
                            ),
                          ],
                        ),
                      ),
                      CyberTag(
                        text: !spawned ? 'NOT PLAYED' : (hasLic ? 'KEY OK' : 'NO KEY'),
                        color: !spawned ? CyberColors.textMuted : (hasLic ? CyberColors.emerald : CyberColors.amber),
                      ),
                    ],
                  ),
                  if (spawned && deltaRoot.isNotEmpty) ...[
                    const SizedBox(height: 10),
                    Wrap(
                      spacing: 7,
                      runSpacing: 7,
                      children: [
                        _quickChip(
                          icon: Icons.folder_open_rounded,
                          label: 'Files',
                          color: CyberColors.cyan,
                          onTap: () => _openFolder(deltaRoot, rootPath: deltaRoot, title: label),
                        ),
                        if (autoPath.isNotEmpty)
                          _quickChip(
                            icon: Icons.code_rounded,
                            label: 'AutoExecute ($autoCount)',
                            color: CyberColors.emerald,
                            onTap: () => _openFolder(autoPath, rootPath: deltaRoot, title: '$label • AutoExecute'),
                          ),
                        if (licPath.isNotEmpty)
                          _quickChip(
                            icon: Icons.vpn_key_rounded,
                            label: 'License',
                            color: CyberColors.amber,
                            onTap: () => _openFileEditor(licPath, displayName: '$label • license'),
                          ),
                        if (wsPath.isNotEmpty)
                          _quickChip(
                            icon: Icons.workspaces_rounded,
                            label: 'Workspace',
                            color: CyberColors.violet,
                            onTap: () => _openFolder(wsPath, rootPath: deltaRoot, title: '$label • Workspace'),
                          ),
                      ],
                    ),
                  ] else
                    const Padding(
                      padding: EdgeInsets.only(top: 6),
                      child: Text(
                        'Launch this clone once to spawn its Android/data folder — ReLife will auto-sync it right away.',
                        style: TextStyle(color: CyberColors.textMuted, fontSize: 11),
                      ),
                    ),
                ],
              ),
            );
          }),
      ],
    );
  }

  Widget _buildBrowserBody() {
    if (_loadingDir) {
      return const Center(child: CircularProgressIndicator(color: CyberColors.cyan));
    }
    if (_dirError.isNotEmpty) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Text(_dirError, style: const TextStyle(color: CyberColors.crimson, fontSize: 13)),
        ),
      );
    }
    if (_entries.isEmpty) {
      return Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Icon(Icons.folder_off_rounded, color: CyberColors.textMuted, size: 42),
            const SizedBox(height: 10),
            const Text('This folder is empty', style: TextStyle(color: CyberColors.textSecondary, fontSize: 13.5)),
            const SizedBox(height: 12),
            ElevatedButton.icon(
              onPressed: () => _promptNewItem(isDir: false),
              style: ElevatedButton.styleFrom(backgroundColor: CyberColors.emerald, foregroundColor: CyberColors.bg),
              icon: const Icon(Icons.note_add_rounded, size: 17),
              label: const Text('NEW FILE', style: TextStyle(fontWeight: FontWeight.w900)),
            ),
          ],
        ),
      );
    }

    return ListView.separated(
      padding: const EdgeInsets.fromLTRB(14, 12, 14, 32),
      itemCount: _entries.length,
      separatorBuilder: (_, __) => const SizedBox(height: 8),
      itemBuilder: (ctx, i) {
        final e = _entries[i];
        final isDir = e['isDir'] == true;
        final name = e['name']?.toString() ?? '';
        final path = e['path']?.toString() ?? '';
        final size = (e['size'] as num?)?.toInt() ?? 0;

        return Material(
          color: CyberColors.surface.withValues(alpha: 0.92),
          borderRadius: BorderRadius.circular(13),
          child: InkWell(
            borderRadius: BorderRadius.circular(13),
            onTap: () {
              if (isDir) {
                _openFolder(path);
              } else {
                _openFileEditor(path, displayName: name);
              }
            },
            child: Container(
              padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 11),
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(13),
                border: Border.all(color: CyberColors.border),
              ),
              child: Row(
                children: [
                  Icon(
                    isDir
                        ? Icons.folder_rounded
                        : (name.endsWith('.lua') ? Icons.code_rounded : Icons.description_rounded),
                    color: isDir ? CyberColors.cyan : (name == 'license' ? CyberColors.amber : CyberColors.emerald),
                    size: 22,
                  ),
                  const SizedBox(width: 11),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          name,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w700, fontSize: 13),
                        ),
                        Text(
                          isDir ? 'Folder' : _formatSize(size),
                          style: const TextStyle(color: CyberColors.textMuted, fontSize: 11),
                        ),
                      ],
                    ),
                  ),
                  IconButton(
                    tooltip: 'Delete',
                    onPressed: () => _confirmDelete(e),
                    icon: const Icon(Icons.delete_outline_rounded, color: CyberColors.crimson, size: 19),
                  ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }

  Widget _sectionHeader(String title, Color color) => Row(
        children: [
          Container(width: 3, height: 14, decoration: BoxDecoration(color: color, borderRadius: BorderRadius.circular(2))),
          const SizedBox(width: 8),
          Text(
            title,
            style: TextStyle(color: color, fontWeight: FontWeight.w900, fontSize: 11.5, letterSpacing: 0.8),
          ),
        ],
      );

  Widget _quickChip({
    required IconData icon,
    required String label,
    required Color color,
    required VoidCallback onTap,
  }) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(10),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
        decoration: BoxDecoration(
          color: color.withValues(alpha: 0.12),
          borderRadius: BorderRadius.circular(10),
          border: Border.all(color: color.withValues(alpha: 0.45)),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, color: color, size: 15),
            const SizedBox(width: 6),
            Text(label, style: TextStyle(color: color, fontSize: 11.5, fontWeight: FontWeight.w800)),
          ],
        ),
      ),
    );
  }
}
