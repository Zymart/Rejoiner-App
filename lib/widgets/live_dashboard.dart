import 'package:flutter/gestures.dart' show PointerEvent;
import 'package:flutter/material.dart';

import '../models/clone_models.dart';
import '../models/live_state.dart';
import '../theme/cyber_theme.dart';

typedef LiveTouch = void Function(String pkg, String action, int pointer, double x, double y);

class DashboardModeControl extends StatelessWidget {
  const DashboardModeControl({
    super.key,
    required this.isOwner,
    required this.mode,
    this.onChanged,
    this.onUpgrade,
  });

  final bool isOwner;
  final LiveState mode;
  final ValueChanged<bool>? onChanged;
  final ValueChanged<List<String>>? onUpgrade;

  Future<void> _confirmUpdate(BuildContext context) async {
    final packages = mode.pendingUpdates;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: const Text('Enable live previews?'),
        content: Text(
          'Android will close ${packages.length == 1 ? "this game" : "these ${packages.length} games"} during the update. '
          'Your clones stay installed and keep their data. No new download is needed.\n\n'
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

  @override
  Widget build(BuildContext context) {
    final active = isOwner && mode.enabled;
    return Material(
      color: CyberColors.surface,
      shape: RoundedRectangleBorder(
        side: BorderSide(color: active ? CyberColors.emerald.withValues(alpha: .5) : CyberColors.border),
        borderRadius: BorderRadius.circular(14),
      ),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.grid_view_rounded, size: 18, color: active ? CyberColors.emerald : CyberColors.textSecondary),
                const SizedBox(width: 8),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const Text('Live Dashboard', style: TextStyle(fontSize: 13, fontWeight: FontWeight.w700)),
                      if (isOwner)
                        Text(
                          active ? 'Live previews' : 'Floating windows',
                          style: TextStyle(fontSize: 11, color: active ? CyberColors.emerald : CyberColors.textSecondary),
                        ),
                    ],
                  ),
                ),
                const SizedBox(width: 6),
                TextButton(
                  onPressed: isOwner && onChanged != null ? () => _choose(context) : null,
                  style: TextButton.styleFrom(
                    disabledForegroundColor: CyberColors.textSecondary,
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    textStyle: const TextStyle(fontSize: 12, fontWeight: FontWeight.w700),
                  ),
                  child: Text(isOwner ? 'Change' : 'Coming soon'),
                ),
              ],
            ),
            if (active && (mode.scanning || mode.updating))
              const Padding(
                padding: EdgeInsets.only(bottom: 10),
                child: LinearProgressIndicator(),
              )
            else if (active && mode.pendingUpdates.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(bottom: 10),
                child: SizedBox(
                  width: double.infinity,
                  child: FilledButton.icon(
                    onPressed: onUpgrade == null ? null : () => _confirmUpdate(context),
                    icon: const Icon(Icons.system_update_alt_rounded, size: 17),
                    label: Text(mode.pendingUpdates.length == 1
                        ? 'Update 1 clone for live view'
                        : 'Update ${mode.pendingUpdates.length} clones for live view'),
                  ),
                ),
              ),
            if (isOwner && mode.message.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: Text(mode.message, style: const TextStyle(fontSize: 12, color: CyberColors.textSecondary)),
              ),
          ],
        ),
      ),
    );
  }
}

bool _hasFrame(LiveFeed? feed) =>
    feed != null && feed.ready && feed.textureId >= 0 && feed.width > 0 && feed.height > 0;

String _name(RejoinerCloneStatus clone) => clone.username.isEmpty ? clone.label : '@${clone.username}';

/// Display ownership stays on Android. Expanding only changes where Flutter paints
/// the same texture, so Back requires neither a relaunch nor a native stop call.
class LiveDashboard extends StatefulWidget {
  const LiveDashboard({
    super.key,
    required this.clones,
    required this.feeds,
    this.onLaunch,
    this.onTouch,
  });

  final List<RejoinerCloneStatus> clones;
  final Map<String, LiveFeed> feeds;
  final ValueChanged<String>? onLaunch;
  final LiveTouch? onTouch;

  @override
  State<LiveDashboard> createState() => _LiveDashboardState();
}

class _LiveDashboardState extends State<LiveDashboard> {
  final _portal = OverlayPortalController();
  String? _expanded;
  bool _rotated = false;

  void _expand(String pkg) {
    setState(() {
      _expanded = pkg;
      _rotated = false;
    });
    _portal.show();
  }

  void _collapse() {
    _portal.hide();
    setState(() => _expanded = null);
  }

