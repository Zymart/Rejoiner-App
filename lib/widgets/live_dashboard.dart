import 'package:flutter/gestures.dart' show PointerEvent;
import 'package:flutter/material.dart';
import 'package:flutter/services.dart'
    show Clipboard, DeviceOrientation, MethodChannel, SmartDashesType, SmartQuotesType, SystemChrome;

import '../models/clone_models.dart';
import '../models/live_state.dart';
import '../theme/cyber_theme.dart';
import 'live_auto_click.dart';

typedef LiveTouch = void Function(String pkg, String action, int pointer, double x, double y);
typedef LiveAutoTap = void Function(String pkg, LiveFeed feed, Offset point, bool expanded);
typedef LiveResize = void Function(String pkg, int width, int height, int dpi);
typedef LiveSendText = Future<String> Function(String pkg, String text, {bool enter});
typedef LiveSendKey = void Function(String pkg, int keyCode);
typedef LiveMute = void Function(String pkg, bool muted);
typedef LiveMuteAll = void Function(List<String> packages, bool muted);

enum _LiveQuality {
  lite('LITE', 768, 432, 144, CyberColors.amber),
  fast('FAST', 896, 504, 160, CyberColors.magenta),
  sd('SD', 960, 540, 180, CyberColors.emerald),
  hd('HD', 1280, 720, 220, CyberColors.cyan);

  const _LiveQuality(this.label, this.width, this.height, this.dpi, this.color);

  final String label;
  final int width;
  final int height;
  final int dpi;
  final Color color;

  static _LiveQuality fromWidth(int width) {
    if (width >= 1100) return hd;
    if (width >= 920) return sd;
    if (width >= 820) return fast;
    return lite;
  }

  _LiveQuality get next => values[(index + 1) % values.length];
}

class DashboardModeControl extends StatelessWidget {
  const DashboardModeControl({
    super.key,
    required this.isOwner,
    required this.mode,
    this.clones = const [],
    this.onChanged,
    this.onUpgrade,
    this.onRestart,
    this.onStop,
    this.onRestartAll,
    this.onStopAll,
    this.onMute,
    this.onMuteAll,
    this.onToggleEco,
    this.onWebPreview,
  });

  final bool isOwner;
  final LiveState mode;
  final List<RejoinerCloneStatus> clones;
  final ValueChanged<bool>? onChanged;
  final ValueChanged<List<String>>? onUpgrade;
  final ValueChanged<String>? onRestart;
  final ValueChanged<String>? onStop;
  final ValueChanged<List<String>>? onRestartAll;
  final ValueChanged<List<String>>? onStopAll;
  final LiveMute? onMute;
  final LiveMuteAll? onMuteAll;
  final ValueChanged<bool>? onToggleEco;
  final ValueChanged<bool>? onWebPreview;

