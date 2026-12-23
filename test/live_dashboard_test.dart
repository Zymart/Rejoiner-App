import 'package:delta_cloner/models/clone_models.dart';
import 'package:delta_cloner/models/live_state.dart';
import 'package:delta_cloner/theme/cyber_theme.dart';
import 'package:delta_cloner/widgets/live_dashboard.dart';
import 'package:delta_cloner/widgets/rejoiner_tab.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

const _one = 'com.roblox.clienv';
const _two = 'com.roblox.clienw';
const _active = LiveState(enabled: true, feeds: {
  _one: LiveFeed(textureId: 7, ready: true, width: 640, height: 360),
  _two: LiveFeed(textureId: 9, ready: true, width: 360, height: 640),
});

Future<void> _phone(WidgetTester tester) async {
  await tester.binding.setSurfaceSize(const Size(390, 820));
  addTearDown(() => tester.binding.setSurfaceSize(null));
}

Widget _app({
  bool owner = true,
  bool running = true,
  LiveState live = const LiveState(),
  ValueNotifier<LiveState>? updates,
  ValueChanged<bool>? change,
  ValueChanged<List<String>>? upgrade,
  ValueChanged<String>? launch,
  LiveTouch? touch,
}) {
  return MaterialApp(
    theme: buildCyberTheme(),
    home: Scaffold(
      body: RejoinerTab(
        isOwner: owner,
        live: live,
        liveUpdates: updates,
        status: RejoinerStatusInfo.fromMap({
          'running': running,
          'clones': [
            {'pkg': _one, 'label': 'Roblox 1', 'slotNumber': 1},
            {'pkg': _two, 'label': 'Roblox 2', 'slotNumber': 2},
          ],
        }),
        busy: false,
        onModeChanged: change,
        onUpgrade: upgrade,
        onLaunchLive: launch,
        onLiveTouch: touch,
        onTogglePause: () => fail('Unexpected pause'),
        onToggleRejoiner: () => fail('Unexpected start or stop'),
      ),
    ),
  );
}

Finder _texture(int id) => find.byWidgetPredicate((w) => w is Texture && w.textureId == id);

