import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:delta_cloner/widgets/configure_tab.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:delta_cloner/models/clone_models.dart';
import 'package:delta_cloner/widgets/cyber_chrome.dart';
import 'package:delta_cloner/widgets/rejoiner_tab.dart';
import 'package:delta_cloner/widgets/setup_rejoiner_sheet.dart';
import 'package:delta_cloner/theme/cyber_theme.dart';

void main() {
  testWidgets('Step 3 accepts keys directly without separate dialogs or a file picker', (tester) async {
    await tester.binding.setSurfaceSize(const Size(390, 850));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    const channel = MethodChannel('com.roblox.cloner/engine');
    final messenger = tester.binding.defaultBinaryMessenger;
    final links = <Uri>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'openExternalUrl');
      links.add(Uri.parse(call.arguments['url'] as String));
      return true;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    Map<String, String>? edits;
    await tester.pumpWidget(MaterialApp(
      theme: buildCyberTheme(),
      home: Scaffold(body: ConfigureTab(
        initialConfig: const RejoinerConfig(savedScriptKeys: {'nousigi'}),
        driveSourceUrl: '',
        clones: const [],
        onSave: (_, __) async {},
        onSetupSaveAndStart: (cfg, keys) async {
          edits = keys;
          expect(cfg.selectedScript, 'buang');
          expect(cfg.scriptAutoExecute, isTrue);
          expect(cfg.toMap().toString(), isNot(contains('sample-')));
        },
        onTestWebhook: (_) async {},
        onApplyGrid: (_) async {},
        onGrantPermissions: () async {},
        onCheckUpdates: () async {},
      )),
    ));
    expect(find.text('Buang key'), findsNothing);
    expect(find.text('Delta license'), findsNothing);
    Future<void> tap(String text) async {
      await tester.pumpAndSettle();
      final button = find.text(text);
      await tester.ensureVisible(button);
      await tester.pumpAndSettle();
      await tester.tap(button);
      await tester.pumpAndSettle();
    }
    for (final label in ['SETUP REJOINER', 'NEXT', 'NEXT', 'Nousigi', 'Get Nousigi Key']) {
      await tap(label);
    }
    expect(find.text('Saved. Paste a new key to replace it.'), findsOneWidget);
    final nousigi = find.byKey(const ValueKey('script-key-nousigi'));
    expect(tester.widget<TextField>(nousigi).obscureText, isTrue);
    await tester.enterText(nousigi, 'sample-nousigi');
    await tester.testTextInput.receiveAction(TextInputAction.done);
    await tap('BigFroot');
    expect(nousigi, findsNothing);
    await tap('Hina Hub');
    expect(find.text('Get Nousigi Key'), findsNothing);
    await tap('Buang');
    await tap('Get Buang Key');
    final buang = find.byKey(const ValueKey('script-key-buang'));
    expect(tester.widget<TextField>(buang).obscureText, isTrue);
    expect(find.text('Import key file'), findsNothing);
    await tester.enterText(buang, ' sample-buang ');
    await tester.testTextInput.receiveAction(TextInputAction.done);
    await tap('SAVE & START REJOIN');
    expect(edits, {'buang': 'sample-buang'});
    expect(links.length, 2);
    for (final uri in links) {
      expect(uri.scheme, 'https');
      expect(uri.host, 'ads.luarmor.net');
      expect(uri.path, '/get_key');
      expect(uri.queryParameters.keys, ['for']);
    }
  });

  test('Every script loader supports AutoExecute without a prefilled key', () {
    final loaders = kScriptChoices.where((item) => item.loader.isNotEmpty);
    expect(loaders.map((item) => item.id), containsAll(['nousigi', 'buang', 'bigfroot', 'hinahub']));
    for (final item in loaders) {
      expect(item.supportsAutoExecute, isTrue);
      expect(item.loader, isNot(contains('getgenv().Key')));
    }
    expect(kScriptChoices.singleWhere((item) => item.id == 'none').supportsAutoExecute, isFalse);
  });

  testWidgets('Per clone inherits shared Buang until a clone is changed', (tester) async {
    await tester.binding.setSurfaceSize(const Size(640, 1100));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    RejoinerConfig? saved;
    Map<String, String>? edits;
    await tester.pumpWidget(MaterialApp(
      theme: buildCyberTheme(),
      home: Scaffold(body: Builder(builder: (context) => TextButton(
        onPressed: () async {
          final result = await showModalBottomSheet<SetupResult>(
            context: context,
            isScrollControlled: true,
            builder: (_) => SetupRejoinerSheet(
              initialConfig: saved ?? const RejoinerConfig(
                perCloneScripts: {'com.roblox.clienv': CloneScriptConfig(scriptId: 'none')},
              ),
              clones: [
                InstalledClone.fromMap({'pkg': 'com.roblox.clienv', 'slotNumber': 1}),
                InstalledClone.fromMap({'pkg': 'com.roblox.clienw', 'slotNumber': 2}),
              ],
            ),
          );
          saved = result?.config;
          edits = result?.keyEdits;
        },
        child: const Text('Open'),
      ))),
    ));
    // A user selects Buang once without touching the AutoExecute switch.
    for (final label in ['Open', 'NEXT', 'NEXT', 'Buang', 'SAVE & START REJOIN']) {
      await tester.tap(find.text(label));
      await tester.pumpAndSettle();
    }
    expect(saved!.scriptMode, 'same');
    expect(saved!.selectedScript, 'buang');
    expect(saved!.scriptAutoExecute, isTrue);
    saved = RejoinerConfig.fromMap(saved!.toMap());
    for (final label in ['Open', 'NEXT', 'NEXT', 'Per clone']) {
      await tester.tap(find.text(label));
      await tester.pumpAndSettle();
    }
    expect(find.text('✓ Buang'), findsNWidgets(2));
    expect(find.text('Get Buang Key'), findsOneWidget);
    final secondNousigi = find.text('Nousigi').last;
    await tester.ensureVisible(secondNousigi);
    await tester.pumpAndSettle();
    await tester.tap(secondNousigi);
    await tester.pumpAndSettle();
    expect(find.text('Get Buang Key'), findsOneWidget);
    expect(find.text('Get Nousigi Key'), findsOneWidget);
    await tester.enterText(find.byKey(const ValueKey('script-key-buang')), 'sample-buang');
    await tester.enterText(find.byKey(const ValueKey('script-key-nousigi')), 'sample-nousigi');
    await tester.tap(find.text('SAVE & START REJOIN'));
    await tester.pumpAndSettle();
    expect(edits, {'buang': 'sample-buang', 'nousigi': 'sample-nousigi'});
    expect(saved!.scriptMode, 'different');
    expect(saved!.perCloneScripts['com.roblox.clienv']!.scriptId, 'buang');
    expect(saved!.perCloneScripts['com.roblox.clienw']!.scriptId, 'nousigi');
    expect(saved!.perCloneScripts.values.every((script) => script.autoExecute), isTrue);
  });

  test('Script choices survive mode switches independently of game mode', () {
    const config = RejoinerConfig(
      selectedScript: 'bigfroot',
      scriptAutoExecute: true,
      perCloneScripts: {
        'com.example.one': CloneScriptConfig(scriptId: 'nousigi', autoExecute: true),
        'com.example.two': CloneScriptConfig(scriptId: 'buang', autoExecute: true),
      },
    );
    final separate = RejoinerConfig.fromMap(config.copyWith(scriptMode: 'different').toMap());
    expect(separate.gameMode, 'same');
    expect(separate.scriptMode, 'different');
    expect(separate.perCloneScripts['com.example.one']!.scriptId, 'nousigi');
    expect(separate.perCloneScripts['com.example.two']!.autoExecute, isTrue);
    final shared = RejoinerConfig.fromMap(separate.copyWith(scriptMode: 'same').toMap());
    expect(shared.selectedScript, 'bigfroot');
    expect(shared.scriptAutoExecute, isTrue);
    expect(shared.perCloneScripts['com.example.two']!.scriptId, 'buang');
  });

  test('Slot presets support 1 to 9 clones cleanly', () {
    expect(kRobloxSlotPresets.length, 9);
    expect(targetPackageForSlot('com.roblox.client', 1), 'com.roblox.clienv');
    expect(targetPackageForSlot('com.roblox.client', 9), 'com.roblox.cliens');
    expect(targetPackageForSlot('com.example.app', 2), 'com.example.app.clone2');
  });

  test('UpdateStatusInfo parses local, Drive, and online update flags cleanly', () {
    final upd = UpdateStatusInfo.fromMap({
      'lowestCloneVer': '2.747.1486',
      'bestLocalVer': '2.750.2046',
      'onlineVer': '2.752.1000',
      'localUpdateReady': true,
      'onlineUpdateAvailable': true,
      'outdatedClonePkgs': ['com.roblox.clienv'],
      'sourceUrl': 'https://drive.google.com/drive/folders/abc123',
      'driveFileName': 'Delta-2.752.1000.apk',
      'driveVer': '2.752.1000',
      'driveUpdateAvailable': true,
      'driveError': '',
    });
    expect(upd.localUpdateReady, true);
    expect(upd.onlineUpdateAvailable, true);
    expect(upd.outdatedClonePkgs, ['com.roblox.clienv']);
    expect(upd.sourceUrl, 'https://drive.google.com/drive/folders/abc123');
    expect(upd.driveFileName, 'Delta-2.752.1000.apk');
    expect(upd.driveVer, '2.752.1000');
    expect(upd.driveUpdateAvailable, true);
    expect(upd.driveError, '');
  });

  test('LicenseStatusInfo parses strict 1-HWID fields cleanly', () {
    final lic = LicenseStatusInfo.fromMap({
      'valid': true,
      'key': 'DC-AABB-CCDD-EEFF',
      'tier': 'pro',
      'maxClones': 9,
      'boundDeviceLabel': 'UGPhone 1',
      'hwidPreview': '12ab34cd...99ff',
      'code': 'OK',
      'serverUrl': 'https://relife-app.netlify.app',
      'latestAppVersion': '1.0.2',
      'hasAppUpdate': true,
      'forceUpdate': true,
      'forceUpdateRequired': true,
      'updateEpoch': 2,
    });
    expect(lic.valid, true);
    expect(lic.tier, 'pro');
    expect(lic.maxClones, 9);
    expect(lic.boundDeviceLabel, 'UGPhone 1');
    expect(lic.hasAppUpdate, true);
    expect(lic.forceUpdateRequired, true);
    expect(lic.updateEpoch, 2);
  });

  test('RejoinerConfig round-trips and clamps timing values safely', () {
    final cfg = RejoinerConfig.fromMap({
      'gameMode': 'different',
      'targetPlaceId': '2753915549',
      'targetGameName': 'Blox Fruits',
      'perCloneTargets': {
        'com.roblox.clienv': {'placeId': '8304191830', 'gameName': 'Anime Adventures'},
      },
      'autoStartOnBoot': false,
      'staggerDelaySec': 999,
      'startupGraceSec': 10,
      'checkIntervalSec': 30,
      'webhookEnabled': true,
    });
    expect(cfg.gameMode, 'different');
    expect(cfg.targetPlaceId, '2753915549');
    expect(cfg.perCloneTargets['com.roblox.clienv']?.placeId, '8304191830');
    expect(cfg.autoStartOnBoot, false);
    expect(cfg.staggerDelaySec, 60);
    expect(cfg.startupGraceSec, 45);
    expect(cfg.checkIntervalSec, 30);
    expect(cfg.webhookEnabled, true);
    expect(cfg.toMap()['gameMode'], 'different');
  });

  testWidgets('RejoinerTab renders console controls and 2-column vertical avatar cards', (WidgetTester tester) async {
    bool stopped = false;
    bool paused = false;
    await tester.pumpWidget(
      MaterialApp(
        theme: buildCyberTheme(),
        home: Scaffold(
          body: RejoinerTab(
            status: RejoinerStatusInfo.fromMap({
              'running': true,
              'paused': false,
              'clones': [
                {
                  'pkg': 'com.roblox.clienv',
                  'label': 'Roblox Delta 1',
                  'username': 'ghab32145',
                  'targetGame': 'Anime Adventures',
                  'slotNumber': 1,
                  'versionName': '2.750.2046',
                  'ramMb': 1420,
                  'isRunning': true,
                  'state': 'RUNNING',
                  'detail': 'Active • 1420MB',
                  'relaunchCount': 2,
                },
                {
                  'pkg': 'com.roblox.clienw',
                  'label': 'Roblox Delta 2',
                  'username': 'Rey_0027',
                  'targetGame': 'Blox Fruits',
                  'slotNumber': 2,
                  'versionName': '2.750.2046',
                  'ramMb': 0,
                  'isRunning': false,
                  'state': 'STOPPED',
                  'detail': 'Not running',
                  'relaunchCount': 0,
                },
              ],
            }),
            busy: false,
            onToggleRejoiner: () => stopped = true,
            onTogglePause: () => paused = true,
          ),
        ),
      ),
    );
    expect(find.text('REJOINER CONSOLE'), findsOneWidget);
    expect(find.text('PAUSE REJOIN'), findsOneWidget);
    expect(find.text('STOP REJOINER'), findsOneWidget);
    expect(find.text('1/2 ONLINE'), findsOneWidget);
    expect(find.text('@ghab32145'), findsOneWidget);
    expect(find.text('@Rey_0027'), findsOneWidget);
    expect(find.text('RUNNING'), findsOneWidget);
    await tester.tap(find.text('PAUSE REJOIN'));
    expect(paused, true);
    await tester.tap(find.text('STOP REJOINER'));
    expect(stopped, true);
  });

  testWidgets('BadgedCloneIcon renders slot badge number', (WidgetTester tester) async {
    await tester.pumpWidget(
      const MaterialApp(
        home: Scaffold(
          body: Center(
            child: BadgedCloneIcon(
              slotNumber: 3,
              badgeColor: CyberColors.cyan,
              size: 64,
            ),
          ),
        ),
      ),
    );
    expect(find.text('3'), findsOneWidget);
  });
}
