import 'dart:ui' show Offset;

import 'package:delta_cloner/services/live_bridge.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('only the latest ready Live frame can request a tap', () async {
    const channel = MethodChannel('com.roblox.cloner/live');
    const pkg = 'normal.slot';
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final events = <MethodCall>[];
    var texture = 7;
    var ready = true;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'state') {
        return {
          'enabled': true,
          'feeds': {
            pkg: {
              'textureId': texture, 'ready': ready, 'textureTurns': 3,
              'width': 640, 'height': 360,
            },
          },
        };
      }
      events.add(call);
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    final live = LiveBridge();
    addTearDown(live.dispose);
    await live.setOwner(true);
    final first = live.value.feeds[pkg]!;
    const point = Offset(.2, .8);
    await live.autoTap(pkg, first, point, false);
    expect(events.single.method, 'autoTap');
    expect(events.single.arguments, {
      'pkg': pkg, 'textureId': 7, 'textureTurns': 3, 'width': 640, 'height': 360,
      'x': .2, 'y': .8, 'expanded': false,
    });
    await live.autoTap(pkg, first, const Offset(-.1, .5), false);
    await live.autoTap(pkg, first, const Offset(double.nan, .5), false);
    await live.autoTap('other.slot', first, point, true);
    texture++;
    await live.setOwner(true);
    await live.autoTap(pkg, first, point, true);
    ready = false;
    await live.setOwner(true);
    await live.autoTap(pkg, live.value.feeds[pkg]!, point, true);
    await live.setOwner(false);
    await live.autoTap(pkg, first, point, false);
    expect(events, hasLength(1));
  });
}