  Future<void> _confirmUpdate(BuildContext context) async {
    final packages = mode.pendingUpdates;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: const Text('Update old clones?'),
        content: Text(
          'Removes old floating window code from ${packages.length == 1 ? "this clone" : "these ${packages.length} clones"} and switches ${packages.length == 1 ? "it" : "them"} to normal fullscreen mode inside Live Dashboard.\n\n'
          'Your clones stay installed and keep their accounts & data. No new download is needed.\n\n'
          'Without root, confirm one update at a time in Android.',
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, false), child: const Text('Cancel')),
          FilledButton(onPressed: () => Navigator.pop(dialog, true), child: const Text('Update in place')),
        ],
      ),
    );
    if (confirmed == true && context.mounted) onUpgrade?.call(packages);
  }

  Future<void> _choose(BuildContext context) async {
    final selected = await showModalBottomSheet<bool>(
      context: context,
      showDragHandle: true,
      useSafeArea: true,
      builder: (sheet) => SafeArea(
        child: SingleChildScrollView(
          padding: const EdgeInsets.fromLTRB(8, 0, 8, 16),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text('Display mode', style: Theme.of(sheet).textTheme.titleMedium),
              const SizedBox(height: 8),
              for (final live in [false, true])
                ListTile(
                  selected: mode.enabled == live,
                  leading: Icon(live ? Icons.grid_view_rounded : Icons.open_in_new_rounded),
                  title: Text(live ? 'Live Dashboard' : 'Floating windows'),
                  subtitle: Text(live
                      ? 'View games in ReLife. Tap a preview to expand it.'
                      : 'Use the original ReLife layout and open clones in separate windows.'),
                  trailing: mode.enabled == live ? const Icon(Icons.check_rounded) : null,
                  onTap: () => Navigator.pop(sheet, live),
                ),
            ],
          ),
        ),
      ),
    );
    if (context.mounted && selected != null && selected != mode.enabled) {
      onChanged?.call(selected);
    }
  }

  Future<void> _openInstanceSettings(BuildContext context) async {
    final runningPkgs = clones
        .where((c) => mode.feeds[c.pkg]?.restarting != true && (c.isRunning || mode.feeds[c.pkg]?.ready == true))
        .map((c) => c.pkg)
        .toList();
    // Queued restarts have no texture or process yet, but Stop All must
    // still cancel them before the delayed launch callback runs.
    final stoppablePkgs = {
      ...runningPkgs,
      for (final entry in mode.feeds.entries)
        if (entry.value.restarting || entry.value.textureId >= 0) entry.key,
    }.toList();
    final restarting = mode.feeds.values.any((feed) => feed.restarting);
    final allPkgs = clones.map((c) => c.pkg).toList();
    await showModalBottomSheet<void>(
      context: context,
      showDragHandle: true,
      useSafeArea: true,
      isScrollControlled: true,
      backgroundColor: CyberColors.surface,
      builder: (sheet) => SafeArea(
        child: ConstrainedBox(
          constraints: BoxConstraints(maxHeight: MediaQuery.of(sheet).size.height * 0.78),
          child: SingleChildScrollView(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 20),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                const Text(
                  'Live Instance Controls',
                  style: TextStyle(color: CyberColors.textPrimary, fontSize: 16, fontWeight: FontWeight.w900),
                ),
                const SizedBox(height: 4),
                Text(
                  'Restart or stop a specific Roblox instance or all ${allPkgs.length} live instance(s).',
                  style: const TextStyle(color: CyberColors.textSecondary, fontSize: 12),
                ),
                const SizedBox(height: 14),
                if (allPkgs.isEmpty)
                  const Padding(
                    padding: EdgeInsets.symmetric(vertical: 16),
                    child: Text(
                      'No hidden Live instances installed yet.',
                      textAlign: TextAlign.center,
                      style: TextStyle(color: CyberColors.textMuted, fontSize: 12.5),
                    ),
                  )
                else ...[
                  Row(
                    children: [
                      Expanded(
                        child: ElevatedButton.icon(
                          onPressed: onRestartAll == null || restarting
                              ? null
                              : () {
                                  Navigator.pop(sheet);
                                  onRestartAll!(allPkgs);
                                },
                          style: ElevatedButton.styleFrom(
                            backgroundColor: CyberColors.emerald,
                            foregroundColor: CyberColors.bg,
                            padding: const EdgeInsets.symmetric(vertical: 12),
                            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                          ),
                          icon: const Icon(Icons.restart_alt_rounded, size: 18),
                          label: const Text('Restart All', style: TextStyle(fontWeight: FontWeight.w900, fontSize: 12.5)),
                        ),
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: onStopAll == null || stoppablePkgs.isEmpty
                              ? null
                              : () {
                                  Navigator.pop(sheet);
                                  onStopAll!(stoppablePkgs);
                                },
                          style: OutlinedButton.styleFrom(
                            side: BorderSide(color: CyberColors.crimson.withValues(alpha: 0.7)),
                            foregroundColor: CyberColors.crimson,
                            padding: const EdgeInsets.symmetric(vertical: 12),
                            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                          ),
                          icon: const Icon(Icons.stop_circle_outlined, size: 18),
                          label: const Text('Stop All', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12.5)),
                        ),
                      ),
                    ],
                  ),
                  if (!restarting && runningPkgs.isNotEmpty && runningPkgs.length < allPkgs.length && onRestartAll != null) ...[
                    const SizedBox(height: 8),
                    OutlinedButton.icon(
                      onPressed: () {
                        Navigator.pop(sheet);
                        onRestartAll!(runningPkgs);
                      },
                      style: OutlinedButton.styleFrom(
                        side: BorderSide(color: CyberColors.amber.withValues(alpha: 0.7)),
                        foregroundColor: CyberColors.amber,
                        padding: const EdgeInsets.symmetric(vertical: 11),
                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                      ),
                      icon: const Icon(Icons.refresh_rounded, size: 17),
                      label: Text(
                        'Restart Running Only (${runningPkgs.length})',
                        style: const TextStyle(fontWeight: FontWeight.w800, fontSize: 12),
                      ),
                    ),
                  ],
                  if (onMuteAll != null) ...[
                    const SizedBox(height: 8),
                    Row(
                      children: [
                        Expanded(
                          child: OutlinedButton.icon(
                            onPressed: () {
                              Navigator.pop(sheet);
                              onMuteAll!(allPkgs, true);
                            },
                            style: OutlinedButton.styleFrom(
                              side: BorderSide(color: CyberColors.cyan.withValues(alpha: 0.6)),
                              foregroundColor: CyberColors.cyan,
                              padding: const EdgeInsets.symmetric(vertical: 11),
                              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                            ),
                            icon: const Icon(Icons.volume_off_rounded, size: 17),
                            label: const Text('Mute All', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12)),
                          ),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: OutlinedButton.icon(
                            onPressed: () {
                              Navigator.pop(sheet);
                              onMuteAll!(allPkgs, false);
                            },
                            style: OutlinedButton.styleFrom(
                              side: const BorderSide(color: CyberColors.border),
                              foregroundColor: CyberColors.textPrimary,
                              padding: const EdgeInsets.symmetric(vertical: 11),
                              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                            ),
                            icon: const Icon(Icons.volume_up_rounded, size: 17),
                            label: const Text('Unmute All', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12)),
                          ),
                        ),
                      ],
                    ),
                  ],
                  const SizedBox(height: 14),
                  const Text(
                    'INDIVIDUAL INSTANCES',
                    style: TextStyle(
                      color: CyberColors.textSecondary,
                      fontSize: 11,
                      fontWeight: FontWeight.w800,
                      letterSpacing: 1.0,
                    ),
                  ),
                  const SizedBox(height: 6),
                  for (final c in clones)
                    Container(
                      margin: const EdgeInsets.only(bottom: 6),
                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                      decoration: BoxDecoration(
                        color: CyberColors.surfaceElevated,
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(color: CyberColors.border),
                      ),
                      child: Row(
                        children: [
                          Text(
                            '#${c.slotNumber}',
                            style: TextStyle(
                              color: (c.isRunning || mode.feeds[c.pkg]?.ready == true)
                                  ? CyberColors.emerald
                                  : CyberColors.textMuted,
                              fontWeight: FontWeight.w900,
                              fontSize: 12,
                            ),
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  _name(c),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(
                                    color: CyberColors.textPrimary,
                                    fontWeight: FontWeight.w700,
                                    fontSize: 12.5,
                                  ),
                                ),
                                Text(
                                  c.pkg,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(
                                    color: CyberColors.textMuted,
                                    fontSize: 10.5,
                                    fontFamily: 'monospace',
                                  ),
                                ),
                              ],
                            ),
                          ),
                          if (onMute != null)
                            IconButton(
                              tooltip: mode.muted.contains(c.pkg) ? 'Unmute ${_name(c)}' : 'Mute ${_name(c)}',
                              visualDensity: VisualDensity.compact,
                              onPressed: () {
                                Navigator.pop(sheet);
                                onMute!(c.pkg, !mode.muted.contains(c.pkg));
                              },
                              icon: Icon(
                                mode.muted.contains(c.pkg) ? Icons.volume_off_rounded : Icons.volume_up_rounded,
                                color: mode.muted.contains(c.pkg) ? CyberColors.amber : CyberColors.textSecondary,
                                size: 19,
                              ),
                            ),
                          if (onRestart != null && mode.feeds[c.pkg]?.restarting != true)
                            IconButton(
                              tooltip: 'Restart ${_name(c)}',
                              visualDensity: VisualDensity.compact,
                              onPressed: () {
                                Navigator.pop(sheet);
                                onRestart!(c.pkg);
                              },
                              icon: const Icon(Icons.restart_alt_rounded, color: CyberColors.emerald, size: 20),
                            ),
                          if (onStop != null)
                            IconButton(
                              tooltip: 'Stop ${_name(c)}',
                              visualDensity: VisualDensity.compact,
                              onPressed: () {
                                Navigator.pop(sheet);
                                onStop!(c.pkg);
                              },
                              icon: const Icon(Icons.stop_circle_outlined, color: CyberColors.crimson, size: 19),
                            ),
                        ],
                      ),
                    ),
                ],
              ],
            ),
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final active = mode.enabled;
    final eco = mode.ecoMode;
    return AnimatedContainer(
      duration: const Duration(milliseconds: 280),
      curve: Curves.easeOutCubic,
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: eco
              ? [const Color(0xFF0E1B1A), const Color(0xFF0A0F18)]
              : [const Color(0xFF141729), const Color(0xFF0B0E17)],
        ),
        borderRadius: BorderRadius.circular(18),
        border: Border.all(
          color: eco
              ? CyberColors.emerald.withValues(alpha: 0.55)
              : active
                  ? CyberColors.violet.withValues(alpha: 0.45)
                  : CyberColors.border,
          width: 1.2,
        ),
        boxShadow: [
          BoxShadow(
            color: (eco ? CyberColors.emerald : CyberColors.violet).withValues(alpha: 0.14),
            blurRadius: 22,
            offset: const Offset(0, 8),
          ),
        ],
      ),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Container(
                  width: 34,
                  height: 34,
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      colors: eco
                          ? [CyberColors.emerald, CyberColors.cyan]
                          : [CyberColors.violet, CyberColors.cyan],
                    ),
                    borderRadius: BorderRadius.circular(10),
                  ),
                  child: Icon(
                    eco ? Icons.eco_rounded : Icons.grid_view_rounded,
                    size: 18,
                    color: CyberColors.bg,
                  ),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const Text('Live Dashboard', style: TextStyle(fontSize: 13.5, fontWeight: FontWeight.w800, letterSpacing: 0.2)),
                      Text(
                        eco ? 'ECO Ultra-AFK • 320×180 idle' : 'Full Live • Up to 9 instances',
                        style: TextStyle(
                          fontSize: 10.8,
                          fontWeight: FontWeight.w600,
                          color: eco ? CyberColors.emerald : CyberColors.cyan,
                        ),
                      ),
                    ],
                  ),
                ),
                if (onToggleEco != null)
                  GestureDetector(
                    onTap: () => onToggleEco!(!eco),
                    child: AnimatedContainer(
                      duration: const Duration(milliseconds: 220),
                      curve: Curves.easeOutCubic,
                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                      decoration: BoxDecoration(
                        color: eco
                            ? CyberColors.emerald.withValues(alpha: 0.2)
                            : Colors.white.withValues(alpha: 0.06),
                        borderRadius: BorderRadius.circular(999),
                        border: Border.all(
                          color: eco ? CyberColors.emerald : Colors.white.withValues(alpha: 0.14),
                        ),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Icon(
                            Icons.eco_rounded,
                            size: 13,
                            color: eco ? CyberColors.emerald : CyberColors.textSecondary,
                          ),
                          const SizedBox(width: 4),
                          Text(
                            eco ? 'ECO ON' : 'ECO',
                            style: TextStyle(
                              fontSize: 10.5,
                              fontWeight: FontWeight.w900,
                              letterSpacing: 0.6,
                              color: eco ? CyberColors.emerald : CyberColors.textSecondary,
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                if (active && (onRestartAll != null || onStopAll != null || onRestart != null || onStop != null)) ...[
                  const SizedBox(width: 4),
                  IconButton(
                    tooltip: 'Live instance controls',
                    visualDensity: VisualDensity.compact,
                    onPressed: () => _openInstanceSettings(context),
                    icon: const Icon(Icons.tune_rounded, size: 19, color: CyberColors.cyan),
                  ),
                ],
              ],
            ),
            if (active && onWebPreview != null)
              SwitchListTile.adaptive(
                contentPadding: EdgeInsets.zero,
                dense: true,
                title: const Text('Web preview', style: TextStyle(fontSize: 13, fontWeight: FontWeight.w700)),
                subtitle: Text(
                  mode.webPreview
                      ? 'Sharing active clones with your linked account'
                      : 'Allow your linked account to view active clones',
                  style: TextStyle(fontSize: 11, color: mode.webPreview ? CyberColors.emerald : CyberColors.textSecondary),
                ),
                value: mode.webPreview,
                onChanged: onWebPreview,
              ),
            if (active && (mode.scanning || mode.updating))
              const Padding(
                padding: EdgeInsets.only(top: 10, bottom: 2),
                child: ClipRRect(
                  borderRadius: BorderRadius.all(Radius.circular(6)),
                  child: LinearProgressIndicator(minHeight: 3),
                ),
              )
            else if (active && mode.pendingUpdates.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 10),
                child: SizedBox(
                  width: double.infinity,
                  child: FilledButton.icon(
                    onPressed: onUpgrade == null ? null : () => _confirmUpdate(context),
                    icon: const Icon(Icons.system_update_alt_rounded, size: 17),
                    label: Text(mode.pendingUpdates.length == 1
                        ? 'Update 1 old clone (remove floating)'
                        : 'Update ${mode.pendingUpdates.length} old clones (remove floating)'),
                  ),
                ),
              ),
            if (mode.message.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(mode.message, style: const TextStyle(fontSize: 11.5, color: CyberColors.textSecondary)),
              ),
          ],
        ),
      ),
    );
  }
}

