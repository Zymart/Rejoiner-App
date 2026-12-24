import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../services/cloner_bridge.dart';
import '../theme/cyber_theme.dart';
import 'cyber_chrome.dart';

enum _SortField { name, size, date }

class _ConsoleEntry {
  final String time;
  final String tag;
  final String message;
  final String? path;
  final Color color;

  const _ConsoleEntry({
    required this.time,
    required this.tag,
    required this.message,
    required this.color,
    this.path,
  });
}

class _PaneState {
  String path;
  bool loading = false;
  String error = '';
  List<Map<String, dynamic>> entries = const [];
  final Set<String> selected = <String>{};
  String? searchQuery;

  _PaneState(this.path);
}

/// Full MT Manager / ZArchiver-class Root File Manager built into ReLife.
class DeltaFileManagerScreen extends StatefulWidget {
  const DeltaFileManagerScreen({super.key});

  @override
  State<DeltaFileManagerScreen> createState() => _DeltaFileManagerScreenState();
}

class _DeltaFileManagerScreenState extends State<DeltaFileManagerScreen> {
  // 0 = Home/Quick Access, 1 = Pane A, 2 = Pane B, 3 = Live Console / File Watcher
  int _activeTab = 0;
  bool _loadingOverview = true;
  bool _syncing = false;
  bool _busyOp = false;
  bool _showHidden = true;
  _SortField _sortField = _SortField.name;
  bool _sortAsc = true;

  // Live Console / File Watcher state
  String _watchTargetPkg = 'ALL';
  bool _watching = false;
  bool _watchPolling = false;
  int _watchTrackedCount = 0;
  Timer? _watchTimer;
  final TextEditingController _manualKeyCtrl = TextEditingController();
  final List<_ConsoleEntry> _consoleLogs = <_ConsoleEntry>[];

  Map<String, dynamic> _overview = const {};
  final _PaneState _paneA = _PaneState('/data/media/0');
  final _PaneState _paneB = _PaneState('/data/media/0/Android/data');

  // Shared clipboard for Copy / Move across panes & folders
  List<String> _clipPaths = const [];
  bool _clipMove = false;

  _PaneState get _curPane => _activeTab == 2 ? _paneB : _paneA;
  _PaneState get _otherPane => _activeTab == 2 ? _paneA : _paneB;

  @override
  void initState() {
    super.initState();
    _loadOverview(initPanes: true);
  }

  @override
  void dispose() {
    _watchTimer?.cancel();
    if (_watching) {
      unawaited(ClonerBridge.fmWatchStop());
    }
    _manualKeyCtrl.dispose();
    super.dispose();
  }

  String _nowStamp() {
    final n = DateTime.now();
    String p2(int v) => v.toString().padLeft(2, '0');
    return '${p2(n.hour)}:${p2(n.minute)}:${p2(n.second)}';
  }

  void _addLog(String tag, String message, Color color, {String? path}) {
    if (!mounted) return;
    setState(() {
      _consoleLogs.insert(
        0,
        _ConsoleEntry(time: _nowStamp(), tag: tag, message: message, color: color, path: path),
      );
      if (_consoleLogs.length > 300) {
        _consoleLogs.removeRange(300, _consoleLogs.length);
      }
    });
  }

  Future<void> _toggleWatch() async {
    if (_watching) {
      _watchTimer?.cancel();
      _watchTimer = null;
      await ClonerBridge.fmWatchStop();
      if (!mounted) return;
      setState(() => _watching = false);
      _addLog('STOP', 'Stopped live file watcher.', CyberColors.textMuted);
      return;
    }

    setState(() => _busyOp = true);
    try {
      final res = await ClonerBridge.fmWatchStart(_watchTargetPkg);
      if (!mounted) return;
      if (res['ok'] != true) {
        _snack(res['error']?.toString() ?? 'Could not start watcher.', error: true);
        return;
      }
      final tracked = (res['trackedCount'] as num?)?.toInt() ?? 0;
      final roots = ((res['roots'] as List<dynamic>?) ?? const []).map((e) => e.toString()).join(', ');
      setState(() {
        _watching = true;
        _watchTrackedCount = tracked;
      });
      _addLog(
        'WATCH',
        'Watching $tracked files in [$roots]. Now put your key manually in Delta (or below) — every file change appears live!',
        CyberColors.emerald,
      );
      final existing = ((res['existingKeys'] as List<dynamic>?) ?? const []).whereType<Map>();
      for (final item in existing) {
        final p = item['path']?.toString() ?? '';
        final sz = (item['size'] as num?)?.toInt() ?? 0;
        final pm = item['perms']?.toString() ?? '';
        final ow = item['owner']?.toString() ?? '';
        final se = item['seLinux']?.toString() ?? '';
        final prev = item['preview']?.toString() ?? '';
        _addLog('EXIST', '$p\n${sz}B | $pm | $ow | $se\n→ $prev', CyberColors.cyan, path: p);
      }
      _watchTimer?.cancel();
      _watchTimer = Timer.periodic(const Duration(seconds: 2), (_) => _pollWatchTick());
    } finally {
      if (mounted) setState(() => _busyOp = false);
    }
  }

  Future<void> _pollWatchTick() async {
    if (!_watching || _watchPolling || !mounted) return;
    _watchPolling = true;
    try {
      final res = await ClonerBridge.fmWatchPoll();
      if (!mounted || !_watching) return;
      final tracked = (res['trackedCount'] as num?)?.toInt() ?? _watchTrackedCount;
      if (tracked != _watchTrackedCount) {
        setState(() => _watchTrackedCount = tracked);
      }
      final events = ((res['events'] as List<dynamic>?) ?? const []).whereType<Map>();
      for (final ev in events) {
        final kind = ev['kind']?.toString() ?? 'MODIFIED';
        final p = ev['path']?.toString() ?? '';
        final sz = (ev['size'] as num?)?.toInt() ?? 0;
        final oldSz = (ev['oldSize'] as num?)?.toInt() ?? 0;
        final pm = ev['perms']?.toString() ?? '';
        final ow = ev['owner']?.toString() ?? '';
        final se = ev['seLinux']?.toString() ?? '';
        final prev = ev['preview']?.toString() ?? '';
        final color = kind == 'CREATED'
            ? CyberColors.emerald
            : (kind == 'DELETED' ? CyberColors.crimson : (kind == 'PERMS' ? CyberColors.violet : CyberColors.amber));
        final tag = kind == 'CREATED' ? '+NEW' : (kind == 'DELETED' ? '-DEL' : (kind == 'PERMS' ? '~PRM' : '~MOD'));
        _addLog(
          tag,
          '$p\n${oldSz}B → ${sz}B | $pm | $ow | $se\n→ $prev',
          color,
          path: kind == 'DELETED' ? null : p,
        );
      }
    } catch (_) {
    } finally {
      _watchPolling = false;
    }
  }

  Future<void> _inspectKeysNow() async {
    if (_busyOp) return;
    setState(() => _busyOp = true);
    try {
      final res = await ClonerBridge.fmInspectKeys(_watchTargetPkg);
      if (!mounted) return;
      if (res['ok'] != true) {
        _snack(res['error']?.toString() ?? 'Inspect failed.', error: true);
        return;
      }
      final hits = ((res['hits'] as List<dynamic>?) ?? const []).whereType<Map>().toList();
      final total = (res['totalFiles'] as num?)?.toInt() ?? 0;
      _addLog('SCAN', 'Scanned $total files for $_watchTargetPkg — found ${hits.length} license/key/cache file(s):', CyberColors.cyan);
      for (final h in hits) {
        final p = h['path']?.toString() ?? '';
        final sz = (h['size'] as num?)?.toInt() ?? 0;
        final pm = h['perms']?.toString() ?? '';
        final ow = h['owner']?.toString() ?? '';
        final se = h['seLinux']?.toString() ?? '';
        final prev = h['preview']?.toString() ?? '';
        _addLog('KEY', '$p\n${sz}B | $pm | $ow | $se\n→ $prev', CyberColors.amber, path: p);
      }
    } finally {
      if (mounted) setState(() => _busyOp = false);
    }
  }

  Future<void> _applyManualKeyFromConsole() async {
    final key = _manualKeyCtrl.text.trim();
    if (key.length < 4) {
      _snack('Paste a valid Delta key first.', error: true);
      return;
    }
    setState(() => _busyOp = true);
    try {
      _addLog('KEY', 'Applying manual Delta key (${key.length} chars) to Master & clones...', CyberColors.emerald);
      final res = await ClonerBridge.fmApplyManualKey(key);
      if (!mounted) return;
      final ok = res['ok'] == true;
      _addLog(ok ? 'DONE' : 'ERR', res['message']?.toString() ?? 'Done', ok ? CyberColors.emerald : CyberColors.crimson);
      _snack(res['message']?.toString() ?? 'Done', error: !ok);
      if (_watching) {
        await _pollWatchTick();
      }
      await _loadOverview();
    } finally {
      if (mounted) setState(() => _busyOp = false);
    }
  }

