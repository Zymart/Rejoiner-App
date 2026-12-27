import 'dart:async';

import 'package:delta_cloner/models/clone_models.dart';
import 'package:delta_cloner/models/live_state.dart';
import 'package:delta_cloner/theme/cyber_theme.dart';
import 'package:delta_cloner/widgets/live_auto_click.dart';
import 'package:delta_cloner/widgets/live_dashboard.dart';
import 'package:delta_cloner/widgets/rejoiner_tab.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart' show SystemChannels;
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

const _portrait = ['DeviceOrientation.portraitUp'];
const _landscape = ['DeviceOrientation.landscapeLeft', 'DeviceOrientation.landscapeRight'];

List<List<String>> _orientationRequests(WidgetTester tester) {
  final requests = <List<String>>[];
  final messenger = tester.binding.defaultBinaryMessenger;
  messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
    if (call.method == 'SystemChrome.setPreferredOrientations') {
      requests.add(List<String>.from(call.arguments as List));
    }
    return null;
  });
  addTearDown(() => messenger.setMockMethodCallHandler(SystemChannels.platform, null));
  return requests;
}

Widget _app({
  bool owner = true,
  bool running = true,
  LiveState live = const LiveState(),
  ValueNotifier<LiveState>? updates,
  ValueChanged<bool>? change,
  ValueChanged<List<String>>? upgrade,
  ValueChanged<List<String>>? stopAll,
  ValueChanged<String>? launch,
  LiveTouch? touch,
  LiveAutoClickController? tools,
  LiveAutoTap? autoTap,
  ValueChanged<bool>? webPreview,
  LiveResize? resize,
  LiveSendText? sendText,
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
            {'pkg': _one, 'label': 'Roblox 1', 'slotNumber': 1, 'isNormalClone': true},
            {'pkg': _two, 'label': 'Roblox 2', 'slotNumber': 2},
          ],
        }),
        busy: false,
        onModeChanged: change,
        onUpgrade: upgrade,
        onStopAllLive: stopAll,
        onLaunchLive: launch,
        onLiveTouch: touch,
        autoClick: tools,
        onAutoTap: autoTap,
        onWebPreview: webPreview,
        onResizeLive: resize,
        onSendTextLive: sendText,
        onTogglePause: () => fail('Unexpected pause'),
        onToggleRejoiner: () => fail('Unexpected start or stop'),
      ),
    ),
  );
}

Finder _texture(int id) => find.byWidgetPredicate((w) => w is Texture && w.textureId == id);

Future<void> _openEditor(WidgetTester tester, LiveSendText sendText) async {
  await _phone(tester);
  await tester.pumpWidget(_app(live: _active, sendText: sendText));
  await tester.tapAt(tester.getCenter(_texture(7)));
  await tester.pumpAndSettle();
  await tester.tap(find.byTooltip('Show keyboard'));
  await tester.pumpAndSettle();
  await tester.enterText(find.byType(TextField), 'Draft 42');
  await tester.pump();
}

