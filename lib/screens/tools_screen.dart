import 'package:flutter/material.dart';
import '../models/clone_models.dart';
import '../services/cloner_bridge.dart';
import '../theme/cyber_theme.dart';
import '../widgets/cyber_chrome.dart';

class ToolsScreen extends StatefulWidget {
  final SystemReadiness? readiness;
  final List<SourceApkInfo> sources;
  final List<InstalledClone> clones;
  final VoidCallback onRefresh;
  final void Function(String msg, {bool error}) onSnack;

  const ToolsScreen({
    super.key,
    required this.readiness,
    required this.sources,
    required this.clones,
    required this.onRefresh,
    required this.onSnack,
  });

  @override
  State<ToolsScreen> createState() => _ToolsScreenState();
}

class _ToolsScreenState extends State<ToolsScreen> {
  final Set<int> _batchSlots = {1, 2, 3, 4};
  bool _batchRunning = false;
  String _batchStatus = '';
  String _previewGrid = '2x2';

  Future<void> _runBatchFactory() async {
    if (widget.sources.isEmpty) {
      widget.onSnack('Install or place a Roblox Delta APK first!', error: true);
      return;
    }
    if (_batchSlots.isEmpty) return;

    final src = widget.sources.firstWhere(
      (s) => s.pkg == 'com.roblox.client',
      orElse: () => widget.sources.first,
    );
    final orderedSlots = _batchSlots.toList()..sort();
    setState(() {
      _batchRunning = true;
      _batchStatus = 'Starting batch clone of ${orderedSlots.length} slot(s)...';
    });

    int built = 0;
    for (int i = 0; i < orderedSlots.length; i++) {
      final slotNum = orderedSlots[i];
      final preset = kRobloxSlotPresets.firstWhere(
        (p) => p.slotNumber == slotNum,
        orElse: () => SlotPreset(
          slotNumber: slotNum,
          pkgSuffix: 'clien$slotNum',
          defaultLabel: 'Rolbox Delta Global $slotNum',
          color: CyberColors.slotPalette[(slotNum - 1) % CyberColors.slotPalette.length],
        ),
      );
      if (!mounted) break;
      setState(() => _batchStatus = '[${i + 1}/${orderedSlots.length}] Building ${preset.defaultLabel} (${preset.fullPkg})...');

      final res = await ClonerBridge.cloneApk(
        CloneBuildRequest(
          sourceType: src.sourceType,
          sourceValue: src.sourceValue,
          targetPkg: preset.fullPkg,
          cloneLabel: preset.defaultLabel,
          slotNumber: preset.slotNumber,
          floatingEnabled: true,
          spoofIdentity: true,
          keepAwake: true,
          badgeColorArgb: preset.color.toARGB32(),
          tileIndex: i,
          tileTotal: orderedSlots.length,
          autoInstall: true,
        ),
      );
      if (res.ok) built++;
    }

    if (!mounted) return;
    setState(() {
      _batchRunning = false;
      _batchStatus = 'Completed $built/${orderedSlots.length} slot(s)!';
    });
    widget.onSnack('Batch Factory finished: $built/${orderedSlots.length} clones built');
    widget.onRefresh();
  }

