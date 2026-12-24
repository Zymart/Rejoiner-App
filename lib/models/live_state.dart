class LiveFeed {
  final int textureId;
  final int width;
  final int height;
  final bool ready;
  final bool blocked;
  final bool needsUpdate;
  final String message;

  const LiveFeed({
    this.textureId = -1,
    this.width = 640,
    this.height = 360,
    this.ready = false,
    this.blocked = false,
    this.needsUpdate = false,
    this.message = '',
  });

  factory LiveFeed.fromMap(Map data) => LiveFeed(
        textureId: (data['textureId'] as num?)?.toInt() ?? -1,
        width: (data['width'] as num?)?.toInt() ?? 640,
        height: (data['height'] as num?)?.toInt() ?? 360,
        ready: data['ready'] == true,
        blocked: data['blocked'] == true || data['needsUpdate'] == true,
        needsUpdate: data['needsUpdate'] == true,
        message: data['message']?.toString() ?? '',
      );
}

class LiveState {
  final bool enabled;
  final bool updating;
  final bool scanning;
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
