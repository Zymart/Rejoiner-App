import 'package:delta_cloner/models/clone_models.dart';
import 'package:delta_cloner/theme/cyber_theme.dart';
import 'package:delta_cloner/widgets/live_auto_click.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

const _one = 'normal.one';
const _two = 'normal.two';
const _second = Duration(seconds: 1);
const _imageKey = Key('live-image');

Widget _surface(
  LiveAutoClickController controller,
  ValueChanged<Offset>? onTap, {
  bool enabled = true,
  bool ticker = true,
  bool covered = false,
  bool hidden = false,
  VoidCallback? onManual,
  int turns = 0,
}) {
  return MaterialApp(
    home: Scaffold(
      body: Stack(
        children: [
          Center(
            child: Offstage(
              offstage: hidden,
              child: TickerMode(
                enabled: ticker,
                child: RotatedBox(
                  quarterTurns: turns,
                  child: SizedBox(
                    key: _imageKey,
                    width: 240,
                    height: 120,
                    child: LiveAutoClickTarget(
                      controller: controller,
                      pkg: _one,
                      onTap: onTap,
                      enabled: enabled,
                      child: Listener(
                        onPointerDown: (_) => onManual?.call(),
                        child: const ColoredBox(color: Colors.black),
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ),
          if (covered) const Positioned.fill(child: ColoredBox(color: Colors.black)),
        ],
      ),
    ),
  );
}

void main() {
  test('one target per selected package, bounded rate, stop and remove', () {
    final controller = LiveAutoClickController();
    addTearDown(controller.dispose);
    expect(controller.selected(_one), isFalse);
    controller.configure({_one, _two}, interval: Duration.zero);
    expect(controller.interval, const Duration(milliseconds: 300));
    expect(controller.running(_one), isFalse);
    expect(controller.positionOf(_two), const Offset(.5, .5));
    controller.configure({_one, _two}, start: true);
    controller.retainOnly({_one});
    expect(controller.running(_one), isTrue);
    expect(controller.running(_two), isFalse);
    expect(controller.selected(_two), isFalse);
    controller.pause();
    expect(controller.running(_one), isFalse);
    expect(controller.selected(_one), isTrue);
    controller.clear();
    expect(controller.positionOf(_one), isNull);
  });

  testWidgets('Tools selects all or individual clones and supports paused placement', (tester) async {
    final controller = LiveAutoClickController();
    addTearDown(controller.dispose);
    await tester.binding.setSurfaceSize(const Size(340, 660));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(MaterialApp(
      theme: buildCyberTheme(),
      home: Scaffold(
        body: LiveAutoClickTools(
          controller: controller,
          clones: [
            RejoinerCloneStatus.fromMap({'pkg': _one, 'slotNumber': 1, 'label': 'Alpha'}),
            RejoinerCloneStatus.fromMap({'pkg': _two, 'slotNumber': 2, 'label': 'Beta'}),
          ],
        ),
      ),
    ));
    await tester.tap(find.text('Tools'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('0.5 s'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('All'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Place paused'));
    await tester.pumpAndSettle();
    expect(controller.interval, const Duration(milliseconds: 500));
    expect(controller.selected(_one), isTrue);
    expect(controller.selected(_two), isTrue);
    expect(controller.running(_one), isFalse);
    await tester.tap(find.byTooltip('Start all targets'));
    await tester.pumpAndSettle();
    expect(controller.running(_two), isTrue);
    await tester.tap(find.byTooltip('Pause all targets'));
    await tester.pumpAndSettle();
    expect(controller.running(_two), isFalse);
    await tester.tap(find.text('Tools'));
    await tester.pumpAndSettle();
    await tester.tap(find.textContaining('Beta'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Start'));
    await tester.pumpAndSettle();
    expect(controller.running(_one), isTrue);
    expect(controller.selected(_two), isFalse);
    await tester.tap(find.text('Tools'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Clear'));
    await tester.pumpAndSettle();
    expect(controller.selected(_one), isFalse);
  });

  testWidgets('dragging consumes touches, pauses taps and only moves one clone', (tester) async {
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    final controller = LiveAutoClickController()..configure({_one, _two});
    addTearDown(controller.dispose);
    final taps = <Offset>[];
    var manual = 0;
    await tester.pumpWidget(_surface(controller, taps.add, onManual: () => manual++));
    final center = tester.getCenter(find.byKey(_imageKey));
    await tester.pump(_second);
    expect(taps, isEmpty);
    await tester.tapAt(center);
    await tester.pump();
    expect(controller.running(_one), isTrue);
    final drag = await tester.startGesture(center, pointer: 17);
    expect(controller.isHandlePointer(17), isTrue);
    await drag.moveBy(const Offset(60, -30));
    await tester.pump(_second);
    expect(taps, isEmpty);
    await drag.up();
    await tester.pump();
    expect(controller.isHandlePointer(17), isFalse);
    expect(controller.positionOf(_one), const Offset(.75, .25));
    expect(controller.positionOf(_two), const Offset(.5, .5));
    expect(manual, 0);
    await tester.pump(_second);
    expect(taps, [const Offset(.75, .25)]);
    await tester.tapAt(center);
    expect(manual, 1);
    await tester.tapAt(center + const Offset(60, -30));
    await tester.pump(_second);
    expect(taps, hasLength(1));
    expect(controller.running(_one), isFalse);
  });

  testWidgets('rotated targets stay in normalized game space even when dragged off an edge', (tester) async {
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    final controller = LiveAutoClickController()..configure({_one}, start: true);
    addTearDown(controller.dispose);
    final taps = <Offset>[];
    await tester.pumpWidget(_surface(controller, taps.add, turns: 1));
    final center = tester.getCenter(find.byKey(_imageKey));
    final drag = await tester.startGesture(center);
    await drag.moveBy(const Offset(30, 60));
    await drag.up();
    await tester.pump();
    await tester.pump(_second);
    expect(taps.single.dx, closeTo(.75, .00001));
    expect(taps.single.dy, closeTo(.25, .00001));
    final edge = await tester.startGesture(center + const Offset(30, 60));
    await edge.moveBy(const Offset(140, 150));
    await edge.up();
    await tester.pump();
    final point = controller.positionOf(_one)!;
    expect(point.dx, inExclusiveRange(.99, 1.0));
    expect(point.dy, inExclusiveRange(0, .01));
    controller.clear();
    await tester.pump();
  });

  testWidgets('ignores obscured or inactive surfaces, background app and disposed feeds', (tester) async {
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    final controller = LiveAutoClickController()..configure({_one}, start: true);
    addTearDown(controller.dispose);
    final taps = <Offset>[];
    await tester.pumpWidget(_surface(controller, taps.add));
    await tester.pump(_second);
    expect(taps, hasLength(1));
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    await tester.pump(_second);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    for (final page in [
      _surface(controller, taps.add, hidden: true),
      _surface(controller, taps.add, covered: true),
      _surface(controller, taps.add, ticker: false),
      _surface(controller, taps.add, enabled: false),
      _surface(controller, null),
    ]) {
      await tester.pumpWidget(page);
      await tester.pump(_second);
      expect(taps, hasLength(1));
    }
    await tester.pumpWidget(_surface(controller, taps.add));
    await tester.pump(_second);
    expect(taps, hasLength(2));
    final context = tester.element(find.byKey(_imageKey));
    showDialog<void>(context: context, builder: (_) => const AlertDialog(title: Text('Covered')));
    await tester.pumpAndSettle();
    await tester.pump(_second);
    expect(taps, hasLength(2));
    await tester.pumpWidget(const SizedBox.shrink());
    await tester.pump(_second);
    expect(taps, hasLength(2));
  });
}
