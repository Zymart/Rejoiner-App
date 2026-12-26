import 'dart:async';

import 'package:flutter/gestures.dart'
    show EagerGestureRecognizer, HitTestResult, PointerDownEvent, PointerEvent, PointerMoveEvent, PointerUpEvent;
import 'package:flutter/material.dart';

import '../models/clone_models.dart';
import '../theme/cyber_theme.dart';

/// Session-only settings. There is no background task or system overlay.
/// Input is emitted by a visible Live surface, never by this controller.
class LiveAutoClickController extends ChangeNotifier {
  final _positions = <String, Offset>{};
  final _active = <String>{};
  final _handlePointers = <int>{};
  Duration _interval = const Duration(seconds: 1);

  Duration get interval => _interval;
  bool selected(String pkg) => _positions.containsKey(pkg);
  bool running(String pkg) => _active.contains(pkg);
  Offset? positionOf(String pkg) => _positions[pkg];

  // Let the card's raw pointer listener ignore a tap that hit a handle.
  bool isHandlePointer(int pointer) => _handlePointers.contains(pointer);

  void configure(
    Set<String> packages, {
    Duration interval = const Duration(seconds: 1),
    bool start = false,
  }) {
    _interval = interval < const Duration(milliseconds: 300)
        ? const Duration(milliseconds: 300)
        : interval;
    _positions.removeWhere((pkg, _) => !packages.contains(pkg));
    for (final pkg in packages) {
      if (pkg.isNotEmpty) _positions.putIfAbsent(pkg, () => const Offset(.5, .5));
    }
    _active.clear();
    if (start) _active.addAll(_positions.keys);
    notifyListeners();
  }

  void retainOnly(Set<String> allowed) {
    final before = _positions.length;
    _positions.removeWhere((pkg, _) => !allowed.contains(pkg));
    _active.retainAll(allowed);
    if (before != _positions.length) notifyListeners();
  }

  void clear() => retainOnly(const {});

  void pause() {
    if (_active.isEmpty) return;
    _active.clear();
    notifyListeners();
  }

  void _start() {
    _active.addAll(_positions.keys);
    notifyListeners();
  }

  void _toggle(String pkg) {
    if (!_positions.containsKey(pkg)) return;
    if (!_active.remove(pkg)) _active.add(pkg);
    notifyListeners();
  }

  void _place(String pkg, Offset point) {
    if (!_positions.containsKey(pkg)) return;
    _positions[pkg] = point;
    notifyListeners();
  }
}

class LiveAutoClickTools extends StatelessWidget {
  const LiveAutoClickTools({super.key, required this.controller, required this.clones});

  final LiveAutoClickController controller;
  final List<RejoinerCloneStatus> clones;

  @override
  Widget build(BuildContext context) => ListenableBuilder(
        listenable: controller,
        builder: (context, _) {
          final total = controller._positions.length;
          final running = controller._active.length;
          return Material(
            color: CyberColors.surface,
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(16),
              side: const BorderSide(color: CyberColors.border),
            ),
            child: ListTile(
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
              leading: const Icon(Icons.ads_click_rounded, color: CyberColors.cyan),
              title: const Text('Tools', style: TextStyle(fontSize: 14, fontWeight: FontWeight.w800)),
              subtitle: Text(
                total == 0
                    ? 'Auto click · Normal Roblox'
                    : running == 0
                        ? 'Auto click · $total paused'
                        : 'Auto click · $running of $total on',
                style: const TextStyle(fontSize: 12, color: CyberColors.textSecondary),
              ),
              trailing: total == 0
                  ? const Icon(Icons.chevron_right_rounded)
                  : IconButton(
                      tooltip: running == 0 ? 'Start all targets' : 'Pause all targets',
                      onPressed: running == 0 ? controller._start : controller.pause,
                      color: running == 0 ? CyberColors.emerald : CyberColors.amber,
                      icon: Icon(running == 0 ? Icons.play_circle_rounded : Icons.pause_circle_rounded),
                    ),
              onTap: () => showModalBottomSheet<void>(
                context: context,
                useSafeArea: true,
                showDragHandle: true,
                isScrollControlled: true,
                builder: (_) => _Picker(controller: controller, clones: clones),
              ),
            ),
          );
        },
      );
}

class _Picker extends StatefulWidget {
  const _Picker({required this.controller, required this.clones});

  final LiveAutoClickController controller;
  final List<RejoinerCloneStatus> clones;

  @override
  State<_Picker> createState() => _PickerState();
}

class _PickerState extends State<_Picker> {
  late final _packages = widget.clones.map((clone) => clone.pkg).toSet();
  late final _selected = _packages.where((pkg) => widget.controller.positionOf(pkg) != null).toSet();
  late var _interval = widget.controller.interval.inMilliseconds;

  void _save(bool start) {
    widget.controller.configure(_selected, interval: Duration(milliseconds: _interval), start: start);
    Navigator.pop(context);
  }

