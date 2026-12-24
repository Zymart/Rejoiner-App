class LiveFeed {
  final int textureId;
  final int width;
  final int height;
  final bool ready;
  final bool blocked;
  final bool needsUpdate;
  final bool isEco;
  final String message;

  const LiveFeed({
    this.textureId = -1,
    this.width = 1080,
    this.height = 1920,
    this.ready = false,
    this.blocked = false,
    this.needsUpdate = false,
    this.isEco = false,
    this.message = '',
  });

  factory LiveFeed.fromMap(Map data) {
    final w = (data['width'] as num?)?.toInt() ?? 1080;
    final h = (data['height'] as num?)?.toInt() ?? 1920;
    return LiveFeed(
      textureId: (data['textureId'] as num?)?.toInt() ?? -1,
      width: w,
      height: h,
      ready: data['ready'] == true,
      blocked: data['blocked'] == true || data['needsUpdate'] == true,
      needsUpdate: data['needsUpdate'] == true,
      isEco: data['isEco'] == true || (w <= 360 && h <= 240),
      message: data['message']?.toString() ?? '',
    );
  }
}

class LiveState {
  final bool enabled;
  final bool updating;
  final bool scanning;
  final bool ecoMode;
  List<String> get pendingUpdates => [
    for (final entry in feeds.entries)
      if (entry.value.needsUpdate) entry.key,
  ];
  final String message;
  final Map<String, LiveFeed> feeds;
  final Set<String> muted;

  const LiveState({
    this.enabled = false,
    this.updating = false,
    this.scanning = false,
    this.ecoMode = false,
    this.message = '',
    this.feeds = const {},
    this.muted = const {},
  });

  factory LiveState.fromMap(Map data) {
    final incoming = data['feeds'];
    final active = data['enabled'] == true;
    final rawMuted = data['muted'];
    return LiveState(
      enabled: active,
      scanning: active && data['scanning'] == true,
      updating: active && data['updating'] == true,
      ecoMode: data['ecoMode'] == true,
      message: data['message']?.toString() ?? '',
      feeds: {
        if (active && incoming is Map)
          for (final entry in incoming.entries)
            if (entry.key is String && entry.value is Map)
              entry.key as String: LiveFeed.fromMap(entry.value as Map),
      },
      muted: {
        if (rawMuted is List)
          for (final item in rawMuted)
            if (item is String && item.isNotEmpty) item,
      },
    );
  }
}