void main() {
  testWidgets('Web preview is opt-in and reflects confirmed sharing state', (tester) async {
    await _phone(tester);
    final toggles = <bool>[];
    final state = ValueNotifier(_active);
    addTearDown(state.dispose);
    await tester.pumpWidget(_app(updates: state, webPreview: toggles.add));
    expect(tester.widget<Switch>(find.byType(Switch).first).value, isFalse);
    await tester.tap(find.text('Web preview'));
    await tester.pumpAndSettle();
    expect(toggles, [true]);
    state.value = LiveState.fromMap({'enabled': true, 'webPreview': true});
    await tester.pumpAndSettle();
    expect(find.textContaining('Sharing active clones'), findsOneWidget);
    await tester.tap(find.text('Web preview'));
    await tester.pumpAndSettle();
    expect(toggles, [true, false]);
    expect(LiveState.fromMap({'enabled': false, 'webPreview': true}).webPreview, isFalse);
  });

  testWidgets('Tools selects only Normal clones and the marker never expands a card', (tester) async {
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await _phone(tester);
    final tools = LiveAutoClickController();
    addTearDown(tools.dispose);
    final taps = <(String, Offset, bool)>[];
    final manual = <String>[];
    await tester.pumpWidget(_app(
      running: false,
      live: _active,
      tools: tools,
      autoTap: (pkg, feed, point, expanded) => taps.add((pkg, point, expanded)),
      touch: (_, action, pointer, x, y) => manual.add(action),
    ));
    expect(tester.getCenter(find.text('Tools')).dy,
        greaterThan(tester.getCenter(find.text('START REJOINER')).dy));
    await tester.tap(find.text('Tools'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('All'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Place paused'));
    await tester.pumpAndSettle();
    expect(tools.selected(_one), isTrue);
    expect(tools.selected(_two), isFalse);

    final preview = tester.getRect(_texture(7));
    await tester.tapAt(preview.center);
    await tester.pump();
    expect(find.byTooltip('Back to dashboard'), findsNothing);
    await tester.pump(const Duration(seconds: 1));
    expect(taps, [(_one, const Offset(.5, .5), false)]);
    await tester.dragFrom(preview.center, Offset(preview.width * .2, 0));
    await tester.pump();
    final point = tools.positionOf(_one)!;
    expect(point.dx, closeTo(.7, .001));
    expect(find.byTooltip('Back to dashboard'), findsNothing);
    await tester.tap(find.text('Roblox 1'));
    await tester.binding.setSurfaceSize(const Size(820, 390));
    await tester.pumpAndSettle();
    final game = tester.getRect(_texture(7));
    expect(game.width, greaterThan(600));
    taps.clear();
    await tester.pump(const Duration(seconds: 1));
    expect(taps, [(_one, point, true)]);
    final finger = await tester.startGesture(game.center);
    await tester.pump(const Duration(seconds: 1));
    expect(taps.length, 1);
    await finger.up();
    await tester.tapAt(game.topLeft + Offset(game.width * point.dx, game.height * point.dy));
    await tester.pump();
    expect(manual, ['down', 'up']);
    expect(tools.running(_one), isFalse);
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byTooltip('Back to dashboard'), findsNothing);
  });

  testWidgets('Live keeps a full frame while the lobby rotates, resizes and disappears', (tester) async {
    await _phone(tester);
    final requests = _orientationRequests(tester);
    final mode = ValueNotifier(const LiveState(enabled: true, feeds: {
      _one: LiveFeed(textureId: 7, ready: true, width: 1080, height: 1920),
    }));
    addTearDown(mode.dispose);
    await tester.pumpWidget(_app(updates: mode));
    await tester.tap(find.text('Roblox 1'));
    await tester.pumpAndSettle();
    expect(requests, [_portrait]);
    for (final (id, width, height) in [(7, 1920, 1080), (10, 512, 288), (11, 640, 360)]) {
      mode.value = LiveState(enabled: true, feeds: {
        _one: LiveFeed(textureId: id, ready: true, width: width, height: height, textureTurns: 3),
      });
      await tester.pump();
      await tester.binding.setSurfaceSize(const Size(820, 390));
      await tester.pumpAndSettle();
      final frame = tester.getSize(find.byWidgetPredicate((w) => w is RotatedBox && w.child is Texture));
      expect(frame.height, closeTo(350, .01));
      expect(frame.aspectRatio, closeTo(16 / 9, .001));
      expect(requests, [_portrait, _landscape]);
    }
    mode.value = const LiveState(enabled: true);
    await tester.pumpAndSettle();
    expect(find.byTooltip('Back to dashboard'), findsNothing);
    expect(requests, [_portrait, _landscape, _portrait]);
  });

  testWidgets('All licensed users see Live Dashboard with no Floating mode switcher', (tester) async {
    await _phone(tester);
    await tester.pumpWidget(_app(
      owner: false,
      live: _active,
    ));
    expect(find.text('Change'), findsNothing);
    expect(find.text('Coming soon'), findsNothing);
    expect(find.text('Floating windows'), findsNothing);
    expect(find.byType(Texture), findsNWidgets(2));
    expect(find.text('Live Dashboard'), findsOneWidget);
    expect(find.text('Full Live • Up to 9 instances'), findsOneWidget);
  });

  testWidgets('Live Dashboard stays active for both clients and owners', (tester) async {
    await _phone(tester);
    final mode = ValueNotifier(_active);
    addTearDown(mode.dispose);
    await tester.pumpWidget(_app(
      owner: false,
      updates: mode,
    ));
    expect(find.text('STOP REJOINER'), findsOneWidget);
    expect(find.byType(Texture), findsNWidgets(2));
    expect(find.text('Change'), findsNothing);
  });

  testWidgets('Eligible clones can update in-place after confirmation for all users', (tester) async {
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
      owner: false,
      live: mode,
      upgrade: updates.add,
      launch: (_) => fail('Blocked clone should not launch'),
    ));
    await tester.tap(find.text('Roblox 1'));
    await tester.tap(find.text('Roblox 2'));
    final button = find.text('Update 1 old clone (remove floating)');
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
    expect(find.text('Coming soon'), findsNothing);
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

  testWidgets('Expanded view tracks display changes and remains available to non-owners', (tester) async {
    await _phone(tester);
    final mode = ValueNotifier(_active);
    addTearDown(mode.dispose);
    final actions = <String>[];
    await tester.pumpWidget(_app(
      owner: false,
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
    expect(find.text('Coming soon'), findsNothing);
  });

  testWidgets('Live follows the foreground game both ways and keeps touches upright', (tester) async {
    await _phone(tester);
    final requests = _orientationRequests(tester);
    const lobby = LiveState(enabled: true, feeds: {
      _one: LiveFeed(textureId: 7, ready: true),
      _two: LiveFeed(textureId: 9, ready: true, width: 640, height: 360, textureTurns: 1),
    });
    LiveState game(int turns) => LiveState(enabled: true, feeds: {
      _one: LiveFeed.fromMap({
        'textureId': 7, 'ready': true, 'width': 640, 'height': 360, 'textureTurns': turns,
      }),
    });
    final mode = ValueNotifier(lobby);
    addTearDown(mode.dispose);
    final touches = <(String, Offset)>[];
    await tester.pumpWidget(_app(
      updates: mode,
      touch: (pkg, action, pointer, x, y) => touches.add((action, Offset(x, y))),
    ));
    final corrected = find.byWidgetPredicate((w) => w is RotatedBox && w.child is Texture);
    expect(tester.widget<RotatedBox>(corrected).quarterTurns, 1);
    expect(requests, [_portrait]);
    await tester.tapAt(tester.getCenter(_texture(7)));
    await tester.pumpAndSettle();
    expect(requests, [_portrait]);
    await tester.tap(find.byTooltip('Rotate view'));
    await tester.pumpAndSettle();
    mode.value = game(3);
    await tester.binding.setSurfaceSize(const Size(820, 390));
    await tester.pumpAndSettle();
    expect(requests, [_portrait, _landscape]);
    expect(find.byTooltip('Reset view'), findsNothing);
    expect(tester.widget<RotatedBox>(corrected).quarterTurns, 3);
    final screen = tester.getRect(corrected);
    expect(screen.width / screen.height, closeTo(16 / 9, .001));
    final drag = await tester.startGesture(screen.topLeft + Offset(screen.width * .25, screen.height * .75));
    expect(touches.single.$2.dx, closeTo(.25, .001));
    expect(touches.single.$2.dy, closeTo(.75, .001));
    mode.value = game(1);
    await tester.pumpAndSettle();
    await drag.up();
    expect(touches.map((e) => e.$1), ['down', 'cancel']);
    expect(tester.widget<RotatedBox>(corrected).quarterTurns, 1);
    mode.value = lobby;
    await tester.pumpAndSettle();
    expect(requests, [_portrait, _landscape, _portrait]);
    expect(corrected, findsNothing);
    expect(tester.getSize(_texture(7)).aspectRatio, closeTo(9 / 16, .001));
  });

  testWidgets('Live ignores temporary Eco and startup dimensions and restores portrait on Back', (tester) async {
    await _phone(tester);
    final requests = _orientationRequests(tester);
    final mode = ValueNotifier(const LiveState(enabled: true, feeds: {
      _one: LiveFeed(textureId: 7, ready: true, width: 320, height: 180, isEco: true),
    }));
    addTearDown(mode.dispose);
    await tester.pumpWidget(_app(updates: mode));
    expect(_texture(7), findsOneWidget);
    expect(find.text('ECO · 320×180'), findsOneWidget);
    await tester.tap(find.text('Roblox 1'));
    await tester.pumpAndSettle();
    mode.value = const LiveState(enabled: true, feeds: {_one: LiveFeed(textureId: 7)});
    await tester.pumpAndSettle();
    expect(requests, [_portrait]);
    mode.value = _active;
    await tester.pumpAndSettle();
    expect(requests, [_portrait, _landscape]);
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(requests, [_portrait, _landscape, _portrait]);
  });

  testWidgets('Landscape quality cycles through LITE, FAST, SD and HD', (tester) async {
    await _phone(tester);
    LiveState game(int width, int height) => LiveState(enabled: true, feeds: {
      _one: LiveFeed(textureId: 7, ready: true, width: width, height: height, textureTurns: 3),
    });
    final mode = ValueNotifier(game(768, 432));
    addTearDown(mode.dispose);
    final sizes = <(String, int, int, int)>[];
    await tester.pumpWidget(_app(
      updates: mode,
      resize: (pkg, w, h, dpi) => sizes.add((pkg, w, h, dpi)),
    ));
    await tester.tap(find.text('Roblox 1'));
    await tester.binding.setSurfaceSize(const Size(820, 390));
    await tester.pumpAndSettle();
    for (final (label, width, height, dpi) in [
      ('LITE', 896, 504, 160),
      ('FAST', 960, 540, 180),
      ('SD', 1280, 720, 220),
      ('HD', 768, 432, 144),
    ]) {
      await tester.tap(find.text(label));
      expect(sizes.last, (_one, width, height, dpi));
      mode.value = game(width, height);
      await tester.pumpAndSettle();
    }
    expect(find.text('LITE'), findsOneWidget);
  });

  testWidgets('Stop All cancels queued restarts before a texture exists', (tester) async {
    await _phone(tester);
    final stopped = <List<String>>[];
    await tester.pumpWidget(_app(
      live: LiveState(enabled: true, feeds: {
        _one: LiveFeed.fromMap({'restarting': true, 'message': 'Restarting…'}),
      }),
      stopAll: stopped.add,
      launch: (_) => fail('A queued restart must not start twice'),
    ));
    await tester.tap(find.text('Roblox 1'));
    await tester.tap(find.byTooltip('Live instance controls'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Stop All'));
    await tester.pumpAndSettle();
    expect(stopped, [[_one]]);
  });

  testWidgets('The display lock button can resume following Roblox', (tester) async {
    await _phone(tester);
    final sizes = <(String, int, int, int)>[];
    await tester.pumpWidget(_app(
      live: LiveState(enabled: true, feeds: {
        _one: LiveFeed.fromMap({'textureId': 7, 'ready': true, 'orientationLocked': true}),
      }),
      resize: (pkg, w, h, dpi) => sizes.add((pkg, w, h, dpi)),
    ));
    await tester.tapAt(tester.getCenter(_texture(7)));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Follow Roblox orientation'));
    await tester.pumpAndSettle();
    expect(sizes, [(_one, 0, 0, 0)]);
  });

  testWidgets('Landscape top row receives jittery taps below both toolbar sizes', (tester) async {
    await _phone(tester);
    final events = <(String, Offset)>[];
    await tester.pumpWidget(_app(
      live: _active,
      touch: (pkg, action, pointer, x, y) => events.add((action, Offset(x, y))),
    ));
    await tester.tapAt(tester.getCenter(_texture(7)));
    await tester.binding.setSurfaceSize(const Size(820, 390));
    await tester.pumpAndSettle();

    for (final tooltip in ['Hide top bar', 'Show controls']) {
      final control = find.byTooltip(tooltip);
      final game = tester.getRect(_texture(7));
      expect(tester.getRect(control).bottom, lessThanOrEqualTo(game.top));
      final finger = await tester.startGesture(game.topCenter + const Offset(0, 1));
      await finger.moveBy(const Offset(2, 1));
      await finger.up();
      expect(events.map((e) => e.$1), ['down', 'up']);
      expect(events.first.$2.dx, closeTo(.5, .001));
      expect(events.first.$2.dy, closeTo(1 / game.height, .001));
      expect(events.last.$2, events.first.$2);
      events.clear();
      await tester.tap(control);
      await tester.pumpAndSettle();
      expect(events, isEmpty);
    }
  });

  testWidgets('Rejected typing preserves the draft until a successful retry', (tester) async {
    final sent = <(String, String, bool)>[];
    await _openEditor(tester, (pkg, text, {bool enter = false}) async {
      sent.add((pkg, text, enter));
      return sent.length == 1 ? 'unavailable' : 'ok';
    });
    final field = find.byType(TextField);
    await tester.tap(find.text('Send'));
    await tester.pumpAndSettle();
    expect(tester.widget<TextField>(field).controller!.text, 'Draft 42');
    expect(find.textContaining('try Send again'), findsOneWidget);
    await tester.tap(find.text('Send'));
    await tester.pumpAndSettle();
    expect(sent, [(_one, 'Draft 42', false), (_one, 'Draft 42', false)]);
    expect(field, findsNothing);
    await tester.tap(find.byTooltip('Show keyboard'));
    await tester.pumpAndSettle();
    expect(tester.widget<TextField>(field).controller!.text, isEmpty);
    expect(find.textContaining('try Send again'), findsNothing);
  });

  testWidgets('Collapsing before the next frame cancels queued typing', (tester) async {
    final sent = <String>[];
    await _openEditor(tester, (pkg, text, {bool enter = false}) async {
      sent.add(text);
      return 'ok';
    });
    await tester.tap(find.text('Send'));
    // Do not pump between taps. The editor hands off text at the end of the frame.
    await tester.tap(find.byTooltip('Back to dashboard'));
    await tester.pumpAndSettle();
    expect(sent, isEmpty);
    expect(find.byType(TextField), findsNothing);
    expect(_texture(9), findsOneWidget);
  });

  testWidgets('Repeated Send taps cannot duplicate a pending request', (tester) async {
    final pending = Completer<String>();
    final sent = <String>[];
    await _openEditor(tester, (pkg, text, {bool enter = false}) {
      sent.add(text);
      return pending.future;
    });
    await tester.tap(find.text('Send'));
    await tester.tap(find.text('Send'));
    await tester.pumpAndSettle();
    expect(sent, ['Draft 42']);
    expect(tester.widget<TextField>(find.byType(TextField)).readOnly, isTrue);
    expect(tester.widget<FilledButton>(find.widgetWithText(FilledButton, 'Send')).onPressed, isNull);
    pending.complete('ok');
    await tester.pumpAndSettle();
    expect(find.byType(TextField), findsNothing);
    expect(sent, ['Draft 42']);
  });

  testWidgets('Live tiles display loading grace and online RAM telemetry', (tester) async {
    await _phone(tester);
    await tester.pumpWidget(MaterialApp(
      theme: buildCyberTheme(),
      home: Scaffold(
        body: RejoinerTab(
          isOwner: true,
          live: _active,
          status: RejoinerStatusInfo.fromMap({
            'running': true,
            'clones': [
              {
                'pkg': _one,
                'label': 'Roblox 1',
                'slotNumber': 1,
                'state': 'STARTING',
                'detail': 'Loading (295s grace) • 640MB',
                'targetGame': 'Anime Adventures',
              },
              {
                'pkg': _two,
                'label': 'Roblox 2',
                'slotNumber': 2,
                'state': 'RUNNING',
                'detail': '48ms • 820MB RAM',
                'targetGame': 'Anime Adventures',
              },
            ],
          }),
          busy: false,
          onTogglePause: () {},
          onToggleRejoiner: () {},
        ),
      ),
    ));
    expect(find.text('STARTING · Loading (295s grace) • 640MB'), findsOneWidget);
    expect(find.text('ONLINE · 48ms • 820MB RAM'), findsOneWidget);
  });
}
