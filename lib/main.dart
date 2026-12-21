import 'package:flutter/material.dart';
import 'models/clone_models.dart';
import 'screens/fleet_screen.dart';
import 'screens/studio_screen.dart';
import 'screens/tools_screen.dart';
import 'services/cloner_bridge.dart';
import 'theme/cyber_theme.dart';
import 'widgets/cyber_chrome.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const DeltaClonerApp());
}

class DeltaClonerApp extends StatelessWidget {
  const DeltaClonerApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Delta Cloner',
      debugShowCheckedModeBanner: false,
      theme: buildCyberTheme(),
      home: const ClonerHomeShell(),
    );
  }
}

class ClonerHomeShell extends StatefulWidget {
  const ClonerHomeShell({super.key});

  @override
  State<ClonerHomeShell> createState() => _ClonerHomeShellState();
}

class _ClonerHomeShellState extends State<ClonerHomeShell> {
  int _tabIndex = 0;
  bool _loading = true;
  SystemReadiness? _readiness;
  List<SourceApkInfo> _installedSources = const [];
  List<SourceApkInfo> _storageApks = const [];
  List<InstalledClone> _clones = const [];

  @override
  void initState() {
    super.initState();
    _refreshAll();
  }

  Future<void> _refreshAll() async {
    setState(() => _loading = true);
    try {
      final results = await Future.wait([
        ClonerBridge.getSystemReadiness(),
        ClonerBridge.scanInstalledSources(),
        ClonerBridge.scanStorageApks(),
        ClonerBridge.listInstalledClones(),
      ]);
      if (!mounted) return;
      setState(() {
        _readiness = results[0] as SystemReadiness;
        _installedSources = results[1] as List<SourceApkInfo>;
        _storageApks = results[2] as List<SourceApkInfo>;
        _clones = results[3] as List<InstalledClone>;
        _loading = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _loading = false);
      _showSnack('Scan warning: $e', error: true);
    }
  }

  void _showSnack(String msg, {bool error = false}) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(
        SnackBar(
          behavior: SnackBarBehavior.floating,
          backgroundColor: error ? CyberColors.crimson : CyberColors.surfaceElevated,
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(12),
            side: BorderSide(color: error ? CyberColors.crimson : CyberColors.cyan.withValues(alpha: 0.5)),
          ),
          content: Text(
            msg,
            style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w600, fontSize: 12.5),
          ),
        ),
      );
  }

  @override
  Widget build(BuildContext context) {
    final allSources = [..._installedSources, ..._storageApks];
    final pages = [
      FleetScreen(
        readiness: _readiness,
        clones: _clones,
        loading: _loading,
        onRefresh: _refreshAll,
        onOpenStudio: () => setState(() => _tabIndex = 1),
        onSnack: _showSnack,
      ),
      StudioScreen(
        installedSources: _installedSources,
        storageApks: _storageApks,
        existingClones: _clones,
        onCloneCompleted: () async {
          await _refreshAll();
          if (mounted) setState(() => _tabIndex = 0);
        },
        onSnack: _showSnack,
      ),
      ToolsScreen(
        readiness: _readiness,
        sources: allSources,
        clones: _clones,
        onRefresh: _refreshAll,
        onSnack: _showSnack,
      ),
    ];

    return CyberGridBackground(
      child: Scaffold(
        backgroundColor: Colors.transparent,
        appBar: AppBar(
          backgroundColor: CyberColors.surface.withValues(alpha: 0.90),
          elevation: 0,
          titleSpacing: 16,
          title: Row(
            children: [
              Container(
                width: 30,
                height: 30,
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(8),
                  gradient: const LinearGradient(colors: [CyberColors.cyan, CyberColors.violet]),
                ),
                alignment: Alignment.center,
                child: const Icon(Icons.bolt_rounded, color: CyberColors.bg, size: 19),
              ),
              const SizedBox(width: 10),
              const Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'DELTA CLONER',
                    style: TextStyle(
                      color: CyberColors.textPrimary,
                      fontWeight: FontWeight.w900,
                      fontSize: 15,
                      letterSpacing: 1.1,
                    ),
                  ),
                  Text(
                    'ROBLOX MULTI-INSTANCE ENGINE',
                    style: TextStyle(
                      color: CyberColors.cyan,
                      fontSize: 9,
                      fontWeight: FontWeight.w700,
                      letterSpacing: 1.0,
                    ),
                  ),
                ],
              ),
            ],
          ),
          actions: [
            IconButton(
              onPressed: _loading ? null : _refreshAll,
              icon: _loading
                  ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2, color: CyberColors.cyan))
                  : const Icon(Icons.sync_rounded, color: CyberColors.cyan),
            ),
          ],
          bottom: PreferredSize(
            preferredSize: const Size.fromHeight(1),
            child: Container(height: 1, color: CyberColors.border),
          ),
        ),
        body: IndexedStack(index: _tabIndex, children: pages),
        floatingActionButton: _tabIndex == 0
            ? FloatingActionButton.extended(
                onPressed: () => setState(() => _tabIndex = 1),
                backgroundColor: CyberColors.cyan,
                foregroundColor: CyberColors.bg,
                icon: const Icon(Icons.add_box_rounded),
                label: const Text('New Clone', style: TextStyle(fontWeight: FontWeight.w900)),
              )
            : null,
        bottomNavigationBar: Container(
          decoration: const BoxDecoration(
            color: CyberColors.surface,
            border: Border(top: BorderSide(color: CyberColors.border, width: 1)),
          ),
          child: NavigationBar(
            backgroundColor: Colors.transparent,
            indicatorColor: CyberColors.cyan.withValues(alpha: 0.16),
            selectedIndex: _tabIndex,
            onDestinationSelected: (idx) => setState(() => _tabIndex = idx),
            destinations: const [
              NavigationDestination(
                icon: Icon(Icons.dashboard_outlined, color: CyberColors.textSecondary),
                selectedIcon: Icon(Icons.dashboard_rounded, color: CyberColors.cyan),
                label: 'Fleet Deck',
              ),
              NavigationDestination(
                icon: Icon(Icons.build_circle_outlined, color: CyberColors.textSecondary),
                selectedIcon: Icon(Icons.build_circle_rounded, color: CyberColors.cyan),
                label: 'Cloner Studio',
              ),
              NavigationDestination(
                icon: Icon(Icons.grid_view_outlined, color: CyberColors.textSecondary),
                selectedIcon: Icon(Icons.grid_view_rounded, color: CyberColors.cyan),
                label: 'Grid & Tools',
              ),
            ],
          ),
        ),
      ),
    );
  }
}
