import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../theme/cyber_theme.dart';

class FullscreenLiteButton extends StatelessWidget {
  const FullscreenLiteButton({super.key}) : _expanded = false;
  const FullscreenLiteButton.expanded({super.key}) : _expanded = true;

  final bool _expanded;

  @override
  Widget build(BuildContext context) {
    void open() => showDialog<void>(
          context: context,
          builder: (_) => const _FullscreenLiteDialog(),
        );

    const icon = Icon(Icons.fit_screen_rounded, size: 22);
    if (!_expanded) {
      return IconButton(
        tooltip: 'Fullscreen Lite',
        icon: icon,
        color: CyberColors.cyan,
        onPressed: open,
      );
    }
    return SizedBox(
      width: double.infinity,
      child: OutlinedButton.icon(
        onPressed: open,
        icon: icon,
        label: const Text('Fullscreen Lite'),
        style: OutlinedButton.styleFrom(
          foregroundColor: CyberColors.cyan,
          side: BorderSide(color: CyberColors.cyan.withValues(alpha: 0.65)),
          minimumSize: const Size(48, 48),
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
        ),
      ),
    );
  }
}

class _FullscreenLiteDialog extends StatefulWidget {
  const _FullscreenLiteDialog();

  @override
  State<_FullscreenLiteDialog> createState() => _FullscreenLiteDialogState();
}

class _FullscreenLiteDialogState extends State<_FullscreenLiteDialog> with WidgetsBindingObserver {
  static const _engine = MethodChannel('com.roblox.cloner/engine');
  Timer? _countdown;
  Map<String, dynamic> _data = const {};
  int _seconds = 0;
  bool _busy = false;
  bool _closing = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _run('state');
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _run('state');
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _countdown?.cancel();
    super.dispose();
  }

  Future<void> _run(String action) async {
    if (!mounted || _closing || _busy) return;
    _countdown?.cancel();
    setState(() => _busy = true);
    Map<String, dynamic>? result;
    try {
      result = await _engine.invokeMapMethod<String, dynamic>('fullscreenLite', {'action': action});
    } on PlatformException catch (error) {
      result = {'ok': false, 'message': error.message};
    } on MissingPluginException {
      result = {'ok': false, 'message': 'This build does not support Fullscreen Lite.'};
    }
    if (!mounted || _closing) return;
    setState(() {
      _busy = false;
      _data = result ?? const {};
      _seconds = _data['remainingSeconds'] as int? ?? 0;
    });
    // Android owns rollback, including when this dialog or the app closes.
    // Only query the result at expiry. Never apply a choice on a timer.
    if (_data['status'] == 'preview') {
      final initial = _seconds;
      _countdown = Timer.periodic(const Duration(seconds: 1), (timer) {
        if (timer.tick >= initial) {
          timer.cancel();
          _run('state');
        } else {
          setState(() => _seconds = initial - timer.tick);
        }
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final status = _data['status'];
    final preview = status == 'preview';
    final original = _data['original'] as String? ?? '';
    final target = _data['target'] as String? ?? '';
    final message = (_data['message'] as String? ?? '').trim();
    final failed = !_busy && _data['ok'] != true;
    final description = switch (status) {
      'off' => 'Lower the resolution of your whole phone before opening Roblox or a clone. '
          'This affects apps outside Live too. FPS may stay the same.\n\n'
          'The preview resets after about 25 seconds. Tap Keep to use it until you tap Restore.',
      'preview' => 'Keep this resolution for your whole phone? You can restore the original here later.',
      'active' when failed => 'Your original display settings are still saved.',
      'active' => 'Fullscreen Lite is active on your whole phone. Tap Restore to return to your previous settings.',
      'changed' => 'Forget profile removes only the saved settings from ReLife. Your screen stays as it is.',
      _ => 'Fullscreen Lite is unavailable.',
    };
    final (label, action) = switch (status) {
      'off' => ('Preview', 'preview'),
      'preview' => ('Keep', 'confirm'),
      'active' => ('Restore', 'restore'),
      'changed' => ('Forget profile', 'forget'),
      _ => ('Retry', 'state'),
    };
    return PopScope<void>(
      onPopInvokedWithResult: (didPop, _) {
        if (didPop) {
          _closing = true;
          _countdown?.cancel();
        }
      },
      child: AlertDialog(
        scrollable: true,
        backgroundColor: CyberColors.surface,
        insetPadding: const EdgeInsets.all(16),
        shape: RoundedRectangleBorder(
          side: const BorderSide(color: CyberColors.border),
          borderRadius: BorderRadius.circular(20),
        ),
        titlePadding: const EdgeInsets.fromLTRB(20, 20, 20, 0),
        title: const Text('Fullscreen Lite', style: TextStyle(fontSize: 20, fontWeight: FontWeight.w700)),
        contentPadding: const EdgeInsets.fromLTRB(20, 12, 20, 16),
        content: SizedBox(
          width: 344,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisSize: MainAxisSize.min,
            children: [
              if (preview && !_busy) ...[
                Text(
                  'Restoring in ${_seconds}s',
                  style: const TextStyle(color: CyberColors.amber, fontWeight: FontWeight.w700),
                ),
                const SizedBox(height: 8),
              ],
              if (original.isNotEmpty && target.isNotEmpty && status != 'changed') ...[
                Text(
                  '$original → $target',
                  style: const TextStyle(color: CyberColors.cyan, fontSize: 16, fontWeight: FontWeight.w700),
                ),
                const SizedBox(height: 12),
              ],
              if (_data.isNotEmpty || !_busy)
                Text(description, style: const TextStyle(color: CyberColors.textPrimary, height: 1.4)),
              if (!_busy && (message.isNotEmpty || failed)) ...[
                const SizedBox(height: 8),
                Text(
                  message.isEmpty ? 'Could not complete this request. Please try again.' : message,
                  style: TextStyle(color: failed ? CyberColors.amber : CyberColors.textSecondary),
                ),
              ],
              if (_busy) ...[
                const SizedBox(height: 8),
                const LinearProgressIndicator(color: CyberColors.cyan),
              ],
            ],
          ),
        ),
        actionsPadding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
        actions: [
          TextButton(
            onPressed: preview
                ? (_busy ? null : () => _run('restore'))
                : () => Navigator.of(context).pop(),
            style: TextButton.styleFrom(foregroundColor: CyberColors.textPrimary),
            child: Text(preview ? 'Restore now' : 'Close'),
          ),
          if (_data.isNotEmpty || !_busy)
            FilledButton(
              onPressed: _busy || (preview && _seconds <= 0) ? null : () => _run(action),
              style: FilledButton.styleFrom(backgroundColor: CyberColors.cyan, foregroundColor: CyberColors.bg),
              child: Text(label),
            ),
        ],
      ),
    );
  }
}