  @override
  Widget build(BuildContext context) {
    final all = _selected.length == _packages.length;
    return SafeArea(
      top: false,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(18, 0, 18, 12),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                const Expanded(
                  child: Text('Auto click', style: TextStyle(fontSize: 20, fontWeight: FontWeight.w800)),
                ),
                if (widget.controller._positions.isNotEmpty)
                  TextButton(
                    onPressed: () {
                      widget.controller.clear();
                      Navigator.pop(context);
                    },
                    child: const Text('Clear', style: TextStyle(color: CyberColors.crimson)),
                  ),
                IconButton(
                  tooltip: 'Close',
                  icon: const Icon(Icons.close_rounded),
                  onPressed: () => Navigator.pop(context),
                ),
              ],
            ),
            if (_packages.isEmpty)
              const Text('Create a Normal Roblox clone to add a target.')
            else ...[
              Flexible(
                child: SingleChildScrollView(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      const Text(
                        'Drag a target on each Normal Roblox preview. Tap it to start or pause. Only visible targets in Live can tap.',
                        style: TextStyle(color: CyberColors.textSecondary, height: 1.4),
                      ),
                      const SizedBox(height: 16),
                      const Text('Tap interval', style: TextStyle(fontWeight: FontWeight.w700)),
                      Wrap(
                        spacing: 6,
                        children: [
                          for (final ms in [300, 500, 1000, 2000, 5000])
                            ChoiceChip(
                              label: Text(ms < 1000 ? '${ms / 1000} s' : '${ms ~/ 1000} s'),
                              selected: _interval == ms,
                              showCheckmark: false,
                              onSelected: (_) => setState(() => _interval = ms),
                            ),
                        ],
                      ),
                      CheckboxListTile(
                        title: const Text('All', style: TextStyle(fontWeight: FontWeight.w700)),
                        contentPadding: EdgeInsets.zero,
                        value: all,
                        onChanged: (_) => setState(() {
                          if (all) {
                            _selected.clear();
                          } else {
                            _selected.addAll(_packages);
                          }
                        }),
                      ),
                      const Divider(height: 1, color: CyberColors.border),
                      for (final clone in widget.clones)
                        CheckboxListTile(
                          contentPadding: EdgeInsets.zero,
                          title: Text(
                            '#${clone.slotNumber}  ${clone.username.isEmpty ? clone.label : '@${clone.username}'}',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                          value: _selected.contains(clone.pkg),
                          onChanged: (checked) => setState(() {
                            if (checked == true) {
                              _selected.add(clone.pkg);
                            } else {
                              _selected.remove(clone.pkg);
                            }
                          }),
                        ),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 12),
              Row(
                children: [
                  Expanded(
                    child: OutlinedButton(
                      onPressed: _selected.isEmpty ? null : () => _save(false),
                      child: const Text('Place paused', textAlign: TextAlign.center),
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: FilledButton(
                      onPressed: _selected.isEmpty ? null : () => _save(true),
                      child: const Text('Start'),
                    ),
                  ),
                ],
              ),
            ],
          ],
        ),
      ),
    );
  }
}

/// Wrap only the sized game image so both the drag and the tap use the
/// same normalized coordinates as a finger on the upright Live view.
class LiveAutoClickTarget extends StatefulWidget {
  const LiveAutoClickTarget({
    super.key,
    required this.controller,
    required this.pkg,
    required this.child,
    required this.onTap,
    required this.enabled,
  });

  final LiveAutoClickController controller;
  final String pkg;
  final Widget child;
  final ValueChanged<Offset>? onTap;
  final bool enabled;

  @override
  State<LiveAutoClickTarget> createState() => _LiveAutoClickTargetState();
}

class _LiveAutoClickTargetState extends State<LiveAutoClickTarget> with WidgetsBindingObserver {
  final _marker = GlobalKey();
  Timer? _timer;
  bool _current = false;
  final _touches = <int>{};
  int? _drag;
  late Offset _down;
  late Duration _pressedAt;
  Offset? _preview;

  Offset? get _point => widget.enabled && widget.onTap != null ? widget.controller.positionOf(widget.pkg) : null;

  @override
  void initState() {
    super.initState();
    widget.controller.addListener(_changed);
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _current = TickerMode.of(context) && ModalRoute.isCurrentOf(context) == true;
    _sync();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) => _sync();

