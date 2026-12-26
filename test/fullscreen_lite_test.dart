import 'package:delta_cloner/theme/cyber_theme.dart';
import 'package:delta_cloner/widgets/fullscreen_lite.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

const _engine = MethodChannel('com.roblox.cloner/engine');

Map<String, dynamic> _result(String status, {bool ok = true, int seconds = 0, String message = ''}) => {
      'ok': ok,
      'status': status,
      'original': '720 × 1280',
      'target': '540 × 960',
      'remainingSeconds': seconds,
      'message': message,
    };

Future<List<String>> _open(
  WidgetTester tester,
  List<Map<String, dynamic>> responses, {
  bool expanded = false,
  Size size = const Size(375, 760),
}) async {
  final messenger = tester.binding.defaultBinaryMessenger;
  final actions = <String>[];
  messenger.setMockMethodCallHandler(_engine, (call) async {
    expect(call.method, 'fullscreenLite');
    actions.add(call.arguments['action'] as String);
    return responses.removeAt(0);
  });
  addTearDown(() => messenger.setMockMethodCallHandler(_engine, null));
  await tester.binding.setSurfaceSize(size);
  addTearDown(() => tester.binding.setSurfaceSize(null));
  await tester.pumpWidget(MaterialApp(
    theme: buildCyberTheme(),
    home: Scaffold(
      appBar: expanded ? null : AppBar(actions: const [FullscreenLiteButton()]),
      body: expanded ? const FullscreenLiteButton.expanded() : null,
    ),
  ));
  expect(actions, isEmpty);
  await tester.tap(expanded ? find.text('Fullscreen Lite') : find.byTooltip('Fullscreen Lite'));
  await tester.pumpAndSettle();
  expect(actions, ['state']);
  return actions;
}

Future<void> _tap(WidgetTester tester, String label) async {
  await tester.tap(find.text(label));
  await tester.pumpAndSettle();
}

void main() {
  testWidgets('Preview is opt-in and only Keep confirms the change', (tester) async {
    final actions = await _open(tester, [
      _result('off'),
      _result('preview', seconds: 25),
      _result('active'),
      _result('off'),
    ], size: const Size(320, 480));
    expect(find.textContaining('whole phone'), findsOneWidget);
    expect(find.textContaining('25 seconds'), findsOneWidget);
    expect(find.text('720 × 1280 → 540 × 960'), findsOneWidget);
    expect(find.text('Keep'), findsNothing);
    await _tap(tester, 'Preview');
    expect(find.text('Restoring in 25s'), findsOneWidget);
    await tester.pump(const Duration(seconds: 1));
    expect(find.text('Restoring in 24s'), findsOneWidget);
    expect(actions, ['state', 'preview']);
    await _tap(tester, 'Keep');
    expect(find.textContaining('is active'), findsOneWidget);
    await _tap(tester, 'Restore');
    expect(find.text('Preview'), findsOneWidget);
    expect(actions, ['state', 'preview', 'confirm', 'restore']);
  });

  testWidgets('An expired preview queries native state without confirming or changing the screen', (tester) async {
    final actions = await _open(tester, [_result('preview', seconds: 3), _result('off')]);
    await tester.pump(const Duration(seconds: 3));
    await tester.pumpAndSettle();
    expect(actions, ['state', 'state']);
    expect(find.text('Keep'), findsNothing);
    expect(find.text('Preview'), findsOneWidget);
  });

  testWidgets('A preview can be restored immediately in landscape', (tester) async {
    final actions = await _open(tester, [
      _result('preview', seconds: 21),
      _result('off'),
    ], size: const Size(568, 320));
    await _tap(tester, 'Restore now');
    await tester.pump(const Duration(seconds: 30));
    expect(actions, ['state', 'restore']);
  });

  testWidgets('Closing the dialog during preview stops all channel calls', (tester) async {
    final actions = await _open(tester, [_result('preview', seconds: 5)]);
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byType(AlertDialog), findsNothing);
    await tester.pump(const Duration(seconds: 30));
    expect(actions, ['state']);
  });

  testWidgets('Configure opens the existing active profile and allows retry after a failed restore', (tester) async {
    final actions = await _open(tester, [
      _result('active'),
      _result('active', ok: false, message: 'Display restore failed.'),
      _result('off'),
    ], expanded: true);
    expect(find.textContaining('is active'), findsOneWidget);
    await _tap(tester, 'Restore');
    expect(find.text('Display restore failed.'), findsOneWidget);
    expect(find.text('Preview'), findsNothing);
    await _tap(tester, 'Restore');
    expect(find.text('Preview'), findsOneWidget);
    expect(actions, ['state', 'restore', 'restore']);
  });

  testWidgets('An external display change permits forgetting the saved profile only', (tester) async {
    final actions = await _open(tester, [
      _result('changed', message: 'New resolution detected.'),
      _result('off'),
    ]);
    expect(find.text('New resolution detected.'), findsOneWidget);
    expect(find.text('Restore'), findsNothing);
    expect(find.text('Preview'), findsNothing);
    await _tap(tester, 'Forget profile');
    expect(actions, ['state', 'forget']);
  });

  testWidgets('Unavailable displays the native reason and offers no change', (tester) async {
    final actions = await _open(tester, [_result('unavailable', ok: false, message: 'Requires root.')]);
    expect(find.text('Requires root.'), findsOneWidget);
    expect(find.text('Preview'), findsNothing);
    expect(find.text('Keep'), findsNothing);
    await _tap(tester, 'Close');
    expect(actions, ['state']);
  });
}
