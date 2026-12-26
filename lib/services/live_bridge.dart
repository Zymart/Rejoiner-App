import 'dart:ui' show Offset;

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import '../models/live_state.dart';

/// Texture ownership stays in Android, including when no dashboard card is visible.
class LiveBridge extends ValueNotifier<LiveState> {
  static const _channel = MethodChannel('com.roblox.cloner/live');
  bool _owner = false;
  bool _closed = false;

  LiveBridge() : super(const LiveState()) {
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'state' && call.arguments is Map && _owner && !_closed) {
        value = LiveState.fromMap(call.arguments as Map);
      }
    });
  }

  Future<void> setOwner(bool owner) async {
    if (_closed) return;
    _owner = owner;
    if (!owner) {
      value = const LiveState();
      return;
    }
    try {
      await _request('state');
    } on PlatformException {
      if (!_closed) value = const LiveState();
    } on MissingPluginException {
      if (!_closed) value = const LiveState();
    }
  }

  Future<void> _request(String method, [bool? enabled]) async {
    final data = await _channel.invokeMapMethod<dynamic, dynamic>(
      method, enabled == null ? null : {'enabled': enabled},
    );
    if (_owner && !_closed && data != null) value = LiveState.fromMap(data);
  }

  Future<void> change(bool enabled) async {
    if (_owner && !_closed) await _request('mode', enabled);
  }

  Future<bool> setWebPreview(bool enabled) async {
    if (_closed || !_owner || !value.enabled) return false;
    await _request('webPreview', enabled);
    return value.webPreview;
  }

  Future<void> upgrade(List<String> packages) async {
    if (_closed || !_owner || !value.enabled || value.updating || packages.isEmpty) return;
    await _channel.invokeMethod<void>('upgrade', {'packages': packages});
  }

  Future<void> refresh() async {
    if (_closed || !_owner || !value.enabled || value.updating || value.scanning) return;
    try {
      await _channel.invokeMethod<void>('refresh');
    } on PlatformException {
      // Another activity may be replacing the engine.
    } on MissingPluginException {
      // The view is detaching.
    }
  }

  Future<void> touch(String pkg, String action, int pointer, double x, double y) async {
    if (_closed || !_owner || !value.enabled || value.feeds[pkg]?.ready != true) return;
    try {
      await _channel.invokeMethod<void>('touch', {
        'pkg': pkg, 'action': action, 'pointer': pointer, 'x': x, 'y': y,
      });
    } on PlatformException {
      // The clone may have disconnected while a gesture was in flight.
    } on MissingPluginException {
      // The view is detaching.
    }
  }

  Future<void> autoTap(String pkg, LiveFeed feed, Offset point, bool expanded) async {
    final state = value;
    if (_closed || !_owner || !state.enabled || state.updating ||
        state.feeds[pkg] != feed || !feed.ready || feed.textureId < 0 ||
        feed.blocked || feed.restarting || feed.needsUpdate || !point.isFinite ||
        point.dx < 0 || point.dx > 1 || point.dy < 0 || point.dy > 1) return;
    try {
      await _channel.invokeMethod<void>('autoTap', {
        'pkg': pkg, 'textureId': feed.textureId, 'textureTurns': feed.textureTurns,
        'width': feed.width, 'height': feed.height, 'expanded': expanded,
        'x': point.dx, 'y': point.dy,
      });
    } on PlatformException {
      // Never replay a missed tap on a replacement display.
    } on MissingPluginException {
      // The view is detaching.
    }
  }

  Future<void> restart(String pkg) async {
    if (_closed || !_owner || !value.enabled || pkg.isEmpty) return;
    await _channel.invokeMethod<void>('restart', {'pkg': pkg});
  }

  Future<void> stop(String pkg) async {
    if (_closed || !_owner || !value.enabled || pkg.isEmpty) return;
    await _channel.invokeMethod<void>('stop', {'pkg': pkg});
  }

  Future<void> restartAll(List<String> packages) async {
    if (_closed || !_owner || !value.enabled || packages.isEmpty) return;
    await _channel.invokeMethod<void>('restartAll', {'packages': packages});
  }

  Future<void> stopAll(List<String> packages) async {
    if (_closed || !_owner || !value.enabled || packages.isEmpty) return;
    await _channel.invokeMethod<void>('stopAll', {'packages': packages});
  }

  Future<void> setMuted(String pkg, bool muted) async {
    if (_closed || !_owner || !value.enabled || pkg.isEmpty) return;
    await _channel.invokeMethod<void>('mute', {'pkg': pkg, 'muted': muted});
  }

  Future<void> setMutedAll(List<String> packages, bool muted) async {
    if (_closed || !_owner || !value.enabled || packages.isEmpty) return;
    await _channel.invokeMethod<void>('muteAll', {'packages': packages, 'muted': muted});
  }

  Future<void> resize(String pkg, int width, int height, int dpi) async {
    if (_closed || !_owner || !value.enabled || pkg.isEmpty) return;
    await _channel.invokeMethod<void>('resize', {
      'pkg': pkg, 'width': width, 'height': height, 'dpi': dpi,
    });
  }

  Future<String> sendText(String pkg, String text, {bool enter = false}) async {
    if (_closed || !_owner || !value.enabled || value.feeds[pkg]?.ready != true) return 'unavailable';
    return await _channel.invokeMethod<String>('sendText', {
      'pkg': pkg, 'text': text, 'enter': enter,
    }) ?? 'unavailable';
  }

  Future<void> sendKey(String pkg, int keyCode) async {
    if (_closed || !_owner || !value.enabled || pkg.isEmpty) return;
    await _channel.invokeMethod<void>('sendKey', {
      'pkg': pkg, 'keyCode': keyCode,
    });
  }

  Future<void> setEcoMode(bool enabled) async {
    if (_closed || !_owner) return;
    try {
      final data = await _channel.invokeMapMethod<dynamic, dynamic>('eco', {'enabled': enabled});
      if (!_closed && data != null) value = LiveState.fromMap(data);
    } on PlatformException {
      // Ignore if engine is detaching.
    } on MissingPluginException {
      // Ignore if engine is detaching.
    }
  }

  Future<void> setFocus(String? pkg) async {
    if (_closed || !_owner) return;
    try {
      await _channel.invokeMethod<void>('focus', {'pkg': pkg ?? ''});
    } on PlatformException {
      // Ignore if engine is detaching.
    } on MissingPluginException {
      // Ignore if engine is detaching.
    }
  }

  @override
  void dispose() {
    _closed = true;
    _channel.setMethodCallHandler(null);
    super.dispose();
  }
}