  Widget _fullView(BuildContext context) {
    final pkg = _expanded;
    final clone = widget.clones.where((item) => item.pkg == pkg).firstOrNull;
    final feed = widget.feeds[pkg];
    // The tab's Scaffold already consumed its safe-area insets, but our overlay
    // covers the entire screen, including the app bar and bottom navigation.
    final view = View.of(context);
    return Positioned.fill(
      child: Material(
        color: Colors.black,
        child: Padding(
          padding: EdgeInsets.fromViewPadding(view.padding, view.devicePixelRatio),
          child: Column(
            children: [
              Row(
                children: [
                  IconButton(
                    tooltip: 'Back to dashboard',
                    onPressed: _collapse,
                    icon: const Icon(Icons.arrow_back_rounded),
                  ),
                  Expanded(
                    child: Text(
                      clone == null ? 'Session unavailable' : _name(clone),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(fontWeight: FontWeight.bold),
                    ),
                  ),
                  IconButton(
                    tooltip: _rotated ? 'Reset view' : 'Rotate view',
                    onPressed: () => setState(() => _rotated = !_rotated),
                    icon: const Icon(Icons.screen_rotation_rounded),
                  ),
                  if (clone != null)
                    Padding(
                      padding: const EdgeInsets.only(right: 16),
                      child: Text('#${clone.slotNumber}', style: const TextStyle(color: CyberColors.emerald)),
                    ),
                ],
              ),
              Expanded(
                child: Center(
                  child: clone != null && feed != null && _hasFrame(feed)
                      ? RotatedBox(
                          quarterTurns: _rotated ? 1 : 0,
                          child: _InteractiveFeed(
                            key: ValueKey(_rotated),
                            pkg: clone.pkg,
                            feed: feed,
                            onTouch: widget.onTouch,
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
            ],
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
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
                  child: _card(clone, widget.feeds[clone.pkg]),
                ),
            ],
          );
        }),
      ),
    );
  }

  Widget _card(RejoinerCloneStatus clone, LiveFeed? feed) {
    final ready = _hasFrame(feed);
    final starting = !ready && feed != null && feed.textureId >= 0;
    final blocked = feed?.blocked == true || feed?.needsUpdate == true;
    final canLaunch = !starting && feed?.needsUpdate != true && widget.onLaunch != null;
    final color = ready ? CyberColors.emerald : CyberColors.textSecondary;
    final message = feed != null && feed.message.isNotEmpty
        ? feed.message
        : starting
            ? 'Connecting…'
            : 'Launch';
    final status = ready && (clone.state == 'STOPPED' || clone.state == 'RUNNING')
        ? ['Live view', clone.targetGame]
        : [clone.state, clone.detail];
    return Material(
      color: CyberColors.surface,
      clipBehavior: Clip.antiAlias,
      shape: RoundedRectangleBorder(
        side: const BorderSide(color: CyberColors.border),
        borderRadius: BorderRadius.circular(14),
      ),
      child: InkWell(
        onTap: ready
            ? () => _expand(clone.pkg)
            : canLaunch
                ? () => widget.onLaunch!(clone.pkg)
                : null,
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.all(10),
              child: Row(
                children: [
                  Text('#${clone.slotNumber}', style: TextStyle(fontSize: 11, color: color, fontWeight: FontWeight.bold)),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(_name(clone), maxLines: 1, overflow: TextOverflow.ellipsis,
                        style: const TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                  ),
                  if (ready) const Icon(Icons.open_in_full_rounded, size: 14, color: CyberColors.textSecondary),
                ],
              ),
            ),
            AspectRatio(
              aspectRatio: 16 / 9,
              child: ColoredBox(
                color: Colors.black,
                child: Center(
                  child: ready && feed != null
                      ? (_expanded == clone.pkg
                          ? null
                          : AspectRatio(
                              aspectRatio: feed.width / feed.height,
                              child: Texture(textureId: feed.textureId, filterQuality: FilterQuality.low),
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
    );
  }
}

class _InteractiveFeed extends StatefulWidget {
  const _InteractiveFeed({super.key, required this.pkg, required this.feed, required this.onTouch});

  final String pkg;
  final LiveFeed feed;
  final LiveTouch? onTouch;

  @override
  State<_InteractiveFeed> createState() => _InteractiveFeedState();
}

class _InteractiveFeedState extends State<_InteractiveFeed> with WidgetsBindingObserver {
  final _pointers = <int, Offset>{};

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  void _cancel(_InteractiveFeed target) {
    for (final entry in _pointers.entries) {
      target.onTouch?.call(target.pkg, 'cancel', entry.key, entry.value.dx, entry.value.dy);
    }
    _pointers.clear();
  }

  @override
  void didUpdateWidget(_InteractiveFeed oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.pkg != widget.pkg ||
        oldWidget.feed.textureId != widget.feed.textureId ||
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
    // Only the actual game surface receives input, never the surrounding letterbox.
    return AspectRatio(
      aspectRatio: widget.feed.width / widget.feed.height,
      child: LayoutBuilder(builder: (_, constraints) {
        void send(String action, PointerEvent event) {
          if (widget.onTouch == null || (action != 'down' && !_pointers.containsKey(event.pointer))) return;
          final x = (event.localPosition.dx / constraints.maxWidth).clamp(0.0, 1.0).toDouble();
          final y = (event.localPosition.dy / constraints.maxHeight).clamp(0.0, 1.0).toDouble();
          if (action == 'up' || action == 'cancel') {
            _pointers.remove(event.pointer);
          } else {
            _pointers[event.pointer] = Offset(x, y);
          }
          widget.onTouch!(widget.pkg, action, event.pointer, x, y);
        }

        return Listener(
          behavior: HitTestBehavior.opaque,
          onPointerDown: (e) => send('down', e),
          onPointerMove: (e) => send('move', e),
          onPointerUp: (e) => send('up', e),
          onPointerCancel: (e) => send('cancel', e),
          child: Texture(textureId: widget.feed.textureId),
        );
      }),
    );
  }
}
