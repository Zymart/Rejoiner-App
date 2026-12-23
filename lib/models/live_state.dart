class LiveFeed {
  final int textureId;
  final int width;
  final int height;
  final bool ready;
  final String message;

  const LiveFeed({
    this.textureId = -1,
    this.width = 640,
    this.height = 360,
    this.ready = false,
    this.message = '',
  });

  factory LiveFeed.fromMap(Map data) => LiveFeed(
        textureId: (data['textureId'] as num?)?.toInt() ?? -1,
        width: (data['width'] as num?)?.toInt() ?? 640,
        height: (data['height'] as num?)?.toInt() ?? 360,
        ready: data['ready'] == true,
        message: data['message']?.toString() ?? '',
      );
}

class LiveState {
  final bool enabled;
  final String message;
  final Map<String, LiveFeed> feeds;

  const LiveState({this.enabled = false, this.message = '', this.feeds = const {}});

  factory LiveState.fromMap(Map data) {
    final incoming = data['feeds'];
    final active = data['enabled'] == true;
    return LiveState(
      enabled: active,
      message: data['message']?.toString() ?? '',
      feeds: {
        if (active && incoming is Map)
          for (final entry in incoming.entries)
            if (entry.key is String && entry.value is Map)
              entry.key as String: LiveFeed.fromMap(entry.value as Map),
      },
    );
  }
}