void main() {
  testWidgets('Clients only see the original console and a disabled Coming soon control', (tester) async {
    await _phone(tester);
    await tester.pumpWidget(_app(
      owner: false,
      live: _active,
      change: (_) => fail('Clients cannot change modes'),
    ));
    expect(find.text('Change'), findsNothing);
    expect(find.byType(Texture), findsNothing);
    expect(find.text('Roblox 1'), findsOneWidget);
    expect(tester.widget<TextButton>(find.widgetWithText(TextButton, 'Coming soon')).onPressed, isNull);
  });

  testWidgets('Owner can switch from current mode to live and back without stopping', (tester) async {
    await _phone(tester);
    final mode = ValueNotifier(const LiveState());
    addTearDown(mode.dispose);
    await tester.pumpWidget(_app(
      updates: mode,
      change: (enabled) => mode.value = enabled ? _active : const LiveState(),
    ));
    expect(find.byType(Texture), findsNothing);
    for (final label in ['Live Dashboard', 'Floating windows']) {
      await tester.tap(find.text('Change'));
      await tester.pumpAndSettle();
      await tester.tap(find.widgetWithText(ListTile, label));
      await tester.pumpAndSettle();
      expect(find.text('STOP REJOINER'), findsOneWidget);
      expect(find.byType(Texture), label == 'Live Dashboard' ? findsNWidgets(2) : findsNothing);
    }
  });

  testWidgets('Only eligible clones can update, after owner confirmation, without launching a window', (tester) async {
    await _phone(tester);
    final updates = <List<String>>[];
    final mode = LiveState.fromMap({
      'enabled': true,
      'feeds': {
        _one: {'message': 'Needs live update', 'needsUpdate': true},
        _two: {'message': 'Different clone signature', 'blocked': true},
      },
    });
    await tester.pumpWidget(_app(
      live: mode,
      upgrade: updates.add,
      launch: (_) => fail('Blocked clone should not launch'),
    ));
    await tester.tap(find.text('Roblox 1'));
    await tester.tap(find.text('Roblox 2'));
    final button = find.text('Update 1 clone for live view');
    await tester.tap(button);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Cancel'));
    await tester.pumpAndSettle();
    expect(updates, isEmpty);
    await tester.tap(button);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Update in place'));
    await tester.pumpAndSettle();
    expect(updates, [[_one]]);
    await tester.pumpWidget(_app(owner: false, live: mode, upgrade: updates.add));
    await tester.pumpAndSettle();
    expect(button, findsNothing);
    expect(find.text('Coming soon'), findsOneWidget);
  });

  testWidgets('Inactive tiles launch while stopped and pending displays cannot be started twice', (tester) async {
    await _phone(tester);
    final launched = <String>[];
    await tester.pumpWidget(_app(
      running: false,
      live: const LiveState(enabled: true, feeds: {
        _two: LiveFeed(textureId: 8),
      }),
      launch: launched.add,
    ));
    expect(find.text('Launch'), findsOneWidget);
    expect(find.byType(Texture), findsNothing);
    await tester.tap(find.text('Roblox 1'));
    await tester.tap(find.text('Roblox 2'));
    expect(launched, [_one]);
  });

  testWidgets('Expansion reuses the texture, excludes letterboxing, and Back returns to grid', (tester) async {
    await _phone(tester);
    final events = <(String, String, int, double, double)>[];
    await tester.pumpWidget(_app(
      live: _active,
      launch: (_) => fail('A live tile must not relaunch'),
      touch: (pkg, action, pointer, x, y) => events.add((pkg, action, pointer, x, y)),
    ));
    final thumbnail = tester.getRect(_texture(7));
    await tester.tapAt(thumbnail.center);
    await tester.pumpAndSettle();
    final game = tester.getRect(_texture(7));
    expect(game.width, greaterThan(thumbnail.width));
    expect(game.width / game.height, closeTo(16 / 9, .001));
    await tester.tapAt(game.topCenter - const Offset(0, 16));
    expect(events, isEmpty);
    final first = await tester.startGesture(game.topLeft + Offset(game.width * .25, game.height * .75));
    final second = await tester.startGesture(game.center);
    await first.moveTo(game.center);
    await first.up();
    await second.up();
    expect(events.map((e) => e.$2), ['down', 'down', 'move', 'up', 'up']);
    expect(events.first.$1, _one);
    expect(events[0].$3, isNot(events[1].$3));
    expect(events.first.$4, closeTo(.25, .001));
    expect(events.first.$5, closeTo(.75, .001));
    await tester.tap(find.byTooltip('Rotate view'));
    await tester.pumpAndSettle();
    final rotated = tester.getRect(find.ancestor(of: _texture(7), matching: find.byType(RotatedBox)));
    expect(rotated.height, greaterThan(game.width));
    await tester.tapAt(rotated.topLeft + Offset(rotated.width * .25, rotated.height * .75));
    expect(events.last.$4, closeTo(.75, .001));
    expect(events.last.$5, closeTo(.75, .001));
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(tester.getRect(_texture(7)), thumbnail);
    expect(_texture(9), findsOneWidget);
    expect(find.byTooltip('Back to dashboard'), findsNothing);
  });

  testWidgets('Expanded view tracks display changes and closes if owner access is lost', (tester) async {
    await _phone(tester);
    final mode = ValueNotifier(_active);
    addTearDown(mode.dispose);
    final actions = <String>[];
    await tester.pumpWidget(_app(
      updates: mode,
      touch: (pkg, action, pointer, x, y) => actions.add(action),
    ));
    await tester.tapAt(tester.getCenter(_texture(7)));
    await tester.pumpAndSettle();
    final drag = await tester.startGesture(tester.getCenter(_texture(7)));
    mode.value = const LiveState(enabled: true, feeds: {
      _one: LiveFeed(textureId: 21, ready: true, width: 360, height: 640),
    });
    await tester.pumpAndSettle();
    expect(actions, ['down', 'cancel']);
    await drag.up();
    expect(_texture(7), findsNothing);
    final size = tester.getSize(_texture(21));
    expect(size.width / size.height, closeTo(9 / 16, .001));
    await tester.pumpWidget(_app(owner: false, updates: mode));
    await tester.pumpAndSettle();
    expect(find.byType(Texture), findsNothing);
    expect(find.byTooltip('Back to dashboard'), findsNothing);
    expect(find.text('Coming soon'), findsOneWidget);
  });
}