bool _hasFrame(LiveFeed? feed) =>
    feed != null && feed.ready && feed.textureId >= 0 && feed.width > 0 && feed.height > 0;

Widget _uprightTexture(LiveFeed feed, FilterQuality quality) {
  final texture = Texture(textureId: feed.textureId, filterQuality: quality);
  // Android already measures touch in the upright display's coordinate space.
  // Only the video buffer needs correcting, inside the aspect ratio and listener.
  if (feed.textureTurns == 0) return texture;
  return RotatedBox(quarterTurns: feed.textureTurns, child: texture);
}

String _name(RejoinerCloneStatus clone) => clone.username.isEmpty ? clone.label : '@${clone.username}';

/// Display ownership stays on Android. Expanding only changes where Flutter paints
/// the same texture, so Back requires neither a relaunch nor a native stop call.
class LiveDashboard extends StatefulWidget {
  const LiveDashboard({
    super.key,
    required this.clones,
    required this.feeds,
    this.muted = const {},
    this.ecoMode = false,
    this.onLaunch,
    this.onTouch,
    this.autoClick,
    this.onAutoTap,
    this.onRestart,
    this.onStop,
    this.onMute,
    this.onResize,
    this.onSendText,
    this.onSendKey,
    this.onFocusChanged,
  });

  final List<RejoinerCloneStatus> clones;
  final Map<String, LiveFeed> feeds;
  final Set<String> muted;
  final bool ecoMode;
  final ValueChanged<String>? onLaunch;
  final LiveTouch? onTouch;
  final LiveAutoClickController? autoClick;
  final LiveAutoTap? onAutoTap;
  final ValueChanged<String>? onRestart;
  final ValueChanged<String>? onStop;
  final LiveMute? onMute;
  final LiveResize? onResize;
  final LiveSendText? onSendText;
  final LiveSendKey? onSendKey;
  final ValueChanged<String?>? onFocusChanged;

  @override
  State<LiveDashboard> createState() => _LiveDashboardState();
}