  @override
  void didUpdateWidget(covariant LiveAutoClickTarget oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.controller != widget.controller) {
      oldWidget.controller.removeListener(_changed);
      widget.controller.addListener(_changed);
    }
    if (oldWidget.controller != widget.controller || oldWidget.pkg != widget.pkg) {
      _reset(oldWidget.controller);
    }
    _sync();
  }

  void _reset(LiveAutoClickController controller) {
    _timer?.cancel();
    _timer = null;
    controller._handlePointers.removeAll(_touches);
    _touches.clear();
    _drag = null;
    _preview = null;
  }

  @override
  void dispose() {
    widget.controller.removeListener(_changed);
    WidgetsBinding.instance.removeObserver(this);
    _reset(widget.controller);
    super.dispose();
  }

  void _changed() {
    _sync();
    setState(() {});
  }

  bool get _live => _current && WidgetsBinding.instance.lifecycleState == AppLifecycleState.resumed && _point != null;
  bool get _ready => _live && _touches.isEmpty && widget.controller.running(widget.pkg);
  Duration? _scheduledInterval;

  void _sync() {
    if (!_live) {
      _reset(widget.controller);
    } else if (!_ready || _scheduledInterval != widget.controller.interval) {
      _timer?.cancel();
      _timer = null;
    }
    if (_ready && _timer == null) {
      _scheduledInterval = widget.controller.interval;
      _timer = Timer.periodic(widget.controller.interval, (_) => _tick());
    }
  }

  void _tick() {
    if (!mounted || !_ready || Scrollable.maybeOf(context)?.position.isScrollingNotifier.value == true) return;
    // A ListView may keep invisible children mounted. Check the actual
    // contact point against the current view, including clips and overlays.
    final box = _marker.currentContext?.findRenderObject();
    if (box is! RenderBox || !box.attached || !box.hasSize || box.size.isEmpty) return;
    final center = box.localToGlobal(box.size.center(Offset.zero));
    if (!center.isFinite) return;
    final result = HitTestResult();
    WidgetsBinding.instance.hitTestInView(result, center, View.of(context).viewId);
    if (result.path.any((entry) => entry.target == box)) widget.onTap?.call(_point!);
  }

  void _begin(PointerDownEvent event) {
    if (!_live) return;
    widget.controller._handlePointers.add(event.pointer);
    _touches.add(event.pointer);
    _sync();
    if (_drag != null) return;
    _drag = event.pointer;
    _down = event.position;
    _pressedAt = event.timeStamp;
  }

  void _move(PointerMoveEvent event) {
    if (!_live || event.pointer != _drag) return;
    if (_preview == null && (event.position - _down).distance <= 3) return;
    final box = context.findRenderObject() as RenderBox;
    if (box.size.isEmpty) return;
    final delta = box.globalToLocal(event.position) - box.globalToLocal(_down);
    final point = _point!;
    setState(() {
      _preview = Offset(
        (point.dx + delta.dx / box.size.width).clamp(.005, .995).toDouble(),
        (point.dy + delta.dy / box.size.height).clamp(.005, .995).toDouble(),
      );
    });
  }

  void _end(PointerEvent event) {
    if (!_touches.remove(event.pointer)) return;
    widget.controller._handlePointers.remove(event.pointer);
    if (_drag == event.pointer) {
      final next = _preview;
      setState(() {
        _drag = null;
        _preview = null;
      });
      if (event is PointerUpEvent && _live) {
        if (next != null) {
          widget.controller._place(widget.pkg, next);
        } else if (event.timeStamp - _pressedAt < const Duration(milliseconds: 450)) {
          widget.controller._toggle(widget.pkg);
        }
      }
    }
    _sync();
  }

  @override
  Widget build(BuildContext context) {
    final point = _preview ?? _point;
    if (point == null) return widget.child;
    final active = widget.controller.running(widget.pkg);
    final color = active ? CyberColors.emerald : CyberColors.cyan;
    return LayoutBuilder(builder: (context, constraints) {
      final size = constraints.biggest;
      if (size.isEmpty || !size.isFinite) return widget.child;
      final side = (size.shortestSide * .55).clamp(22.0, 44.0).toDouble();
      return Stack(
        fit: StackFit.expand,
        clipBehavior: Clip.hardEdge,
        children: [
          widget.child,
          Positioned(
            left: point.dx * size.width - side / 2,
            top: point.dy * size.height - side / 2,
            width: side,
            height: side,
            child: Semantics(
              label: active ? 'Pause target' : 'Start target',
              button: true,
              onTap: () => widget.controller._toggle(widget.pkg),
              child: RawGestureDetector(
                // Claim vertical drags before the surrounding grid can scroll.
                gestures: {
                  EagerGestureRecognizer: GestureRecognizerFactoryWithHandlers<EagerGestureRecognizer>(
                    () => EagerGestureRecognizer(),
                    (_) {},
                  ),
                },
                child: Listener(
                  key: _marker,
                  behavior: HitTestBehavior.opaque,
                  onPointerDown: _begin,
                  onPointerMove: _move,
                  onPointerUp: _end,
                  onPointerCancel: _end,
                  child: Center(
                    child: Container(
                      width: side * .8,
                      height: side * .8,
                      decoration: BoxDecoration(
                        shape: BoxShape.circle,
                        color: const Color(0xA806070B),
                        border: Border.all(color: color, width: 2),
                      ),
                      child: Icon(
                        active ? Icons.pause_rounded : Icons.play_arrow_rounded,
                        size: side * .47,
                        color: color,
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ),
        ],
      );
    });
  }
}