  Future<void> _loadOverview({bool initPanes = false}) async {
    setState(() => _loadingOverview = true);
    try {
      final data = await ClonerBridge.fmGetOverview();
      if (!mounted) return;
      final sRoot = data['storageRoot']?.toString() ?? '/data/media/0';
      final aData = data['androidDataPath']?.toString() ?? '$sRoot/Android/data';
      setState(() {
        _overview = data;
        if (initPanes) {
          _paneA.path = sRoot;
          _paneB.path = aData;
        }
        _loadingOverview = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _loadingOverview = false);
      _snack('Load error: $e', error: true);
    }
  }

  Future<void> _openInPane(_PaneState pane, String path, {int? switchToTab}) async {
    setState(() {
      if (switchToTab != null) _activeTab = switchToTab;
      pane.path = path;
      pane.loading = true;
      pane.error = '';
      pane.selected.clear();
      pane.searchQuery = null;
    });
    try {
      final res = await ClonerBridge.fmListDir(path, showHidden: _showHidden);
      if (!mounted) return;
      if (res['ok'] == true) {
        final raw = (res['entries'] as List<dynamic>?) ?? const [];
        final parsed = raw
            .whereType<Map>()
            .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
            .toList();
        _applySort(parsed);
        setState(() {
          pane.path = res['path']?.toString() ?? path;
          pane.entries = parsed;
          pane.loading = false;
        });
      } else {
        setState(() {
          pane.entries = const [];
          pane.error = res['error']?.toString() ?? 'Could not open folder.';
          pane.loading = false;
        });
      }
    } catch (e) {
      if (!mounted) return;
      setState(() {
        pane.entries = const [];
        pane.error = '$e';
        pane.loading = false;
      });
    }
  }

  void _applySort(List<Map<String, dynamic>> list) {
    list.sort((a, b) {
      final aDir = a['isDir'] == true ? 0 : 1;
      final bDir = b['isDir'] == true ? 0 : 1;
      if (aDir != bDir) return aDir.compareTo(bDir);
      int cmp;
      switch (_sortField) {
        case _SortField.name:
          cmp = a['name'].toString().toLowerCase().compareTo(b['name'].toString().toLowerCase());
          break;
        case _SortField.size:
          final sa = (a['size'] as num?)?.toInt() ?? 0;
          final sb = (b['size'] as num?)?.toInt() ?? 0;
          cmp = sa.compareTo(sb);
          break;
        case _SortField.date:
          final da = (a['modifiedSec'] as num?)?.toInt() ?? 0;
          final db = (b['modifiedSec'] as num?)?.toInt() ?? 0;
          cmp = da.compareTo(db);
          break;
      }
      return _sortAsc ? cmp : -cmp;
    });
  }

  void _goUp(_PaneState pane) {
    if (pane.searchQuery != null) {
      _openInPane(pane, pane.path);
      return;
    }
    if (pane.path == '/' || pane.path.isEmpty) {
      setState(() => _activeTab = 0);
      return;
    }
    final clean = pane.path.endsWith('/') && pane.path.length > 1
        ? pane.path.substring(0, pane.path.length - 1)
        : pane.path;
    final idx = clean.lastIndexOf('/');
    final parent = idx <= 0 ? '/' : clean.substring(0, idx);
    _openInPane(pane, parent);
  }

  Future<void> _runSearch(_PaneState pane) async {
    final ctrl = TextEditingController(text: pane.searchQuery ?? '');
    final q = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: const BorderSide(color: CyberColors.border),
        ),
        title: const Text('Search in Folder', style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15)),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5),
          decoration: InputDecoration(
            filled: true,
            fillColor: CyberColors.bg,
            hintText: 'filename (e.g. .lua, license, .apk)',
            hintStyle: const TextStyle(color: CyberColors.textMuted),
            border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
          ),
          onSubmitted: (v) => Navigator.pop(ctx, v.trim()),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary))),
          ElevatedButton(
            onPressed: () => Navigator.pop(ctx, ctrl.text.trim()),
            style: ElevatedButton.styleFrom(backgroundColor: CyberColors.cyan, foregroundColor: CyberColors.bg),
            child: const Text('Search', style: TextStyle(fontWeight: FontWeight.w900)),
          ),
        ],
      ),
    );
    ctrl.dispose();
    if (q == null || q.isEmpty || !mounted) return;
    setState(() {
      pane.loading = true;
      pane.error = '';
      pane.selected.clear();
      pane.searchQuery = q;
    });
    final res = await ClonerBridge.fmSearchFiles(pane.path, q);
    if (!mounted) return;
    if (res['ok'] == true) {
      final raw = (res['entries'] as List<dynamic>?) ?? const [];
      final parsed = raw.whereType<Map>().map((m) => m.map((k, v) => MapEntry(k.toString(), v))).toList();
      _applySort(parsed);
      setState(() {
        pane.entries = parsed;
        pane.loading = false;
      });
    } else {
      setState(() {
        pane.entries = const [];
        pane.error = res['error']?.toString() ?? 'Search failed.';
        pane.loading = false;
      });
    }
  }

  Future<void> _promptJumpPath(_PaneState pane) async {
    final ctrl = TextEditingController(text: pane.path);
    final next = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: const BorderSide(color: CyberColors.border),
        ),
        title: const Text('Go to Path', style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15)),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5, fontFamily: 'monospace'),
          decoration: InputDecoration(
            filled: true,
            fillColor: CyberColors.bg,
            hintText: '/data/media/0/Android/data',
            hintStyle: const TextStyle(color: CyberColors.textMuted),
            border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
          ),
          onSubmitted: (v) => Navigator.pop(ctx, v.trim()),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary))),
          ElevatedButton(
            onPressed: () => Navigator.pop(ctx, ctrl.text.trim()),
            style: ElevatedButton.styleFrom(backgroundColor: CyberColors.cyan, foregroundColor: CyberColors.bg),
            child: const Text('Open', style: TextStyle(fontWeight: FontWeight.w900)),
          ),
        ],
      ),
    );
    ctrl.dispose();
    if (next != null && next.isNotEmpty && mounted) {
      await _openInPane(pane, next);
    }
  }

  Future<void> _openCodeEditor(String path, {String? displayName}) async {
    final res = await ClonerBridge.fmReadFile(path);
    if (!mounted) return;
    if (res['ok'] != true) {
      _snack(res['error']?.toString() ?? 'Could not open file.', error: true);
      return;
    }
    final initial = res['content']?.toString() ?? '';
    final name = displayName ?? path.split('/').last;
    final ctrl = TextEditingController(text: initial);
    final findCtrl = TextEditingController();
    bool showFind = false;
    bool saving = false;

    final saved = await showDialog<bool>(
      context: context,
      barrierDismissible: false,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) {
          final lines = ctrl.text.isEmpty ? 0 : ctrl.text.split('\n').length;
          return AlertDialog(
            backgroundColor: CyberColors.surface,
            insetPadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 20),
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(18),
              side: const BorderSide(color: CyberColors.border),
            ),
            title: Row(
              children: [
                const Icon(Icons.code_rounded, color: CyberColors.cyan, size: 20),
                const SizedBox(width: 8),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        name,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 14.5),
                      ),
                      Text(
                        '$lines lines • ${ctrl.text.length} chars',
                        style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5),
                      ),
                    ],
                  ),
                ),
                IconButton(
                  tooltip: 'Find',
                  onPressed: () => setDlg(() => showFind = !showFind),
                  icon: Icon(Icons.search_rounded, color: showFind ? CyberColors.cyan : CyberColors.textSecondary, size: 19),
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
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(color: CyberColors.textMuted, fontSize: 10, fontFamily: 'monospace'),
                  ),
                  if (showFind) ...[
                    const SizedBox(height: 8),
                    Row(
                      children: [
                        Expanded(
                          child: TextField(
                            controller: findCtrl,
                            style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12),
                            decoration: InputDecoration(
                              isDense: true,
                              filled: true,
                              fillColor: CyberColors.bg,
                              hintText: 'Find text...',
                              hintStyle: const TextStyle(color: CyberColors.textMuted, fontSize: 12),
                              border: OutlineInputBorder(borderRadius: BorderRadius.circular(10)),
                            ),
                          ),
                        ),
                        const SizedBox(width: 6),
                        ElevatedButton(
                          onPressed: () {
                            final q = findCtrl.text;
                            if (q.isEmpty) return;
                            final start = (ctrl.selection.baseOffset + 1).clamp(0, ctrl.text.length);
                            var idx = ctrl.text.toLowerCase().indexOf(q.toLowerCase(), start);
                            if (idx < 0) idx = ctrl.text.toLowerCase().indexOf(q.toLowerCase());
                            if (idx >= 0) {
                              ctrl.selection = TextSelection(baseOffset: idx, extentOffset: idx + q.length);
                            } else {
                              _snack('Not found: $q');
                            }
                          },
                          style: ElevatedButton.styleFrom(
                            backgroundColor: CyberColors.cyan,
                            foregroundColor: CyberColors.bg,
                            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                          ),
                          child: const Text('Next', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 11.5)),
                        ),
                      ],
                    ),
                  ],
                  const SizedBox(height: 10),
                  Flexible(
                    child: TextField(
                      controller: ctrl,
                      maxLines: 16,
                      minLines: 8,
                      onChanged: (_) => setDlg(() {}),
                      style: const TextStyle(
                        color: CyberColors.textPrimary,
                        fontSize: 12,
                        fontFamily: 'monospace',
                        height: 1.38,
                      ),
                      decoration: InputDecoration(
                        filled: true,
                        fillColor: CyberColors.bg,
                        hintText: 'Write script or text...',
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
                  ),
                ],
              ),
            ),
            actions: [
              TextButton(
                onPressed: saving ? null : () => Navigator.pop(ctx, false),
                child: const Text('Close', style: TextStyle(color: CyberColors.textSecondary, fontWeight: FontWeight.w700)),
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
                style: ElevatedButton.styleFrom(backgroundColor: CyberColors.emerald, foregroundColor: CyberColors.bg),
                icon: saving
                    ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2, color: CyberColors.bg))
                    : const Icon(Icons.save_rounded, size: 17),
                label: const Text('SAVE', style: TextStyle(fontWeight: FontWeight.w900)),
              ),
            ],
          );
        },
      ),
    );
    ctrl.dispose();
    findCtrl.dispose();
    if (saved == true && mounted) {
      _snack('Saved $name!');
      if (_activeTab == 0) {
        await _loadOverview();
      } else {
        await _openInPane(_curPane, _curPane.path);
      }
    }
  }

  Future<void> _promptNewItem({required bool isDir, required String targetDir}) async {
    final ctrl = TextEditingController(text: isDir ? '' : 'new_script.lua');
    final name = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: const BorderSide(color: CyberColors.border),
        ),
        title: Text(isDir ? 'New Folder' : 'New File', style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15)),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5),
          decoration: InputDecoration(
            filled: true,
            fillColor: CyberColors.bg,
            hintText: isDir ? 'folder_name' : 'script.lua',
            hintStyle: const TextStyle(color: CyberColors.textMuted),
            border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
          ),
          onSubmitted: (v) => Navigator.pop(ctx, v.trim()),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary))),
          ElevatedButton(
            onPressed: () => Navigator.pop(ctx, ctrl.text.trim()),
            style: ElevatedButton.styleFrom(backgroundColor: CyberColors.cyan, foregroundColor: CyberColors.bg),
            child: const Text('Create', style: TextStyle(fontWeight: FontWeight.w900)),
          ),
        ],
      ),
    );
    ctrl.dispose();
    if (name == null || name.isEmpty || !mounted) return;
    if (name.contains('/') || name == '..') {
      _snack('Invalid name.', error: true);
      return;
    }
    final base = targetDir == '/' ? '' : targetDir.replaceFirst(RegExp(r'/+$'), '');
    final full = '$base/$name';
    if (isDir) {
      final res = await ClonerBridge.fmCreateDir(full);
      if (!mounted) return;
      _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
      if (_activeTab != 0) await _openInPane(_curPane, _curPane.path);
    } else {
      await _openCodeEditor(full, displayName: name);
    }
  }

  Future<void> _promptRename(Map<String, dynamic> entry) async {
    final oldName = entry['name']?.toString() ?? '';
    final path = entry['path']?.toString() ?? '';
    final ctrl = TextEditingController(text: oldName);
    final next = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: const BorderSide(color: CyberColors.border),
        ),
        title: const Text('Rename', style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15)),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5),
          decoration: InputDecoration(
            filled: true,
            fillColor: CyberColors.bg,
            border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
          ),
          onSubmitted: (v) => Navigator.pop(ctx, v.trim()),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary))),
          ElevatedButton(
            onPressed: () => Navigator.pop(ctx, ctrl.text.trim()),
            style: ElevatedButton.styleFrom(backgroundColor: CyberColors.cyan, foregroundColor: CyberColors.bg),
            child: const Text('Rename', style: TextStyle(fontWeight: FontWeight.w900)),
          ),
        ],
      ),
    );
    ctrl.dispose();
    if (next == null || next.isEmpty || next == oldName || !mounted) return;
    final res = await ClonerBridge.fmRenamePath(path, next);
    if (!mounted) return;
    _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
    if (_activeTab != 0) await _openInPane(_curPane, _curPane.path);
  }

  Future<void> _confirmDelete(List<String> paths) async {
    if (paths.isEmpty) return;
    final label = paths.length == 1 ? '"${paths.first.split('/').last}"' : '${paths.length} selected item(s)';
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: const BorderSide(color: CyberColors.crimson),
        ),
        title: const Text('Delete permanently?', style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900)),
        content: Text('Delete $label? This cannot be undone.', style: const TextStyle(color: CyberColors.textSecondary, fontSize: 13)),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary))),
          ElevatedButton(
            onPressed: () => Navigator.pop(ctx, true),
            style: ElevatedButton.styleFrom(backgroundColor: CyberColors.crimson, foregroundColor: Colors.white),
            child: const Text('Delete', style: TextStyle(fontWeight: FontWeight.w900)),
          ),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    setState(() => _busyOp = true);
    try {
      final res = await ClonerBridge.fmDeletePaths(paths);
      if (!mounted) return;
      _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
      if (_activeTab != 0) await _openInPane(_curPane, _curPane.path);
    } finally {
      if (mounted) setState(() => _busyOp = false);
    }
  }

  Future<void> _pasteHere(_PaneState pane) async {
    if (_clipPaths.isEmpty || _busyOp) return;
    setState(() => _busyOp = true);
    try {
      final res = await ClonerBridge.fmCopyOrMove(_clipPaths, pane.path, move: _clipMove);
      if (!mounted) return;
      _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
      if (res['ok'] == true && _clipMove) {
        setState(() => _clipPaths = const []);
      }
      await _openInPane(pane, pane.path);
    } finally {
      if (mounted) setState(() => _busyOp = false);
    }
  }

  Future<void> _compressSelection(List<String> sources, String destDir) async {
    if (sources.isEmpty) return;
    final defaultName = sources.length == 1
        ? '${sources.first.split('/').last}.zip'
        : 'archive_${DateTime.now().millisecondsSinceEpoch % 10000}.zip';
    final ctrl = TextEditingController(text: defaultName);
    final name = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: const BorderSide(color: CyberColors.border),
        ),
        title: const Text('Compress to ZIP', style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15)),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5),
          decoration: InputDecoration(
            filled: true,
            fillColor: CyberColors.bg,
            hintText: 'archive.zip',
            border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
          ),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary))),
          ElevatedButton(
            onPressed: () => Navigator.pop(ctx, ctrl.text.trim()),
            style: ElevatedButton.styleFrom(backgroundColor: CyberColors.emerald, foregroundColor: CyberColors.bg),
            child: const Text('ZIP', style: TextStyle(fontWeight: FontWeight.w900)),
          ),
        ],
      ),
    );
    ctrl.dispose();
    if (name == null || name.isEmpty || !mounted) return;
    final zipName = name.toLowerCase().endsWith('.zip') ? name : '$name.zip';
    final base = destDir == '/' ? '' : destDir.replaceFirst(RegExp(r'/+$'), '');
    setState(() => _busyOp = true);
    try {
      final res = await ClonerBridge.fmCompressZip(sources, '$base/$zipName');
      if (!mounted) return;
      _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
      if (_activeTab != 0) await _openInPane(_curPane, _curPane.path);
    } finally {
      if (mounted) setState(() => _busyOp = false);
    }
  }

  Future<void> _openArchiveSheet(Map<String, dynamic> entry, _PaneState pane, {bool isApk = false}) async {
    final name = entry['name']?.toString() ?? '';
    final path = entry['path']?.toString() ?? '';
    final stem = name.contains('.') ? name.substring(0, name.lastIndexOf('.')) : '${name}_extracted';
    final base = pane.path == '/' ? '' : pane.path.replaceFirst(RegExp(r'/+$'), '');

    final action = await showModalBottomSheet<String>(
      context: context,
      backgroundColor: Colors.transparent,
      builder: (ctx) => SafeArea(
        top: false,
        child: Container(
          margin: const EdgeInsets.fromLTRB(12, 0, 12, 12),
          padding: const EdgeInsets.fromLTRB(16, 14, 16, 16),
          decoration: BoxDecoration(
            color: CyberColors.surface,
            borderRadius: BorderRadius.circular(20),
            border: Border.all(color: isApk ? CyberColors.emerald : CyberColors.amber),
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(name, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15)),
              const SizedBox(height: 12),
              if (isApk) ...[
                ElevatedButton.icon(
                  onPressed: () => Navigator.pop(ctx, 'install'),
                  style: ElevatedButton.styleFrom(backgroundColor: CyberColors.emerald, foregroundColor: CyberColors.bg, padding: const EdgeInsets.symmetric(vertical: 12)),
                  icon: const Icon(Icons.install_mobile_rounded, size: 19),
                  label: const Text('INSTALL APK SILENTLY (ROOT)', style: TextStyle(fontWeight: FontWeight.w900)),
                ),
                const SizedBox(height: 8),
              ],
              OutlinedButton.icon(
                onPressed: () => Navigator.pop(ctx, 'view'),
                style: OutlinedButton.styleFrom(foregroundColor: CyberColors.cyan, side: const BorderSide(color: CyberColors.cyan), padding: const EdgeInsets.symmetric(vertical: 11)),
                icon: const Icon(Icons.visibility_rounded, size: 18),
                label: Text(isApk ? 'View APK Contents' : 'View Archive Contents', style: const TextStyle(fontWeight: FontWeight.w800)),
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  Expanded(
                    child: OutlinedButton.icon(
                      onPressed: () => Navigator.pop(ctx, 'extract_here'),
                      style: OutlinedButton.styleFrom(foregroundColor: CyberColors.amber, side: const BorderSide(color: CyberColors.amber)),
                      icon: const Icon(Icons.unarchive_rounded, size: 17),
                      label: const Text('Extract Here', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12)),
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: OutlinedButton.icon(
                      onPressed: () => Navigator.pop(ctx, 'extract_sub'),
                      style: OutlinedButton.styleFrom(foregroundColor: CyberColors.violet, side: const BorderSide(color: CyberColors.violet)),
                      icon: const Icon(Icons.folder_zip_rounded, size: 17),
                      label: const Text('To Subfolder', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12)),
                    ),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
    if (action == null || !mounted) return;
    if (action == 'install') {
      setState(() => _busyOp = true);
      _snack('Installing $name via root...');
      try {
        final res = await ClonerBridge.fmInstallApk(path);
        if (mounted) _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
      } finally {
        if (mounted) setState(() => _busyOp = false);
      }
    } else if (action == 'view') {
      final res = await ClonerBridge.fmListZip(path);
      if (!mounted) return;
      if (res['ok'] != true) {
        _snack(res['error']?.toString() ?? 'Could not open archive.', error: true);
        return;
      }
      final items = ((res['entries'] as List<dynamic>?) ?? const []).whereType<Map>().toList();
      await showDialog<void>(
        context: context,
        builder: (ctx) => AlertDialog(
          backgroundColor: CyberColors.surface,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18), side: const BorderSide(color: CyberColors.border)),
          title: Text('$name (${items.length})', overflow: TextOverflow.ellipsis, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 14.5)),
          content: SizedBox(
            width: double.maxFinite,
            height: 360,
            child: ListView.builder(
              itemCount: items.length,
              itemBuilder: (_, i) {
                final it = items[i];
                final isD = it['isDir'] == true;
                final sz = (it['size'] as num?)?.toInt() ?? 0;
                return Padding(
                  padding: const EdgeInsets.symmetric(vertical: 4),
                  child: Row(
                    children: [
                      Icon(isD ? Icons.folder_rounded : Icons.insert_drive_file_rounded, color: isD ? CyberColors.cyan : CyberColors.textSecondary, size: 16),
                      const SizedBox(width: 8),
                      Expanded(child: Text(it['name']?.toString() ?? '', style: const TextStyle(color: CyberColors.textPrimary, fontSize: 11.5, fontFamily: 'monospace'))),
                      if (!isD) Text(_formatSize(sz), style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5)),
                    ],
                  ),
                );
              },
            ),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('Close', style: TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w800))),
          ],
        ),
      );
    } else if (action == 'extract_here' || action == 'extract_sub') {
      final dest = action == 'extract_here' ? pane.path : '$base/$stem';
      setState(() => _busyOp = true);
      try {
        final res = await ClonerBridge.fmExtractZip(path, dest);
        if (!mounted) return;
        _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
        await _openInPane(pane, pane.path);
      } finally {
        if (mounted) setState(() => _busyOp = false);
      }
    }
  }

  Future<void> _openPermissionsDialog(Map<String, dynamic> entry) async {
    final name = entry['name']?.toString() ?? '';
    final path = entry['path']?.toString() ?? '';
    final isDir = entry['isDir'] == true;
    final owner = entry['owner']?.toString() ?? '';
    final perms = entry['perms']?.toString() ?? (isDir ? '755' : '644');
    final modeCtrl = TextEditingController(text: perms);
    bool recursive = false;

    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => AlertDialog(
          backgroundColor: CyberColors.surface,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18), side: const BorderSide(color: CyberColors.border)),
          title: Text('Permissions • $name', overflow: TextOverflow.ellipsis, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 14.5)),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text('Path: $path', style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5, fontFamily: 'monospace')),
              if (owner.isNotEmpty) Text('Owner (uid:gid): $owner', style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.5)),
              const SizedBox(height: 10),
              TextField(
                controller: modeCtrl,
                style: const TextStyle(color: CyberColors.textPrimary, fontSize: 14, fontFamily: 'monospace'),
                decoration: InputDecoration(
                  labelText: 'Octal Mode (chmod)',
                  labelStyle: const TextStyle(color: CyberColors.textSecondary),
                  filled: true,
                  fillColor: CyberColors.bg,
                  border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
                ),
              ),
              const SizedBox(height: 10),
              Wrap(
                spacing: 6,
                runSpacing: 6,
                children: ['660', '644', '755', '770', '777'].map((m) {
                  return ActionChip(
                    backgroundColor: CyberColors.bg,
                    side: const BorderSide(color: CyberColors.border),
                    label: Text(m, style: const TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w800, fontSize: 11.5)),
                    onPressed: () => setDlg(() => modeCtrl.text = m),
                  );
                }).toList(),
              ),
              if (isDir) ...[
                const SizedBox(height: 6),
                CheckboxListTile(
                  value: recursive,
                  onChanged: (v) => setDlg(() => recursive = v == true),
                  contentPadding: EdgeInsets.zero,
                  dense: true,
                  activeColor: CyberColors.emerald,
                  title: const Text('Apply recursively to subfolders', style: TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
                ),
              ],
              const SizedBox(height: 8),
              SizedBox(
                width: double.infinity,
                child: OutlinedButton.icon(
                  onPressed: () async {
                    Navigator.pop(ctx);
                    final res = await ClonerBridge.fmFixMediaPerms(path);
                    if (!mounted) return;
                    _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
                    if (_activeTab != 0) await _openInPane(_curPane, _curPane.path);
                  },
                  style: OutlinedButton.styleFrom(foregroundColor: CyberColors.emerald, side: const BorderSide(color: CyberColors.emerald)),
                  icon: const Icon(Icons.build_circle_rounded, size: 17),
                  label: const Text('Fix Android/data Owner & 0660', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12)),
                ),
              ),
            ],
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary))),
            ElevatedButton(
              onPressed: () async {
                final m = modeCtrl.text.trim();
                Navigator.pop(ctx);
                final res = await ClonerBridge.fmChmodPath(path, m, recursive: recursive);
                if (!mounted) return;
                _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
                if (_activeTab != 0) await _openInPane(_curPane, _curPane.path);
              },
              style: ElevatedButton.styleFrom(backgroundColor: CyberColors.cyan, foregroundColor: CyberColors.bg),
              child: const Text('Apply', style: TextStyle(fontWeight: FontWeight.w900)),
            ),
          ],
        ),
      ),
    );
    modeCtrl.dispose();
  }

  Future<void> _showItemMenu(Map<String, dynamic> entry, _PaneState pane) async {
    final name = entry['name']?.toString() ?? '';
    final path = entry['path']?.toString() ?? '';
    final isDir = entry['isDir'] == true;
    final lower = name.toLowerCase();
    final isZip = lower.endsWith('.zip') || lower.endsWith('.jar');
    final isApk = lower.endsWith('.apk');

    final choice = await showModalBottomSheet<String>(
      context: context,
      backgroundColor: Colors.transparent,
      builder: (ctx) => SafeArea(
        top: false,
        child: Container(
          margin: const EdgeInsets.fromLTRB(12, 0, 12, 12),
          padding: const EdgeInsets.symmetric(vertical: 10),
          decoration: BoxDecoration(
            color: CyberColors.surface,
            borderRadius: BorderRadius.circular(20),
            border: Border.all(color: CyberColors.border),
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 4, 16, 8),
                child: Row(
                  children: [
                    Icon(isDir ? Icons.folder_rounded : Icons.description_rounded, color: CyberColors.cyan, size: 20),
                    const SizedBox(width: 8),
                    Expanded(child: Text(name, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 14))),
                  ],
                ),
              ),
              const Divider(color: CyberColors.border, height: 1),
              if (!isDir) _menuTile(ctx, 'edit', Icons.code_rounded, 'Open in Text / Code Editor', CyberColors.emerald),
              if (isApk) _menuTile(ctx, 'archive', Icons.install_mobile_rounded, 'APK Install / Inspect / Extract', CyberColors.emerald),
              if (isZip) _menuTile(ctx, 'archive', Icons.unarchive_rounded, 'Archive Browse / Extract', CyberColors.amber),
              _menuTile(ctx, 'copy', Icons.copy_rounded, 'Copy', CyberColors.cyan),
              _menuTile(ctx, 'move', Icons.drive_file_move_rounded, 'Move (Cut)', CyberColors.amber),
              _menuTile(ctx, 'copy_other', Icons.swap_horiz_rounded, 'Copy directly to ${_activeTab == 2 ? "Pane A" : "Pane B"}', CyberColors.violet),
              _menuTile(ctx, 'rename', Icons.edit_rounded, 'Rename', CyberColors.textPrimary),
              _menuTile(ctx, 'zip', Icons.folder_zip_rounded, 'Compress to ZIP', CyberColors.cyan),
              _menuTile(ctx, 'perms', Icons.security_rounded, 'Permissions (chmod) & Properties', CyberColors.amber),
              _menuTile(ctx, 'copy_path', Icons.link_rounded, 'Copy Full Path', CyberColors.textSecondary),
              _menuTile(ctx, 'delete', Icons.delete_outline_rounded, 'Delete', CyberColors.crimson),
            ],
          ),
        ),
      ),
    );
    if (choice == null || !mounted) return;
    switch (choice) {
      case 'edit':
        await _openCodeEditor(path, displayName: name);
        break;
      case 'archive':
        await _openArchiveSheet(entry, pane, isApk: isApk);
        break;
      case 'copy':
        setState(() {
          _clipPaths = [path];
          _clipMove = false;
        });
        _snack('Copied "$name" — navigate to destination & tap PASTE.');
        break;
      case 'move':
        setState(() {
          _clipPaths = [path];
          _clipMove = true;
        });
        _snack('Cut "$name" — navigate to destination & tap PASTE.');
        break;
      case 'copy_other':
        setState(() => _busyOp = true);
        try {
          final res = await ClonerBridge.fmCopyOrMove([path], _otherPane.path, move: false);
          if (mounted) _snack(res['message']?.toString() ?? res['error']?.toString() ?? 'Done', error: res['ok'] != true);
        } finally {
          if (mounted) setState(() => _busyOp = false);
        }
        break;
      case 'rename':
        await _promptRename(entry);
        break;
      case 'zip':
        await _compressSelection([path], pane.path);
        break;
      case 'perms':
        await _openPermissionsDialog(entry);
        break;
      case 'copy_path':
        Clipboard.setData(ClipboardData(text: path));
        _snack('Path copied!');
        break;
      case 'delete':
        await _confirmDelete([path]);
        break;
    }
  }

  Widget _menuTile(BuildContext ctx, String value, IconData icon, String label, Color color) {
    return ListTile(
      dense: true,
      visualDensity: const VisualDensity(vertical: -2),
      leading: Icon(icon, color: color, size: 19),
      title: Text(label, style: TextStyle(color: color == CyberColors.crimson ? CyberColors.crimson : CyberColors.textPrimary, fontWeight: FontWeight.w700, fontSize: 13)),
      onTap: () => Navigator.pop(ctx, value),
    );
  }

  Future<void> _syncAllNow() async {
    if (_syncing) return;
    setState(() => _syncing = true);
    try {
      final res = await ClonerBridge.fmSyncAllNow();
      if (!mounted) return;
      _snack(res['message']?.toString() ?? 'Synced!', error: res['ok'] != true);
      await _loadOverview();
    } catch (e) {
      if (mounted) _snack('Sync error: $e', error: true);
    } finally {
      if (mounted) setState(() => _syncing = false);
    }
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
    if (bytes < 1024 * 1024 * 1024) return '${(bytes / (1024 * 1024)).toStringAsFixed(1)}MB';
    return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(2)}GB';
  }

  @override
  Widget build(BuildContext context) {
    final inPane = _activeTab == 1 || _activeTab == 2;
    final pane = _curPane;
    final selecting = inPane && pane.selected.isNotEmpty;

    return PopScope(
      canPop: !inPane && !selecting,
      onPopInvokedWithResult: (didPop, _) {
        if (didPop) return;
        if (selecting) {
          setState(() => pane.selected.clear());
        } else if (inPane) {
          _goUp(pane);
        }
      },
      child: CyberGridBackground(
        child: Scaffold(
          backgroundColor: Colors.transparent,
          appBar: AppBar(
            backgroundColor: CyberColors.surface.withValues(alpha: 0.95),
            elevation: 0,
            leading: IconButton(
              onPressed: selecting
                  ? () => setState(() => pane.selected.clear())
                  : (inPane ? () => _goUp(pane) : () => Navigator.pop(context)),
              icon: Icon(selecting ? Icons.close_rounded : Icons.arrow_back_rounded, color: CyberColors.textPrimary),
            ),
            title: Text(
              selecting ? '${pane.selected.length} SELECTED' : 'RELIFE FILE MANAGER',
              style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 14.5, letterSpacing: 0.7),
            ),
            actions: [
              if (inPane) ...[
                IconButton(
                  tooltip: 'Search',
                  onPressed: () => _runSearch(pane),
                  icon: const Icon(Icons.search_rounded, color: CyberColors.cyan, size: 21),
                ),
                PopupMenuButton<String>(
                  icon: const Icon(Icons.sort_rounded, color: CyberColors.textSecondary, size: 21),
                  color: CyberColors.surface,
                  onSelected: (v) {
                    setState(() {
                      if (v == 'name') _sortField = _SortField.name;
                      if (v == 'size') _sortField = _SortField.size;
                      if (v == 'date') _sortField = _SortField.date;
                      if (v == 'order') _sortAsc = !_sortAsc;
                      if (v == 'hidden') {
                        _showHidden = !_showHidden;
                        _openInPane(pane, pane.path);
                        return;
                      }
                      _applySort(pane.entries);
                    });
                  },
                  itemBuilder: (_) => [
                    CheckedPopupMenuItem(value: 'name', checked: _sortField == _SortField.name, child: const Text('Sort by Name', style: TextStyle(color: CyberColors.textPrimary, fontSize: 13))),
                    CheckedPopupMenuItem(value: 'size', checked: _sortField == _SortField.size, child: const Text('Sort by Size', style: TextStyle(color: CyberColors.textPrimary, fontSize: 13))),
                    CheckedPopupMenuItem(value: 'date', checked: _sortField == _SortField.date, child: const Text('Sort by Date', style: TextStyle(color: CyberColors.textPrimary, fontSize: 13))),
                    const PopupMenuDivider(),
                    PopupMenuItem(value: 'order', child: Text(_sortAsc ? 'Order: Ascending ↑' : 'Order: Descending ↓', style: const TextStyle(color: CyberColors.cyan, fontSize: 13))),
                    CheckedPopupMenuItem(value: 'hidden', checked: _showHidden, child: const Text('Show Hidden (.files)', style: TextStyle(color: CyberColors.textPrimary, fontSize: 13))),
                  ],
                ),
                IconButton(
                  tooltip: 'New File',
                  onPressed: () => _promptNewItem(isDir: false, targetDir: pane.path),
                  icon: const Icon(Icons.note_add_rounded, color: CyberColors.emerald, size: 20),
                ),
                IconButton(
                  tooltip: 'New Folder',
                  onPressed: () => _promptNewItem(isDir: true, targetDir: pane.path),
                  icon: const Icon(Icons.create_new_folder_rounded, color: CyberColors.cyan, size: 20),
                ),
              ],
              IconButton(
                tooltip: 'Refresh',
                onPressed: () => inPane ? _openInPane(pane, pane.path) : _loadOverview(),
                icon: const Icon(Icons.refresh_rounded, color: CyberColors.cyan, size: 20),
              ),
            ],
            bottom: PreferredSize(
              preferredSize: const Size.fromHeight(44),
              child: Container(
                height: 44,
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                decoration: const BoxDecoration(
                  border: Border(top: BorderSide(color: CyberColors.border), bottom: BorderSide(color: CyberColors.border)),
                ),
                child: Row(
                  children: [
                    _tabPill(0, Icons.dashboard_rounded, 'HOME'),
                    const SizedBox(width: 6),
                    _tabPill(1, Icons.folder_rounded, 'PANE A'),
                    const SizedBox(width: 6),
                    _tabPill(2, Icons.folder_copy_rounded, 'PANE B'),
                    const SizedBox(width: 6),
                    _tabPill(3, Icons.terminal_rounded, _watching ? 'LIVE ●' : 'CONSOLE'),
                  ],
                ),
              ),
            ),
          ),
          body: Column(
            children: [
              if (_busyOp) const LinearProgressIndicator(color: CyberColors.emerald, backgroundColor: CyberColors.surface),
              if (_clipPaths.isNotEmpty && inPane)
                Container(
                  padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                  color: CyberColors.emerald.withValues(alpha: 0.14),
                  child: Row(
                    children: [
                      Icon(_clipMove ? Icons.drive_file_move_rounded : Icons.copy_rounded, color: CyberColors.emerald, size: 18),
                      const SizedBox(width: 8),
                      Expanded(
                        child: Text(
                          '${_clipPaths.length} item(s) ready to ${_clipMove ? "MOVE" : "COPY"}',
                          style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 12),
                        ),
                      ),
                      TextButton(
                        onPressed: () => setState(() => _clipPaths = const []),
                        child: const Text('Clear', style: TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
                      ),
                      ElevatedButton(
                        onPressed: _busyOp ? null : () => _pasteHere(pane),
                        style: ElevatedButton.styleFrom(
                          backgroundColor: CyberColors.emerald,
                          foregroundColor: CyberColors.bg,
                          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                        ),
                        child: const Text('PASTE HERE', style: TextStyle(fontWeight: FontWeight.w900, fontSize: 11.5)),
                      ),
                    ],
                  ),
                ),
              Expanded(
                child: _activeTab == 0
                    ? _buildHomeBody()
                    : (_activeTab == 3 ? _buildConsoleBody() : _buildPaneBody(pane)),
              ),
              if (selecting) _buildMultiSelectBar(pane),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildConsoleBody() {
    final clones = ((_overview['clones'] as List<dynamic>?) ?? const [])
        .whereType<Map>()
        .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
        .toList();

    final targetItems = <DropdownMenuItem<String>>[
      const DropdownMenuItem(value: 'ALL', child: Text('ALL CLONES + /sdcard/Delta', style: TextStyle(fontSize: 12.5))),
      ...clones.map((c) {
        final pkg = c['pkg']?.toString() ?? '';
        final label = c['label']?.toString() ?? pkg;
        final isLive = c['isLive'] == true;
        return DropdownMenuItem(
          value: pkg,
          child: Text(
            '${isLive ? "[LIVE]" : "[FLOAT]"} $label ($pkg)',
            overflow: TextOverflow.ellipsis,
            style: const TextStyle(fontSize: 12),
          ),
        );
      }),
    ];
    final validValues = targetItems.map((e) => e.value).toSet();
    final safeTarget = validValues.contains(_watchTargetPkg) ? _watchTargetPkg : 'ALL';

    return Column(
      children: [
        // Controls panel
        Container(
          padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
          color: CyberColors.surface.withValues(alpha: 0.92),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  const Text('TARGET:', style: TextStyle(color: CyberColors.textSecondary, fontWeight: FontWeight.w900, fontSize: 11)),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 10),
                      decoration: BoxDecoration(
                        color: CyberColors.bg,
                        borderRadius: BorderRadius.circular(10),
                        border: Border.all(color: CyberColors.border),
                      ),
                      child: DropdownButtonHideUnderline(
                        child: DropdownButton<String>(
                          value: safeTarget,
                          isExpanded: true,
                          dropdownColor: CyberColors.surface,
                          style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w700),
                          items: targetItems,
                          onChanged: _watching
                              ? null
                              : (v) {
                                  if (v != null) setState(() => _watchTargetPkg = v);
                                },
                        ),
                      ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 10),
              // Manual Delta Key input
              Row(
                children: [
                  Expanded(
                    child: TextField(
                      controller: _manualKeyCtrl,
                      style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5, fontFamily: 'monospace'),
                      decoration: InputDecoration(
                        isDense: true,
                        filled: true,
                        fillColor: CyberColors.bg,
                        hintText: 'Paste Delta key manually here...',
                        hintStyle: const TextStyle(color: CyberColors.textMuted, fontSize: 12),
                        border: OutlineInputBorder(borderRadius: BorderRadius.circular(10), borderSide: const BorderSide(color: CyberColors.border)),
                        enabledBorder: OutlineInputBorder(borderRadius: BorderRadius.circular(10), borderSide: const BorderSide(color: CyberColors.border)),
                      ),
                    ),
                  ),
                  const SizedBox(width: 8),
                  ElevatedButton(
                    onPressed: _busyOp ? null : _applyManualKeyFromConsole,
                    style: ElevatedButton.styleFrom(
                      backgroundColor: CyberColors.amber,
                      foregroundColor: CyberColors.bg,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                    ),
                    child: const Text('PUT KEY', style: TextStyle(fontWeight: FontWeight.w900, fontSize: 11.5)),
                  ),
                ],
              ),
              const SizedBox(height: 10),
              Row(
                children: [
                  Expanded(
                    child: ElevatedButton.icon(
                      onPressed: _busyOp ? null : _toggleWatch,
                      style: ElevatedButton.styleFrom(
                        backgroundColor: _watching ? CyberColors.crimson : CyberColors.emerald,
                        foregroundColor: _watching ? Colors.white : CyberColors.bg,
                        padding: const EdgeInsets.symmetric(vertical: 11),
                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                      ),
                      icon: Icon(_watching ? Icons.stop_rounded : Icons.radar_rounded, size: 18),
                      label: Text(
                        _watching ? 'STOP WATCH ($_watchTrackedCount)' : 'START LIVE WATCHER',
                        style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 11.5),
                      ),
                    ),
                  ),
                  const SizedBox(width: 8),
                  OutlinedButton.icon(
                    onPressed: _busyOp ? null : _inspectKeysNow,
                    style: OutlinedButton.styleFrom(
                      foregroundColor: CyberColors.cyan,
                      side: const BorderSide(color: CyberColors.cyan),
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                    ),
                    icon: const Icon(Icons.troubleshoot_rounded, size: 17),
                    label: const Text('INSPECT', style: TextStyle(fontWeight: FontWeight.w900, fontSize: 11.5)),
                  ),
                ],
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  Expanded(
                    child: Text(
                      _watching
                          ? 'LIVE: Polling /data/data & Android/data every 2s...'
                          : 'Start Watcher, then enter key in Delta to trace writes.',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: _watching ? CyberColors.emerald : CyberColors.textMuted,
                        fontSize: 10.5,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                  if (_consoleLogs.isNotEmpty) ...[
                    InkWell(
                      onTap: () {
                        final text = _consoleLogs.reversed.map((e) => '[${e.time}] [${e.tag}] ${e.message}').join('\n\n');
                        Clipboard.setData(ClipboardData(text: text));
                        _snack('Copied ${_consoleLogs.length} log entries!');
                      },
                      child: const Padding(
                        padding: EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                        child: Text('COPY LOG', style: TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w900, fontSize: 10.5)),
                      ),
                    ),
                    InkWell(
                      onTap: () => setState(() => _consoleLogs.clear()),
                      child: const Padding(
                        padding: EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                        child: Text('CLEAR', style: TextStyle(color: CyberColors.crimson, fontWeight: FontWeight.w900, fontSize: 10.5)),
                      ),
                    ),
                  ],
                ],
              ),
            ],
          ),
        ),
        const Divider(color: CyberColors.border, height: 1),
        Expanded(
          child: Container(
            color: CyberColors.bg.withValues(alpha: 0.92),
            child: _consoleLogs.isEmpty
                ? const Center(
                    child: Padding(
                      padding: EdgeInsets.all(24),
                      child: Text(
                        'CONSOLE READY\n\n'
                        '1. Pick your clone (e.g. #1 com.roblox.live01)\n'
                        '2. Tap START LIVE WATCHER\n'
                        '3. Enter your key manually inside Delta & press Continue\n'
                        '4. Watch every file Delta creates/modifies in real time!\n'
                        '   (Tap any logged file to inspect it, or tap COPY LOG)',
                        textAlign: TextAlign.center,
                        style: TextStyle(color: CyberColors.textMuted, fontSize: 12, fontFamily: 'monospace', height: 1.5),
                      ),
                    ),
                  )
                : ListView.separated(
                    padding: const EdgeInsets.fromLTRB(12, 10, 12, 24),
                    itemCount: _consoleLogs.length,
                    separatorBuilder: (_, __) => const SizedBox(height: 6),
                    itemBuilder: (_, i) {
                      final entry = _consoleLogs[i];
                      return InkWell(
                        onTap: entry.path == null ? null : () => _openCodeEditor(entry.path!),
                        borderRadius: BorderRadius.circular(10),
                        child: Container(
                          padding: const EdgeInsets.all(10),
                          decoration: BoxDecoration(
                            color: CyberColors.surface.withValues(alpha: 0.9),
                            borderRadius: BorderRadius.circular(10),
                            border: Border.all(color: entry.color.withValues(alpha: 0.45)),
                          ),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Row(
                                children: [
                                  Container(
                                    padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                                    decoration: BoxDecoration(
                                      color: entry.color.withValues(alpha: 0.16),
                                      borderRadius: BorderRadius.circular(5),
                                    ),
                                    child: Text(
                                      entry.tag,
                                      style: TextStyle(color: entry.color, fontWeight: FontWeight.w900, fontSize: 10, fontFamily: 'monospace'),
                                    ),
                                  ),
                                  const SizedBox(width: 6),
                                  Text(entry.time, style: const TextStyle(color: CyberColors.textMuted, fontSize: 10, fontFamily: 'monospace')),
                                  const Spacer(),
                                  if (entry.path != null)
                                    const Text('TAP TO OPEN', style: TextStyle(color: CyberColors.cyan, fontSize: 9.5, fontWeight: FontWeight.w800)),
                                ],
                              ),
                              const SizedBox(height: 5),
                              SelectableText(
                                entry.message,
                                style: const TextStyle(color: CyberColors.textPrimary, fontSize: 11, fontFamily: 'monospace', height: 1.35),
                              ),
                            ],
                          ),
                        ),
                      );
                    },
                  ),
          ),
        ),
      ],
    );
  }

  Widget _tabPill(int index, IconData icon, String label) {
    final active = _activeTab == index;
    return Expanded(
      child: InkWell(
        borderRadius: BorderRadius.circular(10),
        onTap: () {
          setState(() => _activeTab = index);
          if (index == 1 && _paneA.entries.isEmpty && !_paneA.loading) _openInPane(_paneA, _paneA.path);
          if (index == 2 && _paneB.entries.isEmpty && !_paneB.loading) _openInPane(_paneB, _paneB.path);
        },
        child: Container(
          alignment: Alignment.center,
          decoration: BoxDecoration(
            color: active ? CyberColors.cyan.withValues(alpha: 0.18) : CyberColors.bg.withValues(alpha: 0.6),
            borderRadius: BorderRadius.circular(10),
            border: Border.all(color: active ? CyberColors.cyan : CyberColors.border),
          ),
          child: Row(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              Icon(icon, color: active ? CyberColors.cyan : CyberColors.textMuted, size: 14),
              const SizedBox(width: 4),
              Flexible(
                child: Text(
                  label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(color: active ? CyberColors.cyan : CyberColors.textSecondary, fontWeight: FontWeight.w900, fontSize: 10.5),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildMultiSelectBar(_PaneState pane) {
    final sel = pane.selected.toList();
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
      decoration: const BoxDecoration(
        color: CyberColors.surface,
        border: Border(top: BorderSide(color: CyberColors.border)),
      ),
      child: SafeArea(
        top: false,
        child: Row(
          mainAxisAlignment: MainAxisAlignment.spaceAround,
          children: [
            _barAction(Icons.select_all_rounded, 'All', CyberColors.textPrimary, () {
              setState(() {
                if (pane.selected.length == pane.entries.length) {
                  pane.selected.clear();
                } else {
                  pane.selected.addAll(pane.entries.map((e) => e['path'].toString()));
                }
              });
            }),
            _barAction(Icons.copy_rounded, 'Copy', CyberColors.cyan, () {
              setState(() {
                _clipPaths = sel;
                _clipMove = false;
                pane.selected.clear();
              });
              _snack('Copied ${sel.length} item(s).');
            }),
            _barAction(Icons.drive_file_move_rounded, 'Move', CyberColors.amber, () {
              setState(() {
                _clipPaths = sel;
                _clipMove = true;
                pane.selected.clear();
              });
              _snack('Cut ${sel.length} item(s).');
            }),
            _barAction(Icons.folder_zip_rounded, 'Zip', CyberColors.emerald, () {
              setState(() => pane.selected.clear());
              _compressSelection(sel, pane.path);
            }),
            _barAction(Icons.delete_outline_rounded, 'Delete', CyberColors.crimson, () {
              setState(() => pane.selected.clear());
              _confirmDelete(sel);
            }),
          ],
        ),
      ),
    );
  }

  Widget _barAction(IconData icon, String label, Color color, VoidCallback onTap) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(10),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, color: color, size: 20),
            const SizedBox(height: 2),
            Text(label, style: TextStyle(color: color, fontSize: 10.5, fontWeight: FontWeight.w800)),
          ],
        ),
      ),
    );
  }

  Widget _buildPaneBody(_PaneState pane) {
    final sRoot = _overview['storageRoot']?.toString() ?? '/data/media/0';
    final dlPath = _overview['downloadPath']?.toString() ?? '$sRoot/Download';
    final adPath = _overview['androidDataPath']?.toString() ?? '$sRoot/Android/data';
    final mPath = _overview['masterPath']?.toString() ?? '';

    return Column(
      children: [
        // Quick bookmarks + editable path bar
        Container(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 8),
          color: CyberColors.surface.withValues(alpha: 0.7),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              InkWell(
                onTap: () => _promptJumpPath(pane),
                borderRadius: BorderRadius.circular(8),
                child: Container(
                  width: double.infinity,
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                  decoration: BoxDecoration(
                    color: CyberColors.bg,
                    borderRadius: BorderRadius.circular(8),
                    border: Border.all(color: CyberColors.border),
                  ),
                  child: Row(
                    children: [
                      const Icon(Icons.terminal_rounded, color: CyberColors.cyan, size: 14),
                      const SizedBox(width: 6),
                      Expanded(
                        child: Text(
                          pane.searchQuery != null ? 'Search "${pane.searchQuery}" in ${pane.path}' : pane.path,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(color: CyberColors.textPrimary, fontSize: 11.5, fontFamily: 'monospace'),
                        ),
                      ),
                      const Icon(Icons.edit_rounded, color: CyberColors.textMuted, size: 13),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 7),
              SingleChildScrollView(
                scrollDirection: Axis.horizontal,
                child: Row(
                  children: [
                    _bmChip('Internal', sRoot, CyberColors.cyan, pane),
                    _bmChip('Download', dlPath, CyberColors.emerald, pane),
                    _bmChip('Android/data', adPath, CyberColors.violet, pane),
                    _bmChip('Root /', '/', CyberColors.crimson, pane),
                    if (mPath.isNotEmpty) _bmChip('ReLife Vault', mPath, CyberColors.amber, pane),
                  ],
                ),
              ),
            ],
          ),
        ),
        Expanded(
          child: pane.loading
              ? const Center(child: CircularProgressIndicator(color: CyberColors.cyan))
              : pane.error.isNotEmpty
                  ? Center(child: Padding(padding: const EdgeInsets.all(24), child: Text(pane.error, style: const TextStyle(color: CyberColors.crimson, fontSize: 13))))
                  : pane.entries.isEmpty
                      ? const Center(child: Text('Folder is empty', style: TextStyle(color: CyberColors.textMuted, fontSize: 13)))
                      : ListView.separated(
                          padding: const EdgeInsets.fromLTRB(12, 10, 12, 24),
                          itemCount: pane.entries.length,
                          separatorBuilder: (_, __) => const SizedBox(height: 6),
                          itemBuilder: (_, i) {
                            final e = pane.entries[i];
                            final isDir = e['isDir'] == true;
                            final name = e['name']?.toString() ?? '';
                            final path = e['path']?.toString() ?? '';
                            final size = (e['size'] as num?)?.toInt() ?? 0;
                            final perms = e['perms']?.toString() ?? '';
                            final selected = pane.selected.contains(path);
                            final lower = name.toLowerCase();
                            final isZip = lower.endsWith('.zip') || lower.endsWith('.jar');
                            final isApk = lower.endsWith('.apk');

                            return Material(
                              color: selected
                                  ? CyberColors.cyan.withValues(alpha: 0.16)
                                  : CyberColors.surface.withValues(alpha: 0.92),
                              borderRadius: BorderRadius.circular(12),
                              child: InkWell(
                                borderRadius: BorderRadius.circular(12),
                                onLongPress: () {
                                  setState(() {
                                    if (selected) {
                                      pane.selected.remove(path);
                                    } else {
                                      pane.selected.add(path);
                                    }
                                  });
                                },
                                onTap: () {
                                  if (pane.selected.isNotEmpty) {
                                    setState(() {
                                      if (selected) {
                                        pane.selected.remove(path);
                                      } else {
                                        pane.selected.add(path);
                                      }
                                    });
                                    return;
                                  }
                                  if (isDir) {
                                    _openInPane(pane, path);
                                  } else if (isApk || isZip) {
                                    _openArchiveSheet(e, pane, isApk: isApk);
                                  } else {
                                    _openCodeEditor(path, displayName: name);
                                  }
                                },
                                child: Container(
                                  padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 9),
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(12),
                                    border: Border.all(color: selected ? CyberColors.cyan : CyberColors.border),
                                  ),
                                  child: Row(
                                    children: [
                                      Icon(
                                        selected
                                            ? Icons.check_circle_rounded
                                            : (isDir
                                                ? Icons.folder_rounded
                                                : (isApk
                                                    ? Icons.android_rounded
                                                    : (isZip
                                                        ? Icons.folder_zip_rounded
                                                        : (lower.endsWith('.lua') ? Icons.code_rounded : Icons.description_rounded)))),
                                        color: selected
                                            ? CyberColors.cyan
                                            : (isDir
                                                ? CyberColors.cyan
                                                : (isApk
                                                    ? CyberColors.emerald
                                                    : (isZip || name == 'license' ? CyberColors.amber : CyberColors.textSecondary))),
                                        size: 22,
                                      ),
                                      const SizedBox(width: 10),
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
                                              '${isDir ? "Folder" : _formatSize(size)}${perms.isNotEmpty ? " • $perms" : ""}',
                                              style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5, fontFamily: 'monospace'),
                                            ),
                                          ],
                                        ),
                                      ),
                                      IconButton(
                                        onPressed: () => _showItemMenu(e, pane),
                                        icon: const Icon(Icons.more_vert_rounded, color: CyberColors.textSecondary, size: 19),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            );
                          },
                        ),
        ),
      ],
    );
  }

  Widget _bmChip(String label, String path, Color color, _PaneState pane) {
    final active = pane.path == path;
    return Padding(
      padding: const EdgeInsets.only(right: 6),
      child: InkWell(
        onTap: () => _openInPane(pane, path),
        borderRadius: BorderRadius.circular(8),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 5),
          decoration: BoxDecoration(
            color: active ? color.withValues(alpha: 0.22) : CyberColors.bg,
            borderRadius: BorderRadius.circular(8),
            border: Border.all(color: active ? color : CyberColors.border),
          ),
          child: Text(label, style: TextStyle(color: active ? color : CyberColors.textSecondary, fontSize: 11, fontWeight: FontWeight.w800)),
        ),
      ),
    );
  }

  Widget _buildHomeBody() {
    if (_loadingOverview) {
      return const Center(child: CircularProgressIndicator(color: CyberColors.cyan));
    }
    final rootOk = _overview['rootAvailable'] == true;
    final sRoot = _overview['storageRoot']?.toString() ?? '/data/media/0';
    final dlPath = _overview['downloadPath']?.toString() ?? '$sRoot/Download';
    final adPath = _overview['androidDataPath']?.toString() ?? '$sRoot/Android/data';
    final freeMb = (_overview['storageFreeMb'] as num?)?.toInt() ?? 0;
    final totalMb = (_overview['storageTotalMb'] as num?)?.toInt() ?? 0;

    final hasOrig = _overview['hasOriginalSharedDelta'] == true;
    final origPath = _overview['originalSharedPath']?.toString() ?? '';
    final origAuto = _overview['originalSharedAutoPath']?.toString() ?? '';
    final origWs = _overview['originalSharedWorkspacePath']?.toString() ?? '';
    final origWsCount = (_overview['originalSharedWorkspaceCount'] as num?)?.toInt() ?? 0;
    final origLic = _overview['originalSharedLicensePath']?.toString() ?? '';
    final origHasLic = _overview['originalSharedHasLicense'] == true;

    final masterPath = _overview['masterPath']?.toString() ?? '';
    final masterAuto = _overview['masterAutoPath']?.toString() ?? '';
    final masterWs = _overview['masterWorkspacePath']?.toString() ?? '';
    final masterWsCount = (_overview['masterWorkspaceCount'] as num?)?.toInt() ?? 0;
    final masterLic = _overview['masterLicensePath']?.toString() ?? '';
    final masterHasLic = _overview['masterHasLicense'] == true;
    final masterScripts = (_overview['masterScripts'] as List<dynamic>?)?.map((e) => e.toString()).toList() ?? const [];

    final clones = ((_overview['clones'] as List<dynamic>?) ?? const [])
        .whereType<Map>()
        .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
        .toList();

    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 14, 16, 36),
      children: [
        // Storage & Quick Places Grid (MT Manager / ZArchiver style)
        _sectionHeader('STORAGE & ROOT PLACES', CyberColors.cyan),
        const SizedBox(height: 8),
        GridView.count(
          crossAxisCount: 2,
          shrinkWrap: true,
          physics: const NeverScrollableScrollPhysics(),
          mainAxisSpacing: 9,
          crossAxisSpacing: 9,
          childAspectRatio: 2.15,
          children: [
            _placeCard(
              Icons.sd_storage_rounded,
              'Internal Storage',
              totalMb > 0 ? '${(freeMb / 1024).toStringAsFixed(1)}GB free / ${(totalMb / 1024).toStringAsFixed(1)}GB' : sRoot,
              CyberColors.cyan,
              () => _openInPane(_paneA, sRoot, switchToTab: 1),
            ),
            _placeCard(
              Icons.download_rounded,
              'Downloads',
              'APKs, ZIPs & files',
              CyberColors.emerald,
              () => _openInPane(_paneA, dlPath, switchToTab: 1),
            ),
            _placeCard(
              Icons.android_rounded,
              'Android/data',
              'Full root bypass',
              CyberColors.violet,
              () => _openInPane(_paneB, adPath, switchToTab: 2),
            ),
            _placeCard(
              Icons.admin_panel_settings_rounded,
              'Root  /',
              rootOk ? 'Full system access' : 'Needs Root (su)',
              CyberColors.crimson,
              () => _openInPane(_paneB, '/', switchToTab: 2),
            ),
          ],
        ),

        const SizedBox(height: 16),

        // Delta Shared Master + Sync CTA
        _sectionHeader('DELTA STORAGE & SYNC', CyberColors.emerald),
        const SizedBox(height: 8),
        Container(
          padding: const EdgeInsets.all(14),
          decoration: BoxDecoration(
            color: CyberColors.surface.withValues(alpha: 0.94),
            borderRadius: BorderRadius.circular(15),
            border: Border.all(color: CyberColors.emerald.withValues(alpha: 0.45)),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  const Icon(Icons.folder_special_rounded, color: CyberColors.emerald, size: 21),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Text(
                      hasOrig ? 'Original Shared Delta + ReLife Vault' : 'ReLife Shared Delta Master',
                      style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 13),
                    ),
                  ),
                  CyberTag(text: masterHasLic ? 'KEY OK' : 'NO KEY', color: masterHasLic ? CyberColors.emerald : CyberColors.amber),
                ],
              ),
              const SizedBox(height: 10),
              Wrap(
                spacing: 7,
                runSpacing: 7,
                children: [
                  _quickChip(Icons.vpn_key_rounded, 'Master License', CyberColors.amber, () => _openCodeEditor(masterLic, displayName: 'Master Delta License')),
                  _quickChip(Icons.code_rounded, 'Master Scripts (${masterScripts.length})', CyberColors.cyan, () => _openInPane(_paneA, masterAuto, switchToTab: 1)),
                  if (masterWs.isNotEmpty)
                    _quickChip(Icons.workspaces_rounded, 'Master Workspace ($masterWsCount)', CyberColors.violet, () => _openInPane(_paneA, masterWs, switchToTab: 1)),
                  if (masterPath.isNotEmpty)
                    _quickChip(Icons.note_add_rounded, 'New .lua', CyberColors.emerald, () => _promptNewItem(isDir: false, targetDir: masterAuto)),
                  if (hasOrig) ...[
                    _quickChip(Icons.folder_open_rounded, '/sdcard/Delta', CyberColors.violet, () => _openInPane(_paneA, origPath, switchToTab: 1)),
                    if (origAuto.isNotEmpty) _quickChip(Icons.code_rounded, 'Shared Auto', CyberColors.emerald, () => _openInPane(_paneA, origAuto, switchToTab: 1)),
                    if (origWs.isNotEmpty) _quickChip(Icons.workspaces_rounded, 'Shared Workspace ($origWsCount)', CyberColors.violet, () => _openInPane(_paneA, origWs, switchToTab: 1)),
                    if (origLic.isNotEmpty) _quickChip(Icons.vpn_key_rounded, origHasLic ? 'Shared Key OK' : 'Shared Key', CyberColors.amber, () => _openCodeEditor(origLic, displayName: 'Shared License')),
                  ],
                ],
              ),
              const SizedBox(height: 12),
              SizedBox(
                width: double.infinity,
                child: ElevatedButton.icon(
                  onPressed: (_syncing || !rootOk) ? null : _syncAllNow,
                  style: ElevatedButton.styleFrom(
                    backgroundColor: CyberColors.emerald,
                    foregroundColor: CyberColors.bg,
                    padding: const EdgeInsets.symmetric(vertical: 11),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(11)),
                  ),
                  icon: _syncing
                      ? const SizedBox(width: 15, height: 15, child: CircularProgressIndicator(strokeWidth: 2, color: CyberColors.bg))
                      : const Icon(Icons.sync_rounded, size: 18),
                  label: Text(_syncing ? 'SYNCING CLONES...' : 'SYNC KEY, SCRIPTS & WORKSPACE TO ALL CLONES', style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 11.5)),
                ),
              ),
            ],
          ),
        ),

        const SizedBox(height: 16),
        _sectionHeader('CLONE FOLDERS (${clones.length})', CyberColors.violet),
        const SizedBox(height: 8),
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
            margin: const EdgeInsets.only(bottom: 9),
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: CyberColors.surface.withValues(alpha: 0.92),
              borderRadius: BorderRadius.circular(14),
              border: Border.all(color: spawned ? (hasLic ? CyberColors.emerald.withValues(alpha: 0.4) : CyberColors.amber.withValues(alpha: 0.45)) : CyberColors.border),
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
                          Text(label, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 13)),
                          Text(pkg, style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5, fontFamily: 'monospace')),
                        ],
                      ),
                    ),
                    CyberTag(text: !spawned ? 'NOT PLAYED' : (hasLic ? 'KEY OK' : 'NO KEY'), color: !spawned ? CyberColors.textMuted : (hasLic ? CyberColors.emerald : CyberColors.amber)),
                  ],
                ),
                if (spawned && deltaRoot.isNotEmpty) ...[
                  const SizedBox(height: 9),
                  Wrap(
                    spacing: 7,
                    runSpacing: 7,
                    children: [
                      _quickChip(Icons.folder_open_rounded, 'Files', CyberColors.cyan, () => _openInPane(_paneB, deltaRoot, switchToTab: 2)),
                      if (autoPath.isNotEmpty) _quickChip(Icons.code_rounded, 'Auto ($autoCount)', CyberColors.emerald, () => _openInPane(_paneB, autoPath, switchToTab: 2)),
                      if (licPath.isNotEmpty) _quickChip(Icons.vpn_key_rounded, 'License', CyberColors.amber, () => _openCodeEditor(licPath, displayName: '$label • license')),
                      if (wsPath.isNotEmpty) ...[
                        _quickChip(Icons.workspaces_rounded, 'Workspace', CyberColors.violet, () => _openInPane(_paneB, wsPath, switchToTab: 2)),
                        _quickChip(Icons.cloud_upload_rounded, 'Pull WS → Shared', CyberColors.cyan, () async {
                          if (_busyOp) return;
                          setState(() => _busyOp = true);
                          try {
                            final res = await ClonerBridge.fmPullWorkspaceToMaster(wsPath);
                            if (mounted) _snack(res['message']?.toString() ?? 'Done', error: res['ok'] != true);
                            await _loadOverview();
                          } finally {
                            if (mounted) setState(() => _busyOp = false);
                          }
                        }),
                      ],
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

  Widget _placeCard(IconData icon, String title, String sub, Color color, VoidCallback onTap) {
    return Material(
      color: CyberColors.surface.withValues(alpha: 0.94),
      borderRadius: BorderRadius.circular(14),
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(14),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(14),
            border: Border.all(color: color.withValues(alpha: 0.45)),
          ),
          child: Row(
            children: [
              Container(
                padding: const EdgeInsets.all(8),
                decoration: BoxDecoration(color: color.withValues(alpha: 0.14), borderRadius: BorderRadius.circular(10)),
                child: Icon(icon, color: color, size: 20),
              ),
              const SizedBox(width: 9),
              Expanded(
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(title, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 12.5)),
                    Text(sub, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: CyberColors.textMuted, fontSize: 10.5)),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _sectionHeader(String title, Color color) => Row(
        children: [
          Container(width: 3, height: 14, decoration: BoxDecoration(color: color, borderRadius: BorderRadius.circular(2))),
          const SizedBox(width: 8),
          Text(title, style: TextStyle(color: color, fontWeight: FontWeight.w900, fontSize: 11.5, letterSpacing: 0.8)),
        ],
      );

  Widget _quickChip(IconData icon, String label, Color color, VoidCallback onTap) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(9),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 6),
        decoration: BoxDecoration(
          color: color.withValues(alpha: 0.12),
          borderRadius: BorderRadius.circular(9),
          border: Border.all(color: color.withValues(alpha: 0.45)),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, color: color, size: 14),
            const SizedBox(width: 5),
            Text(label, style: TextStyle(color: color, fontSize: 11.5, fontWeight: FontWeight.w800)),
          ],
        ),
      ),
    );
  }
}