class _LiveDashboardState extends State<LiveDashboard> with AutomaticKeepAliveClientMixin {
  static const _liveChannel = MethodChannel('com.roblox.cloner/live');
  final _portal = OverlayPortalController();
  final _kbFocus = FocusNode();
  final _kbCtrl = TextEditingController();
  String? _expanded;
  bool _rotated = false;
  bool _kbOpen = false;
  bool _sending = false;
  String? _sendError;
  int _inputSession = 0;
  bool? _requestedLandscape;
  bool _topBarCollapsed = false;
  bool _fillScreen = false;

  // The grid is a lazy ListView child. Rotating into a short landscape
  // viewport must not dispose the portal that owns the expanded view.
  @override
  bool get wantKeepAlive => _expanded != null;

  @override
  void initState() {
    super.initState();
    _requestOrientation(false);
  }

  void _requestOrientation(bool landscape) {
    if (_requestedLandscape == landscape) return;
    _requestedLandscape = landscape;
    SystemChrome.setPreferredOrientations(landscape
        ? const [DeviceOrientation.landscapeLeft, DeviceOrientation.landscapeRight]
        : const [DeviceOrientation.portraitUp]);
  }

  void _syncExpandedOrientation() {
    final feed = widget.feeds[_expanded];
    // Placeholder sizes and Eco thumbnails are temporary while the display wakes.
    if (feed == null || !_hasFrame(feed) || feed.isEco) return;
    _requestOrientation(feed.width > feed.height);
  }

