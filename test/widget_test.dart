import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:delta_cloner/models/clone_models.dart';
import 'package:delta_cloner/widgets/cyber_chrome.dart';
import 'package:delta_cloner/theme/cyber_theme.dart';

void main() {
  test('Slot presets support 1 to 9 clones cleanly', () {
    expect(kRobloxSlotPresets.length, 9);
    expect(targetPackageForSlot('com.roblox.client', 1), 'com.roblox.clienv');
    expect(targetPackageForSlot('com.roblox.client', 9), 'com.roblox.cliens');
    expect(targetPackageForSlot('com.example.app', 2), 'com.example.app.clone2');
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