  @override
  Widget build(BuildContext context) {
    final r = widget.readiness;
    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 12, 16, 100),
      children: [
        const Text(
          'MULTI-SLOT BATCH FACTORY',
          style: TextStyle(color: CyberColors.textSecondary, fontSize: 11, fontWeight: FontWeight.w800, letterSpacing: 1.2),
        ),
        const SizedBox(height: 8),
        _buildBatchFactoryCard(),
        const SizedBox(height: 18),
        const Text(
          'FLOATING GRID PREVIEW & ARRANGE',
          style: TextStyle(color: CyberColors.textSecondary, fontSize: 11, fontWeight: FontWeight.w800, letterSpacing: 1.2),
        ),
        const SizedBox(height: 8),
        _buildGridPreviewCard(),
        const SizedBox(height: 18),
        const Text(
          'PERMISSIONS & DELTA SHARED STORAGE',
          style: TextStyle(color: CyberColors.textSecondary, fontSize: 11, fontWeight: FontWeight.w800, letterSpacing: 1.2),
        ),
        const SizedBox(height: 8),
        _buildPermissionsCard(r),
      ],
    );
  }

  Widget _buildBatchFactoryCard() {
    final existingSet = widget.clones.map((c) => c.pkg).toSet();
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: CyberColors.border),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text(
            'Pick multiple slots to clone, badge, sign, and silent-install back-to-back in one run:',
            style: TextStyle(color: CyberColors.textSecondary, fontSize: 12),
          ),
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: kRobloxSlotPresets.map((p) {
              final picked = _batchSlots.contains(p.slotNumber);
              final installed = existingSet.contains(p.fullPkg);
              return FilterChip(
                selected: picked,
                onSelected: (v) {
                  setState(() {
                    if (v) {
                      _batchSlots.add(p.slotNumber);
                    } else {
                      _batchSlots.remove(p.slotNumber);
                    }
                  });
                },
                selectedColor: p.color.withValues(alpha: 0.22),
                backgroundColor: CyberColors.surfaceElevated,
                side: BorderSide(color: picked ? p.color : CyberColors.border),
                label: Text(
                  '#${p.slotNumber} ${p.pkgSuffix}${installed ? " (Re-clone)" : ""}',
                  style: TextStyle(
                    color: picked ? p.color : CyberColors.textPrimary,
                    fontSize: 11.5,
                    fontWeight: FontWeight.w700,
                    fontFamily: 'monospace',
                  ),
                ),
              );
            }).toList(),
          ),
          if (_batchStatus.isNotEmpty) ...[
            const SizedBox(height: 10),
            Text(_batchStatus, style: const TextStyle(color: CyberColors.cyan, fontSize: 11.5, fontFamily: 'monospace')),
          ],
          const SizedBox(height: 12),
          SizedBox(
            width: double.infinity,
            child: ElevatedButton.icon(
              onPressed: _batchRunning ? null : _runBatchFactory,
              style: ElevatedButton.styleFrom(
                backgroundColor: CyberColors.violet,
                foregroundColor: Colors.white,
                padding: const EdgeInsets.symmetric(vertical: 13),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
              ),
              icon: _batchRunning
                  ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2, color: Colors.white))
                  : const Icon(Icons.auto_awesome_motion_rounded, size: 18),
              label: Text(
                _batchRunning ? 'BATCH CLONING...' : 'CLONE ${_batchSlots.length} SELECTED SLOT(S)',
                style: const TextStyle(fontWeight: FontWeight.w800),
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildGridPreviewCard() {
    final cols = _previewGrid == '1x1' ? 1 : (_previewGrid == '3x2' ? 3 : 2);
    final count = _previewGrid == '1x1' ? 1 : (_previewGrid == '1x2' ? 2 : (_previewGrid == '2x2' ? 4 : 6));
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: CyberColors.border),
      ),
      child: Column(
        children: [
          Row(
            children: ['1x1', '1x2', '2x2', '3x2'].map((preset) {
              final sel = _previewGrid == preset;
              return Expanded(
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 3),
                  child: ChoiceChip(
                    selected: sel,
                    onSelected: (_) => setState(() => _previewGrid = preset),
                    selectedColor: CyberColors.cyan.withValues(alpha: 0.2),
                    backgroundColor: CyberColors.surfaceElevated,
                    label: Center(
                      child: Text(
                        preset,
                        style: TextStyle(color: sel ? CyberColors.cyan : CyberColors.textPrimary, fontWeight: FontWeight.w800),
                      ),
                    ),
                  ),
                ),
              );
            }).toList(),
          ),
          const SizedBox(height: 12),
          AspectRatio(
            aspectRatio: 16 / 9,
            child: Container(
              padding: const EdgeInsets.all(6),
              decoration: BoxDecoration(
                color: CyberColors.bg,
                borderRadius: BorderRadius.circular(12),
                border: Border.all(color: CyberColors.border),
              ),
              child: GridView.count(
                crossAxisCount: cols,
                crossAxisSpacing: 6,
                mainAxisSpacing: 6,
                childAspectRatio: (16 / 9) * ((cols == 3 ? 2 : (count > 2 ? 2 : 1)) / cols),
                physics: const NeverScrollableScrollPhysics(),
                children: List.generate(count, (idx) {
                  final color = CyberColors.slotPalette[idx % CyberColors.slotPalette.length];
                  return Container(
                    decoration: BoxDecoration(
                      color: color.withValues(alpha: 0.12),
                      borderRadius: BorderRadius.circular(8),
                      border: Border.all(color: color.withValues(alpha: 0.65)),
                    ),
                    child: Column(
                      children: [
                        Container(
                          height: 14,
                          padding: const EdgeInsets.symmetric(horizontal: 5),
                          decoration: BoxDecoration(
                            color: color.withValues(alpha: 0.26),
                            borderRadius: const BorderRadius.vertical(top: Radius.circular(7)),
                          ),
                          child: Row(
                            children: [
                              Text('#${idx + 1}', style: TextStyle(color: color, fontSize: 8.5, fontWeight: FontWeight.w900, fontFamily: 'monospace')),
                              const Spacer(),
                              Text('− □ ×', style: TextStyle(color: color, fontSize: 8.5, fontWeight: FontWeight.w800)),
                            ],
                          ),
                        ),
                        const Expanded(
                          child: Center(
                            child: Text('ROBLOX DELTA', style: TextStyle(color: CyberColors.textMuted, fontSize: 8.5, fontWeight: FontWeight.w700)),
                          ),
                        ),
                      ],
                    ),
                  );
                }),
              ),
            ),
          ),
          const SizedBox(height: 12),
          SizedBox(
            width: double.infinity,
            child: OutlinedButton.icon(
              onPressed: () async {
                final pkgs = widget.clones.map((c) => c.pkg).toList();
                if (pkgs.isEmpty) {
                  widget.onSnack('No clones installed yet.', error: true);
                  return;
                }
                final n = await ClonerBridge.applyGridPreset(pkgs, _previewGrid);
                widget.onSnack('Applied $_previewGrid grid & launched $n clone(s)');
                widget.onRefresh();
              },
              style: OutlinedButton.styleFrom(
                side: const BorderSide(color: CyberColors.cyan),
                foregroundColor: CyberColors.cyan,
                padding: const EdgeInsets.symmetric(vertical: 11),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
              ),
              icon: const Icon(Icons.view_quilt_rounded, size: 18),
              label: Text('Apply $_previewGrid Layout to Clones', style: const TextStyle(fontWeight: FontWeight.w800)),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildPermissionsCard(SystemReadiness? r) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: CyberColors.border),
      ),
      child: Column(
        children: [
          _permRow(
            'Root SU Silent Installer',
            r?.root == true ? 'Active (instant pm install + auto overlay grant)' : 'Standard user mode (uses system APK installer)',
            r?.root == true,
            () async {
              final ok = await ClonerBridge.grantRootPermissions();
              widget.onSnack(ok ? 'Root privileges granted!' : 'Root SU not available on device', error: !ok);
              widget.onRefresh();
            },
          ),
          const Divider(color: CyberColors.border, height: 18),
          _permRow(
            'Draw Over Other Apps',
            r?.overlay == true ? 'Enabled (floating title bars & resize active)' : 'Required for floating Roblox windows',
            r?.overlay == true,
            () async {
              await ClonerBridge.requestOverlayPermission();
              widget.onRefresh();
            },
          ),
          const Divider(color: CyberColors.border, height: 18),
          _permRow(
            'All Files Storage Access',
            r?.allFiles == true ? 'Enabled (can browse /sdcard/Download & /Delta)' : 'Tap to grant storage APK browsing',
            r?.allFiles == true,
            () async {
              await ClonerBridge.requestAllFilesPermission();
              widget.onRefresh();
            },
          ),
          if (r != null) ...[
            const Divider(color: CyberColors.border, height: 18),
            Row(
              children: [
                const Icon(Icons.folder_special_rounded, color: CyberColors.cyan, size: 18),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    '/sdcard/Delta: ${r.deltaExists ? "Present" : "Not Created"} • Autoexecute: ${r.autoexecCount} • Workspace: ${r.workspaceCount}',
                    style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.5),
                  ),
                ),
              ],
            ),
          ],
        ],
      ),
    );
  }

  Widget _permRow(String title, String sub, bool granted, Future<void> Function() onTap) {
    return Row(
      children: [
        Icon(
          granted ? Icons.check_circle_rounded : Icons.warning_amber_rounded,
          color: granted ? CyberColors.emerald : CyberColors.amber,
          size: 20,
        ),
        const SizedBox(width: 10),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(title, style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w700, fontSize: 13)),
              Text(sub, style: const TextStyle(color: CyberColors.textMuted, fontSize: 11)),
            ],
          ),
        ),
        TextButton(
          onPressed: onTap,
          child: Text(granted ? 'Re-check' : 'Grant', style: const TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w800)),
        ),
      ],
    );
  }
}