  @override
  void didUpdateWidget(covariant LiveDashboard oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (_expanded != null) {
      final previous = oldWidget.feeds[_expanded];
      final current = widget.feeds[_expanded];
      // A manual preview rotation belongs to the old screen. Clear it when
      // Roblox rotates, even when the same surface stays attached.
      if (previous == null || current == null ||
          previous.textureId != current.textureId ||
          previous.textureTurns != current.textureTurns ||
          (previous.width > previous.height) != (current.width > current.height)) {
        _rotated = false;
      }
      if (previous?.textureId != current?.textureId || current?.ready != true) {
        _resetInput();
      }
      if (current == null || !widget.clones.any((clone) => clone.pkg == _expanded)) {
        final lost = _expanded;
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted && _expanded == lost &&
              (widget.feeds[lost] == null || !widget.clones.any((c) => c.pkg == lost))) {
            _collapse();
          }
        });
      } else {
        _syncExpandedOrientation();
      }
    }
  }

  @override
  void dispose() {
    _resetInput();
    if (_expanded != null) {
      _requestOrientation(false);
      widget.onFocusChanged?.call(null);
    }
    _kbFocus.dispose();
    _kbCtrl.dispose();
    super.dispose();
  }

  void _setTypingBarOpen(bool open) {
    _liveChannel.invokeMethod<void>('typing', {'open': open}).catchError((_) {});
  }

  void _resetInput() {
    _inputSession++;
    _kbFocus.unfocus();
    if (_kbOpen) _setTypingBarOpen(false);
    _kbOpen = false;
    _sending = false;
    _sendError = null;
    _kbCtrl.clear();
  }

  void _toggleSystemKeyboard() {
    if (_sending) return;
    if (_kbOpen) {
      _kbFocus.unfocus();
      _setTypingBarOpen(false);
      setState(() => _kbOpen = false);
    } else {
      _setTypingBarOpen(true);
      setState(() => _kbOpen = true);
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted && _kbOpen) _kbFocus.requestFocus();
      });
    }
  }

  Future<void> _sendTypedText(String pkg, {bool enter = false}) async {
    final send = widget.onSendText;
    final text = _kbCtrl.text;
    if (_sending || send == null || (!enter && text.isEmpty)) return;
    final session = _inputSession;
    setState(() {
      _sending = true;
      _sendError = null;
    });
    _kbFocus.unfocus();
    // Finish the host editor's focus change before handing off to the game.
    await WidgetsBinding.instance.endOfFrame;
    if (!mounted || session != _inputSession || _expanded != pkg) return;
    String status;
    try {
      status = await send(pkg, text, enter: enter);
    } catch (_) {
      status = 'unavailable';
    }
    if (!mounted || session != _inputSession || _expanded != pkg) return;
    setState(() {
      _sending = false;
      if (status == 'ok') {
        _kbCtrl.clear();
        _kbOpen = false;
        _setTypingBarOpen(false);
      } else {
        _sendError = switch (status) {
          'unsupported' => 'Some characters aren’t supported by this keyboard.',
          'partial' || 'timeout' => 'Check the game field before resending.',
          _ => 'Tap the game field, then try Send again.',
        };
      }
    });
  }

  Future<void> _pasteToGame(String pkg) async {
    final session = _inputSession;
    final data = await Clipboard.getData('text/plain');
    final clip = data?.text ?? '';
    if (!mounted || !_kbOpen || _sending || session != _inputSession || _expanded != pkg || clip.isEmpty) return;
    _kbCtrl.value = TextEditingValue(text: clip, selection: TextSelection.collapsed(offset: clip.length));
    await _sendTypedText(pkg);
  }

  void _expand(String pkg) {
    setState(() {
      _expanded = pkg;
      _rotated = false;
      _kbOpen = false;
      _topBarCollapsed = false;
      _fillScreen = false;
    });
    widget.onFocusChanged?.call(pkg);
    updateKeepAlive();
    _syncExpandedOrientation();
    _portal.show();
  }

  void _collapse() {
    final previous = _expanded;
    if (previous != null && widget.feeds[previous]?.orientationLocked == true) {
      widget.onResize?.call(previous, 0, 0, 0);
    }
    _resetInput();
    _portal.hide();
    widget.onFocusChanged?.call(null);
    setState(() {
      _expanded = null;
      _kbOpen = false;
      _topBarCollapsed = false;
      _fillScreen = false;
    });
    updateKeepAlive();
    _requestOrientation(false);
  }

  Widget _qualityButton(String pkg, LiveFeed feed) {
    final quality = _LiveQuality.fromWidth(feed.width);
    final next = quality.next;
    return Tooltip(
      message: '${quality.label} ${feed.width}×${feed.height} · Switch to ${next.label} ${next.width}×${next.height}',
      child: TextButton(
        onPressed: () => widget.onResize!(pkg, next.width, next.height, next.dpi),
        style: TextButton.styleFrom(
          foregroundColor: quality.color,
          backgroundColor: quality.color.withValues(alpha: 0.18),
          side: BorderSide(color: quality.color.withValues(alpha: 0.9)),
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(6)),
          minimumSize: const Size(44, 32),
          padding: const EdgeInsets.symmetric(horizontal: 6),
          tapTargetSize: MaterialTapTargetSize.shrinkWrap,
        ),
        child: Text(quality.label, style: const TextStyle(fontSize: 10, fontWeight: FontWeight.w900)),
      ),
    );
  }

  Widget _fullView(BuildContext context) {
    final pkg = _expanded;
    final clone = widget.clones.where((item) => item.pkg == pkg).firstOrNull;
    final feed = widget.feeds[pkg];
    final safe = MediaQuery.paddingOf(context);
    final safeTop = safe.top;
    final kbBottom = MediaQuery.viewInsetsOf(context).bottom;

    return Positioned.fill(
      child: Material(
        color: Colors.black,
        child: Padding(
          padding: EdgeInsets.fromLTRB(safe.left, safeTop, safe.right, kbBottom + safe.bottom),
          // Lay out controls beside the game, never on top of its hit area.
          child: Column(
            children: [
              if (_topBarCollapsed)
                SizedBox(
                  height: 24,
                  width: double.infinity,
                  child: IconButton(
                    tooltip: 'Show controls',
                    padding: EdgeInsets.zero,
                    onPressed: () => setState(() => _topBarCollapsed = false),
                    icon: const Icon(Icons.keyboard_arrow_down_rounded, size: 20, color: CyberColors.emerald),
                  ),
                )
              else
                SizedBox(
                  height: 40,
                  child: LayoutBuilder(builder: (_, bounds) {
                    return SingleChildScrollView(
                      scrollDirection: Axis.horizontal,
                      child: SizedBox(
                        width: bounds.maxWidth < 380 ? 380 : bounds.maxWidth,
                        child: Row(
                          children: [
                            IconButton(
                              tooltip: 'Back to dashboard',
                              constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
                              padding: EdgeInsets.zero,
                              onPressed: _collapse,
                              icon: const Icon(Icons.arrow_back_rounded, size: 19, color: Colors.white),
                            ),
                            Expanded(
                              child: Text(
                                clone == null ? 'Session unavailable' : _name(clone),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(fontWeight: FontWeight.w800, fontSize: 12.5, color: Colors.white),
                              ),
                            ),
                            if (clone != null && widget.onSendText != null)
                              IconButton(
                                tooltip: _kbOpen ? 'Hide keyboard' : 'Show keyboard',
                                constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
                                padding: EdgeInsets.zero,
                                onPressed: _toggleSystemKeyboard,
                                icon: Icon(
                                  _kbOpen ? Icons.keyboard_hide_rounded : Icons.keyboard_rounded,
                                  size: 18,
                                  color: _kbOpen ? CyberColors.emerald : Colors.white,
                                ),
                              ),
                            if (clone != null && widget.onMute != null)
                              IconButton(
                                tooltip: widget.muted.contains(clone.pkg) ? 'Unmute audio' : 'Mute audio',
                                constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
                                padding: EdgeInsets.zero,
                                onPressed: () => widget.onMute!(clone.pkg, !widget.muted.contains(clone.pkg)),
                                icon: Icon(
                                  widget.muted.contains(clone.pkg) ? Icons.volume_off_rounded : Icons.volume_up_rounded,
                                  size: 18,
                                  color: widget.muted.contains(clone.pkg) ? CyberColors.amber : Colors.white,
                                ),
                              ),
                            if (clone != null && widget.onRestart != null && feed?.restarting != true)
                              IconButton(
                                tooltip: 'Restart instance',
                                constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
                                padding: EdgeInsets.zero,
                                onPressed: () => widget.onRestart!(clone.pkg),
                                icon: const Icon(Icons.restart_alt_rounded, size: 18, color: Colors.white),
                              ),
                            if (clone != null && feed != null && widget.onResize != null)
                              IconButton(
                                tooltip: feed.orientationLocked
                                    ? 'Follow Roblox orientation'
                                    : feed.width > feed.height
                                        ? 'Switch display to Portrait'
                                        : 'Switch display to Landscape',
                                constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
                                padding: EdgeInsets.zero,
                                onPressed: () {
                                  if (feed.orientationLocked) {
                                    widget.onResize!(clone.pkg, 0, 0, 0);
                                    return;
                                  }
                                  final toPortrait = feed.width > feed.height;
                                  widget.onResize!(
                                    clone.pkg,
                                    toPortrait ? 1080 : 960,
                                    toPortrait ? 1920 : 540,
                                    toPortrait ? 320 : 180,
                                  );
                                },
                                icon: Icon(
                                  feed.orientationLocked
                                      ? Icons.screen_lock_rotation_rounded
                                      : feed.width > feed.height
                                          ? Icons.stay_current_portrait_rounded
                                          : Icons.stay_current_landscape_rounded,
                                  size: 18,
                                  color: Colors.white,
                                ),
                              ),
                            if (clone != null && feed != null && feed.ready && !feed.isEco &&
                                widget.onResize != null && feed.width > feed.height)
                              _qualityButton(clone.pkg, feed),
                            IconButton(
                              tooltip: _fillScreen ? 'Fit aspect ratio' : 'Fill screen',
                              constraints: const BoxConstraints(minWidth: 32, minHeight: 34),
                              padding: EdgeInsets.zero,
                              onPressed: () => setState(() => _fillScreen = !_fillScreen),
                              icon: Icon(
                                _fillScreen ? Icons.fullscreen_exit_rounded : Icons.fit_screen_rounded,
                                size: 18,
                                color: _fillScreen ? CyberColors.emerald : Colors.white,
                              ),
                            ),
                            IconButton(
                              tooltip: _rotated ? 'Reset view' : 'Rotate view',
                              constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
                              padding: EdgeInsets.zero,
                              onPressed: () => setState(() => _rotated = !_rotated),
                              icon: const Icon(Icons.screen_rotation_rounded, size: 18, color: Colors.white),
                            ),
                            if (clone != null)
                              Padding(
                                padding: const EdgeInsets.only(left: 2, right: 4),
                                child: Text(
                                  '#${clone.slotNumber}',
                                  style: const TextStyle(color: CyberColors.emerald, fontWeight: FontWeight.w900, fontSize: 12),
                                ),
                              ),
                            IconButton(
                              tooltip: 'Hide top bar',
                              constraints: const BoxConstraints(minWidth: 30, minHeight: 34),
                              padding: EdgeInsets.zero,
                              onPressed: () => setState(() => _topBarCollapsed = true),
                              icon: const Icon(Icons.keyboard_arrow_up_rounded, size: 18, color: Colors.white70),
                            ),
                          ],
                        ),
                      ),
                    );
                  }),
                ),
              Expanded(
                child: Center(
                  child: clone != null && feed != null && _hasFrame(feed)
                      ? RepaintBoundary(
                          child: RotatedBox(
                            quarterTurns: _rotated ? 1 : 0,
                            child: _InteractiveFeed(
                              key: ValueKey('$_rotated:$_fillScreen'),
                              pkg: clone.pkg,
                              feed: feed,
                              fill: _fillScreen,
                              onTouch: widget.onTouch,
                              autoClick: clone.isNormalClone ? widget.autoClick : null,
                              onAutoTap: _kbOpen || _sending || feed.isEco ? null : widget.onAutoTap,
                            ),
                          ),
                        )
                      : Padding(
                          padding: const EdgeInsets.all(16),
                          child: Text(
                            feed != null && feed.message.isNotEmpty ? feed.message : 'Live view unavailable',
                            textAlign: TextAlign.center,
                          ),
                        ),
                ),
              ),
              if (clone != null && widget.onSendText != null && _kbOpen)
                Container(
                  padding: const EdgeInsets.fromLTRB(8, 5, 8, 5),
                  color: const Color(0xFF0E121E),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      if (_sendError != null)
                        Text(_sendError!, style: const TextStyle(color: CyberColors.amber, fontSize: 12)),
                      Row(
                        children: [
                          Expanded(
                            child: TextField(
                              focusNode: _kbFocus,
                              controller: _kbCtrl,
                              readOnly: _sending,
                              autocorrect: false,
                              smartQuotesType: SmartQuotesType.disabled,
                              smartDashesType: SmartDashesType.disabled,
                              enableSuggestions: false,
                              style: const TextStyle(color: Colors.white, fontSize: 13.5),
                              decoration: InputDecoration(
                                hintText: 'Type or paste code / text…',
                                hintStyle: TextStyle(color: Colors.white.withValues(alpha: 0.45), fontSize: 12.5),
                                isDense: true,
                                contentPadding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                                filled: true,
                                fillColor: const Color(0xFF171D2E),
                                border: OutlineInputBorder(
                                  borderRadius: BorderRadius.circular(10),
                                  borderSide: BorderSide.none,
                                ),
                              ),
                              onSubmitted: (_) => _sendTypedText(clone.pkg, enter: true),
                            ),
                          ),
                          const SizedBox(width: 4),
                          IconButton(
                            tooltip: 'Paste clipboard directly',
                            constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
                            padding: EdgeInsets.zero,
                            onPressed: _sending ? null : () => _pasteToGame(clone.pkg),
                            icon: const Icon(Icons.content_paste_rounded, size: 18, color: CyberColors.cyan),
                          ),
                          IconButton(
                            tooltip: 'Backspace',
                            constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
                            padding: EdgeInsets.zero,
                            onPressed: _sending ? null : () => widget.onSendKey?.call(clone.pkg, 67),
                            icon: const Icon(Icons.backspace_outlined, size: 18, color: Colors.white70),
                          ),
                          FilledButton(
                            style: FilledButton.styleFrom(
                              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                              minimumSize: const Size(0, 34),
                              backgroundColor: CyberColors.emerald,
                              foregroundColor: const Color(0xFF080A10),
                            ),
                            onPressed: _sending ? null : () => _sendTypedText(clone.pkg, enter: false),
                            child: const Text('Send', style: TextStyle(fontWeight: FontWeight.w900, fontSize: 12)),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    super.build(context);
    return PopScope(
      canPop: _expanded == null,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && _expanded != null) _collapse();
      },
      child: OverlayPortal(
        controller: _portal,
        overlayChildBuilder: _fullView,
        child: LayoutBuilder(builder: (context, constraints) {
          final width = constraints.maxWidth;
          final columns = width < 270 ? 1 : (width / 180).floor().clamp(2, 4);
          const gap = 10.0;
          final cardWidth = (width - gap * (columns - 1)) / columns;
          return Wrap(
            spacing: gap,
            runSpacing: gap,
            children: [
              for (final clone in widget.clones)
                SizedBox(
                  key: ValueKey(clone.pkg),
                  width: cardWidth,
                  child: _previewCard(clone, widget.feeds[clone.pkg]),
                ),
            ],
          );
        }),
      ),
    );
  }

  Widget _previewCard(RejoinerCloneStatus clone, LiveFeed? feed) {
    final tools = widget.autoClick;
    if (tools == null || !clone.isNormalClone || !(widget.ecoMode || feed?.isEco == true)) {
      return _card(clone, feed);
    }
    // A selected preview needs a clear view of its target even at Eco resolution.
    return ListenableBuilder(listenable: tools, builder: (_, __) => _card(clone, feed));
  }

  Widget _card(RejoinerCloneStatus clone, LiveFeed? feed) {
    final ready = _hasFrame(feed);
    final tools = clone.isNormalClone ? widget.autoClick : null;
    final covered = (widget.ecoMode || feed?.isEco == true) && tools?.selected(clone.pkg) != true;
    final starting = !ready && feed != null && (feed.textureId >= 0 || feed.restarting);
    final blocked = feed?.blocked == true || feed?.needsUpdate == true;
    final canLaunch = !blocked && !starting && widget.onLaunch != null;
    final color = ready ? CyberColors.emerald : CyberColors.textSecondary;
    final message = feed != null && feed.message.isNotEmpty
        ? feed.message
        : starting
            ? 'Connecting…'
            : 'Launch';
    final hasRunningDetail =
        clone.detail.isNotEmpty && clone.detail != 'Not running' && clone.detail != 'Active';
    final status = ready && clone.state == 'STOPPED'
        ? ['Live view', clone.targetGame]
        : ready && clone.state == 'RUNNING'
            ? (hasRunningDetail ? ['ONLINE', clone.detail] : ['Live view', clone.targetGame])
            : [clone.state, clone.detail];
    return Material(
      color: CyberColors.surface,
      clipBehavior: Clip.antiAlias,
      shape: RoundedRectangleBorder(
        side: const BorderSide(color: CyberColors.border),
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(10, 8, 6, 8),
            child: Row(
              children: [
                Expanded(
                  child: _ScrollSafeTap(
                    onTap: ready
                        ? () => _expand(clone.pkg)
                        : canLaunch
                            ? () => widget.onLaunch!(clone.pkg)
                            : null,
                    child: Padding(
                      padding: const EdgeInsets.symmetric(vertical: 2),
                      child: Row(
                        children: [
                          Text('#${clone.slotNumber}', style: TextStyle(fontSize: 11, color: color, fontWeight: FontWeight.bold)),
                          const SizedBox(width: 6),
                          Expanded(
                            child: Text(_name(clone), maxLines: 1, overflow: TextOverflow.ellipsis,
                                style: const TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                          ),
                          if (widget.muted.contains(clone.pkg))
                            const Padding(
                              padding: EdgeInsets.only(right: 4),
                              child: Icon(Icons.volume_off_rounded, size: 13, color: CyberColors.amber),
                            ),
                          if (ready) const Icon(Icons.open_in_full_rounded, size: 14, color: CyberColors.textSecondary),
                        ],
                      ),
                    ),
                  ),
                ),
                if (widget.onRestart != null || widget.onStop != null || widget.onMute != null)
                  SizedBox(
                    width: 32,
                    height: 32,
                    child: PopupMenuButton<String>(
                      padding: EdgeInsets.zero,
                      iconSize: 17,
                      icon: const Icon(Icons.more_vert_rounded, color: CyberColors.textSecondary),
                      color: CyberColors.surfaceElevated,
                      onSelected: (act) {
                        if (act == 'restart') widget.onRestart?.call(clone.pkg);
                        if (act == 'stop') widget.onStop?.call(clone.pkg);
                        if (act == 'mute') widget.onMute?.call(clone.pkg, !widget.muted.contains(clone.pkg));
                      },
                      itemBuilder: (_) => [
                        if (widget.onMute != null)
                          PopupMenuItem(
                            value: 'mute',
                            child: Row(
                              children: [
                                Icon(
                                  widget.muted.contains(clone.pkg) ? Icons.volume_up_rounded : Icons.volume_off_rounded,
                                  size: 16,
                                  color: CyberColors.amber,
                                ),
                                const SizedBox(width: 8),
                                Text(
                                  widget.muted.contains(clone.pkg) ? 'Unmute instance' : 'Mute instance',
                                  style: const TextStyle(fontSize: 12.5),
                                ),
                              ],
                            ),
                          ),
                        if (widget.onRestart != null && feed?.restarting != true)
                          const PopupMenuItem(
                            value: 'restart',
                            child: Row(
                              children: [
                                Icon(Icons.restart_alt_rounded, size: 16, color: CyberColors.emerald),
                                SizedBox(width: 8),
                                Text('Restart instance', style: TextStyle(fontSize: 12.5)),
                              ],
                            ),
                          ),
                        if (widget.onStop != null)
                          const PopupMenuItem(
                            value: 'stop',
                            child: Row(
                              children: [
                                Icon(Icons.stop_circle_outlined, size: 16, color: CyberColors.crimson),
                                SizedBox(width: 8),
                                Text('Stop instance', style: TextStyle(fontSize: 12.5)),
                              ],
                            ),
                          ),
                      ],
                    ),
                  ),
              ],
            ),
          ),
          _ScrollSafeTap(
            controller: tools,
            onTap: ready
                ? () => _expand(clone.pkg)
                : canLaunch
                    ? () => widget.onLaunch!(clone.pkg)
                    : null,
            child: Column(
              children: [
                AspectRatio(
                  aspectRatio: 16 / 9,
                  child: ColoredBox(
                    color: const Color(0xFF07090F),
                    child: Center(
                      child: ready && feed != null
                          ? (_expanded != null
                              ? null
                              : covered
                                  ? RepaintBoundary(
                                      child: Stack(
                                        fit: StackFit.expand,
                                        children: [
                                          Center(
                                            child: AspectRatio(
                                              aspectRatio: feed.width / feed.height,
                                              child: _uprightTexture(feed, FilterQuality.none),
                                            ),
                                          ),
                                          const Positioned.fill(
                                            child: DecoratedBox(
                                              decoration: BoxDecoration(
                                                gradient: LinearGradient(
                                                  begin: Alignment.topCenter,
                                                  end: Alignment.bottomCenter,
                                                  colors: [
                                                    Color(0x58061411),
                                                    Color(0x78060B14),
                                                    Color(0x9904070E),
                                                  ],
                                                ),
                                              ),
                                            ),
                                          ),
                                          Center(
                                            child: Padding(
                                              padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
                                              child: FittedBox(
                                                fit: BoxFit.scaleDown,
                                                child: Container(
                                                  padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 5),
                                                  decoration: BoxDecoration(
                                                    color: const Color(0x9E071116),
                                                    borderRadius: BorderRadius.circular(10),
                                                    border: Border.all(
                                                      color: CyberColors.emerald.withValues(alpha: 0.55),
                                                      width: 1,
                                                    ),
                                                    boxShadow: const [
                                                      BoxShadow(
                                                        color: Color(0xBD000000),
                                                        blurRadius: 14,
                                                        spreadRadius: 1,
                                                        offset: Offset(0, 4),
                                                      ),
                                                    ],
                                                  ),
                                                  child: Column(
                                                    mainAxisSize: MainAxisSize.min,
                                                    children: [
                                                      const Row(
                                                        mainAxisSize: MainAxisSize.min,
                                                        children: [
                                                          Icon(Icons.eco_rounded, color: CyberColors.emerald, size: 13),
                                                          SizedBox(width: 4),
                                                          Text(
                                                            'ECO · 320×180',
                                                            style: TextStyle(
                                                              color: CyberColors.emerald,
                                                              fontSize: 10,
                                                              fontWeight: FontWeight.w900,
                                                              letterSpacing: 0.4,
                                                              shadows: [
                                                                Shadow(color: Color(0xCC000000), blurRadius: 4),
                                                              ],
                                                            ),
                                                          ),
                                                        ],
                                                      ),
                                                      const SizedBox(height: 2),
                                                      Text(
                                                        clone.ramMb > 0 ? '${clone.ramMb}MB • Tap to open' : 'AFK • Tap to open',
                                                        style: const TextStyle(
                                                          color: Color(0xDDE4F4EE),
                                                          fontSize: 9,
                                                          fontWeight: FontWeight.w600,
                                                          shadows: [
                                                            Shadow(color: Color(0xCC000000), blurRadius: 4),
                                                          ],
                                                        ),
                                                      ),
                                                    ],
                                                  ),
                                                ),
                                              ),
                                            ),
                                          ),
                                        ],
                                      ),
                                    )
                                  : RepaintBoundary(
                                      child: AspectRatio(
                                        aspectRatio: feed.width / feed.height,
                                        child: _withTarget(
                                          clone.pkg, feed, tools, widget.onAutoTap,
                                          expanded: false,
                                          child: _uprightTexture(feed, FilterQuality.none),
                                        ),
                                      ),
                                    ))
                          : Padding(
                              padding: const EdgeInsets.all(6),
                              child: Row(
                                mainAxisAlignment: MainAxisAlignment.center,
                                children: [
                                  Icon(blocked ? Icons.info_outline_rounded : starting ? Icons.hourglass_top_rounded : Icons.play_arrow_rounded, size: 20, color: color),
                                  const SizedBox(width: 4),
                                  Flexible(child: Text(message, maxLines: 3, overflow: TextOverflow.ellipsis,
                                      style: const TextStyle(fontSize: 11))),
                                ],
                              ),
                            ),
                    ),
                  ),
                ),
                Padding(
                  padding: const EdgeInsets.all(10),
                  child: Row(
                    children: [
                      Icon(Icons.circle, color: color, size: 7),
                      const SizedBox(width: 6),
                      Expanded(
                        child: Text(
                          status.where((s) => s.isNotEmpty).join(' · '),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(fontSize: 10.5, color: color),
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _ScrollSafeTap extends StatefulWidget {
  const _ScrollSafeTap({required this.child, this.onTap, this.controller});
  final LiveAutoClickController? controller;
  final Widget child;
  final VoidCallback? onTap;

  @override
  State<_ScrollSafeTap> createState() => _ScrollSafeTapState();
}

class _ScrollSafeTapState extends State<_ScrollSafeTap> {
  static const double _maxTapSlop = 10.0;
  static const int _maxTapMs = 450;

  int? _pointer;
  Offset? _downPos;
  int _downMs = 0;
  bool _cancelled = false;

  void _reset() {
    _pointer = null;
    _downPos = null;
    _cancelled = false;
  }

  @override
  Widget build(BuildContext context) {
    final onTap = widget.onTap;
    if (onTap == null) return widget.child;
    return Listener(
      behavior: HitTestBehavior.translucent,
      onPointerDown: (e) {
        if (_pointer != null || widget.controller?.isHandlePointer(e.pointer) == true) return;
        final scrollable = Scrollable.maybeOf(context);
        if (scrollable != null && scrollable.position.isScrollingNotifier.value) {
          return;
        }
        _pointer = e.pointer;
        _downPos = e.position;
        _downMs = DateTime.now().millisecondsSinceEpoch;
        _cancelled = false;
      },
      onPointerMove: (e) {
        if (e.pointer != _pointer || _cancelled || _downPos == null) return;
        if ((e.position - _downPos!).distance > _maxTapSlop) {
          _cancelled = true;
        }
      },
      onPointerCancel: (e) {
        if (e.pointer == _pointer) _reset();
      },
      onPointerUp: (e) {
        if (e.pointer != _pointer) return;
        final downPos = _downPos;
        final elapsed = DateTime.now().millisecondsSinceEpoch - _downMs;
        final shouldFire = !_cancelled &&
            downPos != null &&
            (e.position - downPos).distance <= _maxTapSlop &&
            elapsed <= _maxTapMs;
        _reset();
        if (shouldFire) {
          widget.onTap?.call();
        }
      },
      child: widget.child,
    );
  }
}

Widget _withTarget(
  String pkg,
  LiveFeed feed,
  LiveAutoClickController? controller,
  LiveAutoTap? send, {
  required bool expanded,
  required Widget child,
}) {
  if (controller == null) return child;
  return LiveAutoClickTarget(
    // Drop any drag or pending tick when a frame changes its coordinate space.
    key: ValueKey((pkg, feed.textureId, feed.width, feed.height, feed.textureTurns)),
    controller: controller,
    pkg: pkg,
    enabled: _hasFrame(feed) && !feed.blocked && !feed.restarting && !feed.needsUpdate,
    onTap: send == null ? null : (point) => send(pkg, feed, point, expanded),
    child: child,
  );
}

class _InteractiveFeed extends StatefulWidget {
  const _InteractiveFeed({
    super.key,
    required this.pkg,
    required this.feed,
    required this.onTouch,
    required this.autoClick,
    required this.onAutoTap,
    this.fill = false,
  });

  final String pkg;
  final LiveFeed feed;
  final LiveTouch? onTouch;
  final LiveAutoClickController? autoClick;
  final LiveAutoTap? onAutoTap;
  final bool fill;

  @override
  State<_InteractiveFeed> createState() => _InteractiveFeedState();
}

class _InteractiveFeedState extends State<_InteractiveFeed> with WidgetsBindingObserver {
  final _pointers = <int, Offset>{};
  final _lastMove = <int, Duration>{};

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  void _cancel(_InteractiveFeed target) {
    if (_pointers.isNotEmpty) {
      final entry = _pointers.entries.first;
      target.onTouch?.call(target.pkg, 'cancel', entry.key, entry.value.dx, entry.value.dy);
    }
    _pointers.clear();
    _lastMove.clear();
  }

  @override
  void didUpdateWidget(_InteractiveFeed oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.pkg != widget.pkg ||
        oldWidget.feed.textureId != widget.feed.textureId ||
        oldWidget.feed.textureTurns != widget.feed.textureTurns ||
        oldWidget.feed.width != widget.feed.width ||
        oldWidget.feed.height != widget.feed.height ||
        widget.onTouch == null) {
      _cancel(oldWidget);
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state != AppLifecycleState.resumed) _cancel(widget);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _cancel(widget);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final child = LayoutBuilder(builder: (_, constraints) {
      void send(String action, PointerEvent event) {
        if (widget.onTouch == null || (action != 'down' && !_pointers.containsKey(event.pointer))) return;
        if (action == 'cancel') {
          // Android CANCEL ends every finger in the gesture.
          _cancel(widget);
          return;
        }
        final width = constraints.maxWidth;
        final height = constraints.maxHeight;
        if (width <= 0 || height <= 0) return;
        var x = (event.localPosition.dx / width).clamp(0.0, 1.0).toDouble();
        var y = (event.localPosition.dy / height).clamp(0.0, 1.0).toDouble();
        final previous = _pointers[event.pointer];
        final last = _lastMove[event.pointer];
        // Keep tiny movements on the host from turning taps into drags
        // on a larger virtual display. The first real swipe is sent immediately.
        if (previous != null && last == null) {
          final dx = (x - previous.dx) * width;
          final dy = (y - previous.dy) * height;
          if (dx * dx + dy * dy <= 9) {
            if (action == 'move') return;
            x = previous.dx;
            y = previous.dy;
          }
        }
        if (action == 'move') {
          if (last != null && event.timeStamp - last < const Duration(milliseconds: 8)) return;
          _lastMove[event.pointer] = event.timeStamp;
        }
        if (action == 'up') {
          _pointers.remove(event.pointer);
          _lastMove.remove(event.pointer);
        } else {
          _pointers[event.pointer] = Offset(x, y);
        }
        widget.onTouch!(widget.pkg, action, event.pointer, x, y);
      }

      final autoTap = widget.onAutoTap;
      return _withTarget(
        widget.pkg, widget.feed, widget.autoClick,
        autoTap == null ? null : (pkg, feed, point, expanded) {
          if (_pointers.isEmpty) autoTap(pkg, feed, point, expanded);
        },
        expanded: true,
        child: Listener(
          behavior: HitTestBehavior.opaque,
          onPointerDown: (e) => send('down', e),
          onPointerMove: (e) => send('move', e),
          onPointerUp: (e) => send('up', e),
          onPointerCancel: (e) => send('cancel', e),
          child: _uprightTexture(widget.feed, FilterQuality.low),
        ),
      );
    });
    if (widget.fill) {
      return SizedBox.expand(child: child);
    }
    // Only the actual game surface receives input, never the surrounding letterbox.
    return AspectRatio(
      aspectRatio: widget.feed.width / widget.feed.height,
      child: child,
    );
  }
}
