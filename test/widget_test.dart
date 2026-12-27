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
  test('Normal and Delta occupy the same licensed pool and never reuse a slot', () {
    final existing = [
      InstalledClone.fromMap({'pkg': 'com.roblox.clienv', 'slotNumber': 1, 'isDelta': true}),
      InstalledClone.fromMap({'pkg': 'com.roblox.clienx', 'slotNumber': 3}),
    ];
    expect(availableRobloxSlots(existing, 2), isEmpty);
    expect(availableRobloxSlots(existing, 3), [2]);
    expect(availableRobloxSlots(existing, 4), [2, 4]);
  });

  testWidgets('Normal Roblox setup saves after game selection without scripts', (tester) async {
    await tester.binding.setSurfaceSize(const Size(375, 800));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    SetupResult? saved;
    await tester.pumpWidget(MaterialApp(
      theme: buildCyberTheme(),
      home: Scaffold(body: Builder(builder: (context) => TextButton(
        onPressed: () async {
          saved = await showModalBottomSheet<SetupResult>(
            context: context,
            isScrollControlled: true,
            builder: (_) => SetupRejoinerSheet(
              initialConfig: const RejoinerConfig(targetPlaceId: '12345'),
              clones: [InstalledClone.fromMap({'pkg': 'com.roblox.clienv', 'slotNumber': 1})],
            ),
          );
        },
        child: const Text('Open'),
      ))),
    ));
    await tester.tap(find.text('Open'));
    await tester.pumpAndSettle();
    expect(find.text('STEP 1/2'), findsOneWidget);
    await tester.tap(find.text('NEXT'));
    await tester.pumpAndSettle();
    expect(find.text('STEP 2/2'), findsOneWidget);
    await tester.tap(find.text('SAVE SETUP'));
    await tester.pumpAndSettle();
    expect(saved?.config.targetPlaceId, '12345');
    expect(saved?.keyEdits, isEmpty);
    expect(saved?.config.perCloneScripts, isEmpty);
  });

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
        onSetupSave: (cfg, keys) async {
          edits = keys;
          expect(cfg.scripts, {'buang': true});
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
    expect(find.text('Fullscreen Lite'), findsNothing);
    expect(find.byTooltip('Fullscreen Lite'), findsNothing);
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
    expect(nousigi, findsOneWidget);
    await tap('Hina Hub');
    expect(find.text('Get Nousigi Key'), findsOneWidget);
    await tap('None / Skip');
    expect(nousigi, findsNothing);
    expect(find.text('Get Nousigi Key'), findsNothing);
    await tap('Buang');
    await tap('Get Buang Key');
    final buang = find.byKey(const ValueKey('script-key-buang'));
    expect(tester.widget<TextField>(buang).obscureText, isTrue);
    expect(find.text('Import key file'), findsNothing);
    await tester.enterText(buang, ' sample-buang ');
    await tester.testTextInput.receiveAction(TextInputAction.done);
    await tap('SAVE SETUP');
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
                perCloneScripts: {'com.roblox.clienv': CloneScriptConfig()},
              ),
              clones: [
                InstalledClone.fromMap({'pkg': 'com.roblox.clienv', 'slotNumber': 1, 'isDelta': true}),
                InstalledClone.fromMap({'pkg': 'com.roblox.clienw', 'slotNumber': 2, 'isDelta': true}),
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
    for (final label in ['Open', 'NEXT', 'NEXT', 'Buang', 'SAVE SETUP']) {
      await tester.tap(find.text(label));
      await tester.pumpAndSettle();
    }
    expect(saved!.scriptMode, 'same');
    expect(saved!.scripts, {'buang': true});
    for (final label in ['Open', 'NEXT', 'NEXT', 'Nousigi', 'SAVE SETUP']) {
      await tester.tap(find.text(label));
      await tester.pumpAndSettle();
    }
    expect(saved!.scripts, {'buang': true, 'nousigi': true});
    saved = RejoinerConfig.fromMap(saved!.toMap());
    for (final label in ['Open', 'NEXT', 'NEXT']) {
      await tester.tap(find.text(label));
      await tester.pumpAndSettle();
    }
    expect(find.text('Get Buang Key'), findsOneWidget);
    expect(find.text('Get Nousigi Key'), findsOneWidget);
    await tester.tap(find.text('Nousigi'));
    await tester.pumpAndSettle();
    expect(find.text('Get Nousigi Key'), findsNothing);
    await tester.tap(find.text('SAVE SETUP'));
    await tester.pumpAndSettle();
    expect(saved!.scripts, {'buang': true});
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
    await tester.tap(find.text('SAVE SETUP'));
    await tester.pumpAndSettle();
    expect(edits, {'buang': 'sample-buang', 'nousigi': 'sample-nousigi'});
    expect(saved!.scriptMode, 'different');
    expect(saved!.perCloneScripts['com.roblox.clienv']!.scripts, {'buang': true});
    expect(saved!.perCloneScripts['com.roblox.clienw']!.scripts, {'buang': true, 'nousigi': true});
  });

  testWidgets('Custom script works in both shared and per-clone Setup Rejoiner modes', (tester) async {
    await tester.binding.setSurfaceSize(const Size(640, 1100));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    RejoinerConfig? saved;
    await tester.pumpWidget(MaterialApp(
      theme: buildCyberTheme(),
      home: Scaffold(body: Builder(builder: (context) => TextButton(
        onPressed: () async {
          final result = await showModalBottomSheet<SetupResult>(
            context: context,
            isScrollControlled: true,
            builder: (_) => SetupRejoinerSheet(
              initialConfig: saved ?? const RejoinerConfig(),
              clones: [
                InstalledClone.fromMap({'pkg': 'com.roblox.clienv', 'slotNumber': 1, 'isDelta': true}),
                InstalledClone.fromMap({'pkg': 'com.roblox.clienw', 'slotNumber': 2, 'isDelta': true}),
              ],
            ),
          );
          saved = result?.config;
        },
        child: const Text('Open'),
      ))),
    ));
    for (final label in ['Open', 'NEXT', 'NEXT', 'Custom Script']) {
      await tester.ensureVisible(find.text(label));
      await tester.tap(find.text(label));
      await tester.pumpAndSettle();
    }
    final sharedField = find.byKey(const ValueKey('custom-script-shared'));
    await tester.ensureVisible(sharedField);
    await tester.enterText(sharedField, 'loadstring(game:HttpGet("https://example.com/my.lua"))()');
    await tester.tap(find.text('SAVE SETUP'));
    await tester.pumpAndSettle();
    expect(saved!.scripts['custom'], isTrue);
    expect(saved!.customScript, 'loadstring(game:HttpGet("https://example.com/my.lua"))()');
    final roundTripped = RejoinerConfig.fromMap(saved!.toMap());
    expect(roundTripped.scripts['custom'], isTrue);
    expect(roundTripped.customScript, saved!.customScript);
  });

  test('Legacy choices migrate, including disabled and empty per-clone selections', () {
    final config = RejoinerConfig.fromMap({
      'selectedScript': 'bigfroot',
      'scriptAutoExecute': true,
      'perCloneScripts': {
        'one': {'scriptId': 'nousigi', 'autoExecute': false},
        'two': {'scriptId': 'buang', 'autoExecute': true},
        'three': {'scriptId': 'none', 'autoExecute': true},
      },
    });
    expect(config.scripts, {'bigfroot': true});
    final separate = RejoinerConfig.fromMap(config.copyWith(scriptMode: 'different').toMap());
    expect(separate.gameMode, 'same');
    expect(separate.scriptMode, 'different');
    expect(separate.perCloneScripts['one']!.scripts, {'nousigi': false});
    expect(separate.perCloneScripts['two']!.scripts, {'buang': true});
    expect(separate.perCloneScripts['three']!.scripts, isEmpty);
    final shared = RejoinerConfig.fromMap(separate.copyWith(
      scriptMode: 'same', scripts: {'buang': true, 'nousigi': false},
    ).toMap());
    expect(shared.scripts, {'buang': true, 'nousigi': false});
    expect(shared.perCloneScripts['two']!.scripts, {'buang': true});
    expect(RejoinerConfig.fromMap({...shared.toMap(), 'scripts': {}, 'selectedScript': 'buang'}).scripts, isEmpty);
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
    expect(cfg.staggerDelaySec, 180);
    expect(const RejoinerConfig().staggerDelaySec, 45);
    expect(RejoinerConfig.fromMap({}).staggerDelaySec, 45);
    expect(cfg.startupGraceSec, 45);
    expect(const RejoinerConfig().startupGraceSec, 360);
    expect(RejoinerConfig.fromMap({}).startupGraceSec, 360);
    expect(RejoinerConfig.fromMap({'startupGraceSec': 960}).startupGraceSec, 900);
    final extended = cfg.copyWith(startupGraceSec: 735);
    expect(RejoinerConfig.fromMap(extended.toMap()).startupGraceSec, 735);
    expect(cfg.checkIntervalSec, 30);
    expect(cfg.webhookEnabled, true);
    expect(cfg.joinLowPopServers, true);
    expect(cfg.potatoFFlagsEnabled, false);
    expect(cfg.targetFpsCap, 30);
    expect(cfg.wipeCacheBeforeLaunch, false);
    final savedSettings = RejoinerConfig.fromMap({'targetFpsCap': 15, 'wipeCacheBeforeLaunch': true});
    expect(savedSettings.targetFpsCap, 15);
    expect(savedSettings.wipeCacheBeforeLaunch, isTrue);
    expect(cfg.slimCloneApk, true);
    expect(cfg.toMap()['gameMode'], 'different');
    expect(cfg.toMap()['joinLowPopServers'], true);
    expect(cfg.toMap()['potatoFFlagsEnabled'], false);
    expect(cfg.toMap()['targetFpsCap'], 30);
    expect(cfg.toMap()['wipeCacheBeforeLaunch'], false);
    expect(cfg.toMap()['slimCloneApk'], true);
    final customPerf = RejoinerConfig.fromMap(
      cfg.copyWith(
        joinLowPopServers: false,
        potatoFFlagsEnabled: true,
        targetFpsCap: 10,
        wipeCacheBeforeLaunch: false,
        slimCloneApk: false,
      ).toMap(),
    );
    expect(customPerf.joinLowPopServers, false);
    expect(customPerf.potatoFFlagsEnabled, true);
    expect(customPerf.targetFpsCap, 10);
    expect(customPerf.wipeCacheBeforeLaunch, false);
    expect(customPerf.slimCloneApk, false);
    expect(RejoinerConfig.fromMap({'targetFpsCap': 999}).targetFpsCap, 60);
    expect(RejoinerConfig.fromMap({'targetFpsCap': 1}).targetFpsCap, 5);
  });

  testWidgets('Setup Rejoiner Step 2 supports custom links for same and per-clone plus low-pop toggle', (tester) async {
    await tester.binding.setSurfaceSize(const Size(640, 1100));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    RejoinerConfig? saved;
    await tester.pumpWidget(MaterialApp(
      theme: buildCyberTheme(),
      home: Scaffold(body: Builder(builder: (context) => TextButton(
        onPressed: () async {
          final result = await showModalBottomSheet<SetupResult>(
            context: context,
            isScrollControlled: true,
            builder: (_) => SetupRejoinerSheet(
              initialConfig: saved ?? const RejoinerConfig(),
              clones: [
                InstalledClone.fromMap({'pkg': 'com.roblox.clienv', 'slotNumber': 1, 'isDelta': true}),
                InstalledClone.fromMap({'pkg': 'com.roblox.clienw', 'slotNumber': 2, 'isDelta': true}),
              ],
            ),
          );
          saved = result?.config;
        },
        child: const Text('Open'),
      ))),
    ));

    // Same game mode: enter custom link & toggle low-pop off
    await tester.tap(find.text('Open'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('NEXT'));
    await tester.pumpAndSettle();

    final sameLinkField = find.byKey(const ValueKey('custom-link-same'));
    await tester.ensureVisible(sameLinkField);
    await tester.pumpAndSettle();
    await tester.enterText(sameLinkField, 'https://www.roblox.com/games/2753915549/Blox-Fruits');
    await tester.pumpAndSettle();

    final lowPopSwitch = find.descendant(
      of: find.byKey(const ValueKey('low-pop-servers-switch')),
      matching: find.byType(Switch),
    );
    await tester.ensureVisible(lowPopSwitch);
    await tester.pumpAndSettle();
    await tester.tap(lowPopSwitch);
    await tester.pumpAndSettle();

    await tester.tap(find.text('NEXT'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('SAVE SETUP'));
    await tester.pumpAndSettle();

    expect(saved!.gameMode, 'same');
    expect(saved!.targetPlaceId, '2753915549');
    expect(saved!.targetGameName, 'Blox Fruits');
    expect(saved!.privateServerUrl, 'https://www.roblox.com/games/2753915549/Blox-Fruits');
    expect(saved!.joinLowPopServers, isFalse);

    // Per-clone mode: enter distinct custom links per clone & toggle low-pop back on
    await tester.tap(find.text('Open'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Different Place / Game for each clone'));
    await tester.pumpAndSettle();

    final lowPopPerClone = find.descendant(
      of: find.byKey(const ValueKey('low-pop-servers-switch')),
      matching: find.byType(Switch),
    );
    await tester.ensureVisible(lowPopPerClone);
    await tester.pumpAndSettle();
    await tester.tap(lowPopPerClone);
    await tester.pumpAndSettle();

    final link1 = find.byKey(const ValueKey('custom-link-com.roblox.clienv'));
    await tester.ensureVisible(link1);
    await tester.pumpAndSettle();
    await tester.enterText(link1, 'https://www.roblox.com/share?code=abc123&type=Server');
    await tester.pumpAndSettle();

    final link2 = find.byKey(const ValueKey('custom-link-com.roblox.clienw'));
    await tester.ensureVisible(link2);
    await tester.pumpAndSettle();
    await tester.enterText(link2, 'roblox://experiences/start?placeId=8304191830');
    await tester.pumpAndSettle();

    await tester.tap(find.text('NEXT'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('SAVE SETUP'));
    await tester.pumpAndSettle();

    expect(saved!.gameMode, 'different');
    expect(saved!.joinLowPopServers, isTrue);
    expect(saved!.perCloneTargets['com.roblox.clienv']!.privateServerUrl, 'https://www.roblox.com/share?code=abc123&type=Server');
    expect(saved!.perCloneTargets['com.roblox.clienw']!.privateServerUrl, 'roblox://experiences/start?placeId=8304191830');
  });

  testWidgets('RejoinerTab renders console controls and Live Dashboard cards', (WidgetTester tester) async {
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
    expect(find.text('Live Dashboard'), findsOneWidget);
    expect(find.text('PAUSE REJOIN'), findsOneWidget);
    expect(find.text('STOP REJOINER'), findsOneWidget);
    expect(find.text('1/2 ONLINE'), findsOneWidget);
    expect(find.text('@ghab32145'), findsOneWidget);
    expect(find.text('@Rey_0027'), findsOneWidget);
    expect(find.textContaining('RUNNING'), findsOneWidget);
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
