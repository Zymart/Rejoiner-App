import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:delta_cloner/models/clone_models.dart';
import 'package:delta_cloner/widgets/cyber_chrome.dart';
import 'package:delta_cloner/theme/cyber_theme.dart';

void main() {
  test('Slot presets map cleanly to com.roblox.clienv..clienu', () {
    expect(kRobloxSlotPresets.length, 6);
    expect(kRobloxSlotPresets.first.fullPkg, 'com.roblox.clienv');
    expect(kRobloxSlotPresets[1].fullPkg, 'com.roblox.clienw');
    expect(kRobloxSlotPresets[2].fullPkg, 'com.roblox.clienx');
    expect(kRobloxSlotPresets[3].fullPkg, 'com.roblox.clieny');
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
