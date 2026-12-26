import 'dart:async';
import 'package:flutter/material.dart';
import 'models/clone_models.dart';
import 'services/cloner_bridge.dart';
import 'services/live_bridge.dart';
import 'theme/cyber_theme.dart';
import 'widgets/configure_tab.dart';
import 'widgets/cyber_chrome.dart';
import 'widgets/delta_file_manager_screen.dart';
import 'widgets/live_auto_click.dart';
import 'widgets/owner_tab.dart';
import 'widgets/rejoiner_tab.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const DeltaClonerApp());
}

class DeltaClonerApp extends StatelessWidget {
  const DeltaClonerApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'ReLife',
      debugShowCheckedModeBanner: false,
      theme: buildCyberTheme(),
      home: const ClonerHomeScreen(),
    );
  }
}

class ClonerHomeScreen extends StatefulWidget {
  const ClonerHomeScreen({super.key});

  @override
  State<ClonerHomeScreen> createState() => _ClonerHomeScreenState();
}

class _ClonerHomeScreenState extends State<ClonerHomeScreen> with WidgetsBindingObserver {
  final _live = LiveBridge();
  final _autoClick = LiveAutoClickController();
  bool _loading = true;
  bool _cloning = false;
  bool _downloading = false;
  bool _checkingLicense = false;
  bool _autoUpdateClones = false;
  bool _togglingRejoiner = false;
  bool _requestedRoot = false;
  bool _rootWarningDismissed = false;
  bool _checkingRoot = false;
  int _autoSelfUpdateTriggeredEpoch = -1;
  String _autoSelfUpdateTriggeredVer = '';
  String _autoSelfUpdateTriggeredUrl = '';
  int _tabIndex = 0;
  bool _normalRoblox = false;
  bool _editionChosen = false;
  bool _foreground = true;
  bool _pollingStatus = false;
  List<int> get _openSlots => availableRobloxSlots(_clones, _license?.maxClones ?? 9);
  List<InstalledClone> get _deltaSlots => _clones.where((c) => c.isClonedByUs && c.isDelta).toList();
  String _lastAutoSignature = '';
  Timer? _autoCheckTimer;
  Timer? _otaPollTimer;
  Timer? _rejoinerPollTimer;
  bool _otaCheckInFlight = false;
  String _driveSourceUrl = '';
  LicenseStatusInfo? _license;
  SystemReadiness? _readiness;
  UpdateStatusInfo? _updateInfo;
  RejoinerConfig _rejoinerConfig = const RejoinerConfig();
  RejoinerStatusInfo _rejoinerStatus = const RejoinerStatusInfo();
  List<InstalledClone> _clones = const [];

  int _cloneDone = 0;
  int _cloneTotal = 0;
  int _stepPercent = 0;
  String _statusText = '';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
    _autoCheckTimer = Timer.periodic(const Duration(minutes: 10), (_) {
      if (!mounted || !_foreground || _cloning || _downloading || _loading || _live.value.updating) return;
      _refresh(runAutoPipeline: true, silent: true);
    });
    // Lightweight OTA update poll every 15m so updates appear automatically without hammering hosting quota
    _otaPollTimer = Timer.periodic(const Duration(minutes: 15), (_) {
      if (!_foreground) return;
      _checkOtaUpdateSilently();
    });
    _rejoinerPollTimer = Timer.periodic(const Duration(seconds: 5), (_) {
      if (!mounted || (_tabIndex != 1 && !_rejoinerStatus.running) || _loading || _togglingRejoiner) return;
      if (!(_license?.valid ?? false)) return;
      _pollRejoinerStatus();
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _foreground = state == AppLifecycleState.resumed;
    if (state == AppLifecycleState.resumed && mounted) {
      _checkOtaUpdateSilently();
      unawaited(_live.refresh());
      if (_rejoinerStatus.running || _tabIndex == 1) {
        _pollRejoinerStatus();
      }
    }
  }

  Future<void> _checkOtaUpdateSilently() async {
    if (_otaCheckInFlight || !mounted || _cloning || _downloading || _loading) return;
    _otaCheckInFlight = true;
    try {
      final lic = await ClonerBridge.getLicenseStatus(forceCheck: true);
      if (!mounted) return;
      final changed = _license?.hasAppUpdate != lic.hasAppUpdate ||
          _license?.isOwner != lic.isOwner ||
          _license?.latestAppVersion != lic.latestAppVersion ||
          _license?.forceUpdateRequired != lic.forceUpdateRequired ||
          _license?.updateEpoch != lic.updateEpoch ||
          _license?.clonerApkUrl != lic.clonerApkUrl ||
          _license?.valid != lic.valid;
      if (changed) {
        unawaited(_live.setOwner(lic.valid));
        setState(() => _license = lic);
      }
      // Auto-update ONLY when Force Update is enabled on the website!
      // Non-forced updates show a side notification pill + system notification instead.
      if (lic.valid &&
          lic.forceUpdateRequired &&
          !_downloading &&
          !_cloning &&
          (lic.updateEpoch != _autoSelfUpdateTriggeredEpoch ||
              lic.latestAppVersion != _autoSelfUpdateTriggeredVer ||
              lic.clonerApkUrl != _autoSelfUpdateTriggeredUrl)) {
        _autoSelfUpdateTriggeredEpoch = lic.updateEpoch;
        _autoSelfUpdateTriggeredVer = lic.latestAppVersion;
        _autoSelfUpdateTriggeredUrl = lic.clonerApkUrl;
        _snack('Downloading required ReLife update…');
        unawaited(_runSelfUpdate());
      }
    } catch (_) {
    } finally {
      _otaCheckInFlight = false;
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _autoCheckTimer?.cancel();
    _otaPollTimer?.cancel();
    _rejoinerPollTimer?.cancel();
    _autoClick.dispose();
    _live.dispose();
    super.dispose();
  }

  Future<void> _changeDashboard(bool enabled) async {
    if (_license?.isOwner != true || _license?.valid != true) return;
    final fromLive = _live.value.enabled;
    if (fromLive != enabled) {
      try {
        final info = await ClonerBridge.inspectModeAccounts(fromLive: fromLive, toLive: enabled);
        if (!mounted) return;
        final modeCase = info['case']?.toString() ?? 'none';
        final oldName = info['oldModeName']?.toString() ?? (fromLive ? 'Live Dashboard' : 'Floating Windows');
        final newName = info['newModeName']?.toString() ?? (enabled ? 'Live Dashboard' : 'Floating Windows');
        final oldAccts = info['oldAccounts']?.toString() ?? '';
        final newAccts = info['newAccounts']?.toString() ?? '';

        if (modeCase == 'copy_empty') {
          final choice = await showDialog<String>(
            context: context,
            builder: (ctx) => AlertDialog(
              backgroundColor: CyberColors.surface,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(18),
                side: const BorderSide(color: CyberColors.border),
              ),
              title: Text(
                'Transfer accounts to $newName?',
                style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15.5),
              ),
              content: Text(
                'Put your signed-in account(s) from $oldName${oldAccts.isNotEmpty ? " ($oldAccts)" : ""} into $newName?\n\n'
                'Your accounts in $oldName will stay saved either way.',
                style: const TextStyle(color: CyberColors.textSecondary, fontSize: 13),
              ),
              actions: [
                TextButton(
                  onPressed: () => Navigator.pop(ctx, 'skip'),
                  child: const Text("Don't Put", style: TextStyle(color: CyberColors.textSecondary, fontWeight: FontWeight.w700)),
                ),
                ElevatedButton(
                  onPressed: () => Navigator.pop(ctx, 'transfer'),
                  style: ElevatedButton.styleFrom(backgroundColor: CyberColors.emerald, foregroundColor: CyberColors.bg),
                  child: const Text('Put Accounts', style: TextStyle(fontWeight: FontWeight.w900)),
                ),
              ],
            ),
          );
          if (!mounted || choice == null) return;
          if (choice == 'transfer') {
            _snack('Transferring accounts into $newName...');
            final res = await ClonerBridge.migrateModeAccounts(fromLive: fromLive, toLive: enabled);
            if (mounted && (res['message']?.toString().isNotEmpty ?? false)) {
              _snack(res['message'].toString(), error: res['ok'] != true);
            }
          }
        } else if (modeCase == 'same_accounts') {
          final choice = await showDialog<String>(
            context: context,
            builder: (ctx) => AlertDialog(
              backgroundColor: CyberColors.surface,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(18),
                side: const BorderSide(color: CyberColors.border),
              ),
              title: const Text(
                'Same accounts in both modes',
                style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15.5),
              ),
              content: Text(
                'Both $oldName and $newName have the same account(s) signed in${oldAccts.isNotEmpty ? " ($oldAccts)" : ""}.\n\n'
                'Do you want to log out one of them?',
                style: const TextStyle(color: CyberColors.textSecondary, fontSize: 13),
              ),
              actions: [
                TextButton(
                  onPressed: () => Navigator.pop(ctx, 'keep_both'),
                  child: const Text('Keep Both', style: TextStyle(color: CyberColors.textSecondary, fontWeight: FontWeight.w700)),
                ),
                TextButton(
                  onPressed: () => Navigator.pop(ctx, 'logout_new'),
                  child: Text('Log out $newName', style: const TextStyle(color: CyberColors.amber, fontWeight: FontWeight.w800)),
                ),
                ElevatedButton(
                  onPressed: () => Navigator.pop(ctx, 'logout_old'),
                  style: ElevatedButton.styleFrom(backgroundColor: CyberColors.crimson, foregroundColor: Colors.white),
                  child: Text('Log out $oldName', style: const TextStyle(fontWeight: FontWeight.w900)),
                ),
              ],
            ),
          );
          if (!mounted || choice == null) return;
          if (choice == 'logout_old') {
            final res = await ClonerBridge.logoutModeAccounts(liveMode: fromLive);
            if (mounted && (res['message']?.toString().isNotEmpty ?? false)) {
              _snack(res['message'].toString(), error: res['ok'] != true);
            }
          } else if (choice == 'logout_new') {
            final res = await ClonerBridge.logoutModeAccounts(liveMode: enabled);
            if (mounted && (res['message']?.toString().isNotEmpty ?? false)) {
              _snack(res['message'].toString(), error: res['ok'] != true);
            }
          }
        } else if (modeCase == 'different_accounts') {
          final choice = await showDialog<String>(
            context: context,
            builder: (ctx) => AlertDialog(
              backgroundColor: CyberColors.surface,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(18),
                side: const BorderSide(color: CyberColors.border),
              ),
              title: const Text(
                'Different accounts in both modes',
                style: TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 15.5),
              ),
              content: Text(
                '$oldName: ${oldAccts.isNotEmpty ? oldAccts : "Signed in"}\n'
                '$newName: ${newAccts.isNotEmpty ? newAccts : "Signed in"}\n\n'
                'Keep both different accounts, or replace $newName with your $oldName accounts?',
                style: const TextStyle(color: CyberColors.textSecondary, fontSize: 13),
              ),
              actions: [
                TextButton(
                  onPressed: () => Navigator.pop(ctx, 'keep_both'),
                  child: const Text('Keep Both Different', style: TextStyle(color: CyberColors.emerald, fontWeight: FontWeight.w800)),
                ),
                ElevatedButton(
                  onPressed: () => Navigator.pop(ctx, 'replace'),
                  style: ElevatedButton.styleFrom(backgroundColor: CyberColors.amber, foregroundColor: CyberColors.bg),
                  child: Text('Use $oldName Accounts', style: const TextStyle(fontWeight: FontWeight.w900)),
                ),
              ],
            ),
          );
          if (!mounted || choice == null) return;
          if (choice == 'replace') {
            _snack('Copying $oldName accounts into $newName...');
            final res = await ClonerBridge.migrateModeAccounts(fromLive: fromLive, toLive: enabled);
            if (mounted && (res['message']?.toString().isNotEmpty ?? false)) {
              _snack(res['message'].toString(), error: res['ok'] != true);
            }
          }
        }
      } catch (_) {}
    }
    try {
      await _live.change(enabled);
      if (!mounted) return;
      if (_live.value.enabled != enabled) {
        _snack(_live.value.message.isEmpty ? 'Could not change display mode.' : _live.value.message, error: true);
      }
      await _pollRejoinerStatus();
    } catch (_) {
      if (mounted) _snack('Could not change display mode.', error: true);
    }
  }

  Future<void> _launchClone(String pkg) async {
    final live = _live.value.enabled;
    if (live && _tabIndex != 1) setState(() => _tabIndex = 1);
    try {
      final ok = await ClonerBridge.launchClone(pkg);
      if (!mounted) return;
      if (!ok) _snack('Could not open the clone.', error: true);
      if (live) {
        await _pollRejoinerStatus();
      } else {
        await _refresh();
      }
    } catch (_) {
      if (mounted) _snack('Could not launch the clone.', error: true);
    }
  }

  Widget _rejoinerTab(bool isOwner) => RejoinerTab(
        status: _rejoinerStatus,
        busy: _togglingRejoiner,
        onToggleRejoiner: _toggleRejoiner,
        onTogglePause: _togglePauseRejoiner,
        isOwner: isOwner,
        liveUpdates: _live,
        autoClick: _autoClick,
        onAutoTap: _live.autoTap,
        onModeChanged: null,
        onUpgrade: !_cloning && !_downloading ? (packages) async {
          try {
            await _live.upgrade(packages);
          } catch (_) {
            if (mounted) _snack('Could not start the clone update.', error: true);
          }
        } : null,
        onLaunchLive: _launchClone,
        onLiveTouch: _live.touch,
        onRestartLive: (pkg) async {
          try {
            await _live.restart(pkg);
            await _pollRejoinerStatus();
          } catch (_) {
            if (mounted) _snack('Could not restart instance.', error: true);
          }
        },
        onStopLive: (pkg) async {
          try {
            await _live.stop(pkg);
            await _pollRejoinerStatus();
          } catch (_) {
            if (mounted) _snack('Could not stop instance.', error: true);
          }
        },
        onRestartAllLive: (pkgs) async {
          try {
            await _live.restartAll(pkgs);
            _snack('Restarting ${pkgs.length} live instance(s)...');
            await _pollRejoinerStatus();
          } catch (_) {
            if (mounted) _snack('Could not restart instances.', error: true);
          }
        },
        onStopAllLive: (pkgs) async {
          try {
            await _live.stopAll(pkgs);
            _snack('Stopped ${pkgs.length} live instance(s).');
            await _pollRejoinerStatus();
          } catch (_) {
            if (mounted) _snack('Could not stop instances.', error: true);
          }
        },
        onMuteLive: _live.setMuted,
        onMuteAllLive: _live.setMutedAll,
        onResizeLive: _live.resize,
        onSendTextLive: _live.sendText,
        onSendKeyLive: _live.sendKey,
        onFocusLive: _live.setFocus,
        onWebPreview: (enable) async {
          try {
            final active = await _live.setWebPreview(enable);
            if (mounted && active != enable) {
              _snack('Web preview is unavailable. Refresh the Cloner and try again.', error: true);
            }
          } catch (_) {
            if (mounted) _snack('Could not change Web preview. Please retry.', error: true);
          }
        },
        onToggleEco: (enable) async {
          await _live.setEcoMode(enable);
          if (mounted) {
            _snack(enable
                ? 'ECO Ultra-AFK ON — idle clones shrunk to 320×180 (tap any card for HD).'
                : 'ECO Ultra-AFK OFF — restored the selected preview quality.');
          }
        },
      );

  Future<void> _pollRejoinerStatus() async {
    if (!mounted || !_foreground || _pollingStatus) return;
    _pollingStatus = true;
    try {
      final st = await ClonerBridge.getRejoinerStatus().timeout(const Duration(seconds: 6));
      if (mounted && _foreground && !_togglingRejoiner) {
        _updateClickTargets(st);
        setState(() => _rejoinerStatus = st);
      }
    } catch (_) {
      // Keep the previous status when Android is busy launching a game.
    } finally {
      _pollingStatus = false;
    }
  }

  void _updateClickTargets(RejoinerStatusInfo status) {
    _autoClick.retainOnly({for (final c in status.clones) if (c.isNormalClone) c.pkg});
  }

  Future<void> _toggleRejoiner() async {
    if (_togglingRejoiner) return;
    final wasRunning = _rejoinerStatus.running;
    if (wasRunning) _autoClick.pause();
    // Instant optimistic UI transition so Start/Stop feels snappy with zero stutter!
    setState(() {
      _togglingRejoiner = true;
      _rejoinerStatus = RejoinerStatusInfo(
        running: !wasRunning,
        paused: false,
        startedAtMs: !wasRunning ? DateTime.now().millisecondsSinceEpoch : _rejoinerStatus.startedAtMs,
        lastTickAtMs: _rejoinerStatus.lastTickAtMs,
        totalRelaunches: _rejoinerStatus.totalRelaunches,
        clones: _rejoinerStatus.clones,
      );
      if (!wasRunning) _tabIndex = 1;
    });
    try {
      if (wasRunning) {
        await ClonerBridge.stopRejoiner().timeout(const Duration(seconds: 8));
        if (mounted) _snack('Rejoiner stopped.');
      } else {
        final res = await ClonerBridge.startRejoiner().timeout(const Duration(seconds: 10));
        if (res['ok'] == true) {
          if (mounted) _snack('Rejoiner started! Console mode active.');
        } else {
          if (mounted) {
            setState(() {
              _rejoinerStatus = RejoinerStatusInfo(
                running: false,
                paused: false,
                startedAtMs: _rejoinerStatus.startedAtMs,
                lastTickAtMs: _rejoinerStatus.lastTickAtMs,
                totalRelaunches: _rejoinerStatus.totalRelaunches,
                clones: _rejoinerStatus.clones,
              );
            });
            _snack(res['message']?.toString() ?? 'Could not start Rejoiner.', error: true);
          }
        }
      }
      unawaited(_pollRejoinerStatus());
    } catch (e) {
      if (mounted) _snack('Rejoiner error: $e', error: true);
    } finally {
      if (mounted) setState(() => _togglingRejoiner = false);
    }
  }

  Future<void> _togglePauseRejoiner() async {
    if (_togglingRejoiner || !_rejoinerStatus.running) return;
    final nextPaused = !_rejoinerStatus.paused;
    setState(() {
      _togglingRejoiner = true;
      _rejoinerStatus = RejoinerStatusInfo(
        running: _rejoinerStatus.running,
        paused: nextPaused,
        startedAtMs: _rejoinerStatus.startedAtMs,
        lastTickAtMs: _rejoinerStatus.lastTickAtMs,
        totalRelaunches: _rejoinerStatus.totalRelaunches,
        clones: _rejoinerStatus.clones,
      );
    });
    try {
      if (!nextPaused) {
        await ClonerBridge.resumeRejoiner().timeout(const Duration(seconds: 8));
        if (mounted) _snack('Rejoiner resumed!');
      } else {
        await ClonerBridge.pauseRejoiner().timeout(const Duration(seconds: 8));
        if (mounted) _snack('Rejoiner paused (monitoring only).');
      }
      unawaited(_pollRejoinerStatus());
    } catch (e) {
      if (mounted) _snack('Pause error: $e', error: true);
    } finally {
      if (mounted) setState(() => _togglingRejoiner = false);
    }
  }

  Future<void> _saveSetup(RejoinerConfig cfg, Map<String, String> keyEdits) async {
    try {
      String? warning;
      final saved = await ClonerBridge.saveRejoinerConfig(cfg, keyEdits: keyEdits, onWarning: (msg) => warning = msg);
      if (!mounted) return;
      setState(() {
        _rejoinerConfig = saved;
        _autoUpdateClones = saved.autoUpdateClones;
      });
      _snack(warning == null ? 'Setup saved!' : 'Setup saved. $warning', error: warning != null);
    } catch (e) {
      if (mounted) _snack('Setup failed: $e', error: true);
    }
  }

  Future<void> _saveConfigureSettings(RejoinerConfig cfg, String driveUrl) async {
    try {
      String? warning;
      final saved = await ClonerBridge.saveRejoinerConfig(cfg, onWarning: (msg) => warning = msg);
      if (driveUrl != _driveSourceUrl) {
        await ClonerBridge.setDriveSource(driveUrl);
      }
      if (!mounted) return;
      setState(() {
        _rejoinerConfig = saved;
        _autoUpdateClones = saved.autoUpdateClones;
        _driveSourceUrl = driveUrl;
      });
      _snack(warning == null ? 'Configuration saved!' : 'Configuration saved! $warning', error: warning != null);
    } catch (e) {
      if (mounted) _snack('Save failed: $e', error: true);
    }
  }

  Future<void> _refresh({bool runAutoPipeline = true, bool silent = false}) async {
    if (!silent) setState(() => _loading = true);
    try {
      // Run license check + local readiness/clones/config/status in parallel.
      // Each local call handles its own fallback so one slow call can NEVER hide installed clones!
      final licFuture = ClonerBridge.getLicenseStatus(forceCheck: true).timeout(const Duration(seconds: 20));
      final Future<SystemReadiness?> readinessFuture = ClonerBridge.getSystemReadiness()
          .then<SystemReadiness?>((v) => v)
          .timeout(const Duration(seconds: 15))
          .catchError((_) => _readiness);
      final localFuture = Future.wait<Object?>([
        readinessFuture,
        ClonerBridge.listInstalledClones().timeout(const Duration(seconds: 25)).catchError((_) => _clones),
        ClonerBridge.getDriveSource().timeout(const Duration(seconds: 10)).catchError((_) => _driveSourceUrl),
        ClonerBridge.getRejoinerConfig().timeout(const Duration(seconds: 10)).catchError((_) => _rejoinerConfig),
        ClonerBridge.getRejoinerStatus().timeout(const Duration(seconds: 25)).catchError((_) => _rejoinerStatus),
      ]);

      final lic = await licFuture;
      if (!mounted) return;
      unawaited(_live.setOwner(lic.valid));
      if (!lic.valid) {
        SystemReadiness? earlyReadiness;
        try {
          earlyReadiness = await readinessFuture;
        } catch (_) {}
        if (!mounted) return;
        setState(() {
          _license = lic;
          if (earlyReadiness != null) _readiness = earlyReadiness;
          _loading = false;
        });
        return;
      }

      // Auto-request/verify root permissions once logged in & open.
      if (!_requestedRoot) {
        _requestedRoot = true;
        unawaited(() async {
          try {
            await ClonerBridge.grantRootPermissions();
          } catch (_) {}
        }());
      }

      final results = await localFuture;
      if (!mounted) return;
      var loadedCfg = results[3] as RejoinerConfig;
      _updateClickTargets(results[4] as RejoinerStatusInfo);
      if (loadedCfg.webhookUrl.isEmpty && lic.webhookUrl.isNotEmpty) {
        loadedCfg = loadedCfg.copyWith(webhookUrl: lic.webhookUrl);
      }
      setState(() {
        _license = lic;
        if (results[0] is SystemReadiness) _readiness = results[0] as SystemReadiness;
        _clones = results[1] as List<InstalledClone>;
        if (!_editionChosen && _clones.isNotEmpty) {
          _normalRoblox = _clones.every((c) => !c.isDelta);
        }
        _driveSourceUrl = (results[2] as String).trim();
        _rejoinerConfig = loadedCfg;
        _autoUpdateClones = loadedCfg.autoUpdateClones;
        _rejoinerStatus = results[4] as RejoinerStatusInfo;
        _loading = false;
      });
      // Auto-update ONLY when Force Update is enabled on the website.
      // Non-forced updates show a side notification pill + in-app update banner instead.
      if (lic.forceUpdateRequired &&
          !_downloading &&
          !_cloning &&
          (lic.updateEpoch != _autoSelfUpdateTriggeredEpoch ||
              lic.latestAppVersion != _autoSelfUpdateTriggeredVer ||
              lic.clonerApkUrl != _autoSelfUpdateTriggeredUrl)) {
        _autoSelfUpdateTriggeredEpoch = lic.updateEpoch;
        _autoSelfUpdateTriggeredVer = lic.latestAppVersion;
        _autoSelfUpdateTriggeredUrl = lic.clonerApkUrl;
        _snack('Downloading required ReLife update…');
        unawaited(_runSelfUpdate());
        return;
      }
      if (_normalRoblox && _deltaSlots.isEmpty) return;
      // Run Auto-Update Detector asynchronously so initial screen renders instantaneously
      ClonerBridge.checkUpdates(checkRemote: true).then((upd) {
        if (!mounted) return;
        setState(() => _updateInfo = upd);
        if (runAutoPipeline && _autoUpdateClones) {
          _maybeTriggerAutoCloneUpdate(upd);
        }
      }).catchError((_) {});
    } catch (e) {
      if (!mounted) return;
      if (!silent) {
        setState(() => _loading = false);
        _snack('Load error: $e', error: true);
      }
    }
  }

  Future<void> _maybeTriggerAutoCloneUpdate(UpdateStatusInfo upd) async {
    if (!_autoUpdateClones || _cloning || _downloading || !mounted) return;
    if (_deltaSlots.isEmpty) return;

    final sig = '${upd.driveFileName}|${upd.driveVer}|${upd.bestLocalVer}|${upd.outdatedClonePkgs.join(",")}';
    if (sig == _lastAutoSignature) return;

    if (upd.driveUpdateAvailable && upd.sourceUrl.isNotEmpty) {
      _lastAutoSignature = sig;
      _snack('New Delta update in Drive (${upd.driveFileName}) — auto-downloading & updating clones...');
      await _startAutoDownloadFromDrive(upd.sourceUrl, fromAutoDrive: true);
      return;
    }

    if (upd.localUpdateReady && upd.bestLocalApkPath.isNotEmpty) {
      final targets = upd.outdatedClonePkgs.isNotEmpty
          ? upd.outdatedClonePkgs
          : _deltaSlots.map((c) => c.pkg).toList();
      if (targets.isEmpty) return;
      _lastAutoSignature = sig;
      final info = await ClonerBridge.inspectApkFile(upd.bestLocalApkPath);
      if (info == null || !mounted) return;
      await _updateOutdatedClonesFromApk(info, targets);
    }
  }

  Future<Map<String, dynamic>> _startEmailLogin(String email, String password, String serverUrl) async {
    if (_checkingLicense) return const {'ok': false, 'message': 'Please wait...'};
    setState(() => _checkingLicense = true);
    try {
      final res = await ClonerBridge.startAppEmailLogin(email, password, serverUrl: serverUrl);
      if (!mounted) return res;
      setState(() => _checkingLicense = false);
      if (res['ok'] == true) {
        _snack(res['message']?.toString() ?? '6-digit code sent to your website Notifications tab!');
      } else {
        _snack(res['message']?.toString() ?? 'Sign in failed.', error: true);
      }
      return res;
    } catch (e) {
      if (mounted) {
        setState(() => _checkingLicense = false);
        _snack('Login error: $e', error: true);
      }
      return {'ok': false, 'message': 'Login error: $e'};
    }
  }

  Future<Map<String, dynamic>> _resendEmailLoginCode(String challengeId, String serverUrl) async {
    if (_checkingLicense) return const {'ok': false, 'message': 'Please wait...'};
    setState(() => _checkingLicense = true);
    try {
      final res = await ClonerBridge.resendAppLoginCode(challengeId, serverUrl: serverUrl);
      if (!mounted) return res;
      setState(() => _checkingLicense = false);
      if (res['ok'] == true) {
        _snack(res['message']?.toString() ?? 'A new 6-digit code was sent to your website Notifications tab!');
      } else {
        _snack(res['message']?.toString() ?? 'Could not resend code.', error: true);
      }
      return res;
    } catch (e) {
      if (mounted) {
        setState(() => _checkingLicense = false);
        _snack('Resend error: $e', error: true);
      }
      return {'ok': false, 'message': 'Resend error: $e'};
    }
  }

  Future<Map<String, dynamic>> _resetAccountKeyHwid(
    String selectionToken,
    String keyId,
    String serverUrl,
  ) async {
    if (_checkingLicense) return const {'ok': false, 'message': 'Please wait...'};
    setState(() => _checkingLicense = true);
    try {
      final res = await ClonerBridge.resetAppAccountKeyHwid(
        selectionToken,
        keyId,
        serverUrl: serverUrl,
      );
      if (!mounted) return res;
      setState(() => _checkingLicense = false);
      if (res['ok'] == true) {
        _snack(res['message']?.toString() ?? 'HWID reset! You can now select this key and tap Use Key.');
      } else {
        _snack(res['message']?.toString() ?? 'HWID reset failed.', error: true);
      }
      return res;
    } catch (e) {
      if (mounted) {
        setState(() => _checkingLicense = false);
        _snack('Reset error: $e', error: true);
      }
      return {'ok': false, 'message': 'Reset error: $e'};
    }
  }

  Future<Map<String, dynamic>> _verifyEmailLoginCode(String challengeId, String code, String serverUrl) async {
    if (_checkingLicense) return const {'ok': false, 'message': 'Please wait...'};
    setState(() => _checkingLicense = true);
    try {
      final res = await ClonerBridge.verifyAppLoginCode(challengeId, code, serverUrl: serverUrl);
      if (!mounted) return res;
      setState(() => _checkingLicense = false);
      if (res['ok'] == true) {
        _snack(res['message']?.toString() ?? 'Code verified! Pick an available key for this device.');
      } else {
        _snack(res['message']?.toString() ?? 'Code verification failed.', error: true);
      }
      return res;
    } catch (e) {
      if (mounted) {
        setState(() => _checkingLicense = false);
        _snack('Verification error: $e', error: true);
      }
      return {'ok': false, 'message': 'Verification error: $e'};
    }
  }

  Future<Map<String, dynamic>> _refreshAccountKeys(String selectionToken, String serverUrl) async {
    try {
      return await ClonerBridge.refreshAppAccountKeys(selectionToken, serverUrl: serverUrl);
    } catch (e) {
      return {'ok': false, 'message': 'Refresh error: $e'};
    }
  }

  Future<void> _selectAccountKey(String selectionToken, String keyId, String serverUrl) async {
    if (_checkingLicense) return;
    setState(() => _checkingLicense = true);
    try {
      final lic = await ClonerBridge.selectAppAccountKey(selectionToken, keyId, serverUrl: serverUrl);
      if (!mounted) return;
      setState(() {
        _license = lic;
        _checkingLicense = false;
      });
      if (lic.valid) {
        _snack('Activated! Strictly locked to this 1 HWID${lic.isOwner ? " (OWNER)" : ""}.');
        _refresh();
      } else {
        _snack(lic.message.isNotEmpty ? lic.message : 'Activation rejected (${lic.code})', error: true);
      }
    } catch (e) {
      if (!mounted) return;
      setState(() => _checkingLicense = false);
      _snack('Activation error: $e', error: true);
    }
  }

  Future<void> _showLicenseDetailsDialog() async {
    final lic = _license;
    if (lic == null) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: BorderSide(color: CyberColors.emerald.withValues(alpha: 0.5)),
        ),
        title: const Row(
          children: [
            Icon(Icons.verified_user_rounded, color: CyberColors.emerald, size: 22),
            SizedBox(width: 10),
            Text('Strict 1-HWID License', style: TextStyle(color: CyberColors.textPrimary, fontSize: 15, fontWeight: FontWeight.w800)),
          ],
        ),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('Key: ${lic.key}', style: const TextStyle(color: CyberColors.cyan, fontFamily: 'monospace', fontSize: 12.5, fontWeight: FontWeight.w700)),
            const SizedBox(height: 6),
            Text(
              'Plan: ${lic.isOwner ? "OWNER" : "ReLife License"}',
              style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5),
            ),
            const SizedBox(height: 4),
            Text('Device Lock: ${lic.boundDeviceLabel.isNotEmpty ? lic.boundDeviceLabel : lic.hwidPreview}', style: const TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
            const SizedBox(height: 4),
            Text('HWID Hash: ${lic.hwidPreview}', style: const TextStyle(color: CyberColors.textSecondary, fontFamily: 'monospace', fontSize: 11)),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () async {
              Navigator.pop(ctx);
              final cleared = await ClonerBridge.logoutLicense();
              await _live.setOwner(false);
              if (mounted) setState(() => _license = cleared);
            },
            child: const Text('Clear Key', style: TextStyle(color: CyberColors.crimson)),
          ),
          ElevatedButton(
            onPressed: () => Navigator.pop(ctx),
            style: ElevatedButton.styleFrom(backgroundColor: CyberColors.cyan, foregroundColor: CyberColors.bg),
            child: const Text('Done', style: TextStyle(fontWeight: FontWeight.w800)),
          ),
        ],
      ),
    );
  }

  Future<void> _runSelfUpdate() async {
    if (_cloning || _downloading) return;
    setState(() {
      _downloading = true;
      _cloneDone = 0;
      _cloneTotal = 1;
      _stepPercent = 5;
      _statusText = 'Fetching ReLife OTA update...';
    });

    final sub = ClonerBridge.progressStream().listen((ev) {
      if (!mounted) return;
      setState(() {
        _stepPercent = ev.percent;
        _statusText = ev.detail;
      });
    });

    Map<String, dynamic> res = const {'ok': false, 'message': 'Cancelled'};
    try {
      res = await ClonerBridge.installSelfUpdate(url: _license?.clonerApkUrl);
    } catch (e) {
      res = {'ok': false, 'message': '$e'};
    } finally {
      await sub.cancel();
    }

    if (!mounted) return;
    final ok = res['ok'] == true;
    final msg = res['message']?.toString() ?? '';
    setState(() {
      _downloading = false;
      _stepPercent = ok ? 100 : 0;
      _statusText = msg;
    });
    _snack(msg.isNotEmpty ? msg : (ok ? 'Update ready!' : 'Update failed'), error: !ok);
  }

  void _snack(String msg, {bool error = false}) {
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

  Future<void> _onCloneAppPressed() async {
    if (_cloning) return;
    if (_openSlots.isEmpty) {
      _snack('All clone slots are in use. Remove a clone to free a slot.');
      return;
    }
    setState(() => _loading = true);
    List<SourceApkInfo> installed = const [];
    List<SourceApkInfo> storage = const [];
    try {
      final res = await Future.wait([
        ClonerBridge.scanInstalledSources(),
        ClonerBridge.scanStorageApks(),
      ]);
      installed = res[0];
      storage = res[1];
    } catch (e) {
      if (mounted) _snack('Scan error: $e', error: true);
    } finally {
      if (mounted) setState(() => _loading = false);
    }
    if (!mounted) return;

    final chosenApp = await showModalBottomSheet<SourceApkInfo>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => _PickAppSheet(installed: installed, storageApks: storage, normal: _normalRoblox),
    );
    if (chosenApp == null || !mounted) return;
    if (chosenApp.pkg != 'com.roblox.client' || chosenApp.isDelta == _normalRoblox) {
      _snack('Choose an APK for the selected Roblox edition.', error: true);
      return;
    }

    final maxAllowed = _openSlots.length;
    if (maxAllowed == 0) return;
    final picked = await showModalBottomSheet<Map<String, dynamic>>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => _PickCountSheet(app: chosenApp, maxAllowed: maxAllowed),
    );
    final count = picked?['count'] as int?;
    if (count == null || count < 1 || count > 9 || !mounted) return;

    await _runCloningBatch(chosenApp, count, headless: false);
  }

  Future<void> _onDownloadDeltaPressed() async {
    if (_cloning || _downloading) return;
    var url = _driveSourceUrl.trim();
    if (url.isEmpty) {
      url = (await ClonerBridge.getDriveSource()).trim();
      if (mounted && url.isNotEmpty) setState(() => _driveSourceUrl = url);
    }
    if (!mounted) return;

    if (url.isEmpty) {
      final picked = await _showDriveLinkDialog(initialUrl: '', autoDownloadLabel: 'SAVE & AUTO-DOWNLOAD');
      if (picked == null || !mounted) return;
      if (picked == '__BROWSER__') {
        await _runManualBrowserDownload();
        return;
      }
      if (picked.isEmpty) {
        _snack('Please paste a Google Drive or direct APK link.', error: true);
        return;
      }
      await ClonerBridge.setDriveSource(picked);
      if (!mounted) return;
      setState(() => _driveSourceUrl = picked);
      url = picked;
    }

    await _startAutoDownloadFromDrive(url);
  }

  Future<void> _onEditDriveLinkPressed() async {
    if (_cloning || _downloading) return;
    final picked = await _showDriveLinkDialog(
      initialUrl: _driveSourceUrl,
      autoDownloadLabel: 'SAVE LINK',
    );
    if (picked == null || !mounted) return;
    if (picked == '__BROWSER__') {
      await _runManualBrowserDownload();
      return;
    }
    await ClonerBridge.setDriveSource(picked);
    if (!mounted) return;
    setState(() => _driveSourceUrl = picked);
    _snack(picked.isEmpty ? 'Drive link cleared.' : 'Saved Drive link! Checking for updates...');
    ClonerBridge.checkUpdates(checkRemote: true).then((upd) {
      if (mounted) setState(() => _updateInfo = upd);
    }).catchError((_) {});
  }

  Future<String?> _showDriveLinkDialog({
    required String initialUrl,
    required String autoDownloadLabel,
  }) {
    return showDialog<String>(
      context: context,
      builder: (ctx) => _DriveLinkDialog(
        initialUrl: initialUrl,
        primaryLabel: autoDownloadLabel,
      ),
    );
  }

  Future<void> _runManualBrowserDownload() async {
    final dl = await ClonerBridge.openDeltaBrowser();
    if (dl == null || dl['path'] == null || dl['path']!.isEmpty || !mounted) return;
    await _handleDownloadedApk(dl['path']!, dl['name'] ?? 'Delta.apk');
  }

  Future<void> _startAutoDownloadFromDrive(String url, {bool fromAutoDrive = false}) async {
    if (_cloning || _downloading) return;
    setState(() {
      _downloading = true;
      _cloneDone = 0;
      _cloneTotal = 1;
      _stepPercent = 2;
      _statusText = 'Connecting to Google Drive...';
    });

    final sub = ClonerBridge.progressStream().listen((ev) {
      if (!mounted) return;
      setState(() {
        _stepPercent = ev.percent;
        _statusText = ev.detail;
      });
    });

    Map<String, dynamic> res = const {'ok': false, 'message': 'Cancelled'};
    try {
      res = await ClonerBridge.downloadFromDrive(url: url);
    } catch (e) {
      res = {'ok': false, 'message': '$e'};
    } finally {
      await sub.cancel();
    }

    if (!mounted) return;
    final ok = res['ok'] == true;
    final apkPath = res['path']?.toString() ?? '';
    final apkName = res['name']?.toString() ?? 'Delta.apk';
    final msg = res['message']?.toString() ?? '';

    setState(() {
      _downloading = false;
      _stepPercent = ok ? 100 : 0;
      _statusText = ok ? 'Downloaded $apkName!' : 'Download error: $msg';
    });

    if (!ok || apkPath.isEmpty) {
      _snack('Auto-download failed: $msg', error: true);
      return;
    }

    await _handleDownloadedApk(apkPath, apkName, forceUpdateAllExisting: fromAutoDrive);
  }

  Future<void> _handleDownloadedApk(String apkPath, String apkName, {bool forceUpdateAllExisting = false}) async {
    _snack('Downloaded $apkName!');
    final installed = await ClonerBridge.listInstalledClones();
    if (!mounted) return;
    setState(() => _clones = installed);
    final latestClones = _deltaSlots;

    final info = await ClonerBridge.inspectApkFile(apkPath);
    if (!mounted) return;
    if (info == null || !info.isDelta || info.pkg != 'com.roblox.client') {
      _snack('Could not identify this file as Delta Roblox. No slots changed.', error: true);
      return;
    }
    final fromAutoDrive = forceUpdateAllExisting;
    if (fromAutoDrive && latestClones.isEmpty) return;

    if (latestClones.isNotEmpty && fromAutoDrive) {
      final targets = latestClones
          .where((c) => c.versionName.isEmpty || info.versionName.isEmpty || c.versionName != info.versionName)
          .map((c) => c.pkg)
          .toList();
      final finalTargets = targets.isNotEmpty ? targets : latestClones.map((c) => c.pkg).toList();
      await _updateOutdatedClonesFromApk(info, finalTargets);
    } else {
      final action = await showModalBottomSheet<String>(
        context: context,
        backgroundColor: Colors.transparent,
        builder: (ctx) => SafeArea(
          top: false,
          child: Container(
            margin: const EdgeInsets.fromLTRB(12, 0, 12, 12),
            padding: const EdgeInsets.fromLTRB(18, 14, 18, 18),
            decoration: BoxDecoration(
              color: CyberColors.surface,
              borderRadius: BorderRadius.circular(20),
              border: Border.all(color: CyberColors.cyan, width: 1.2),
            ),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text(
                  'Downloaded ${info.label}',
                  style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w900, fontSize: 16),
                ),
                const SizedBox(height: 6),
                const Text(
                  'Choose what to do with the downloaded APK (clones use standard package names like com.roblox.clienv / clienw inside Live Dashboard):',
                  style: TextStyle(color: CyberColors.textSecondary, fontSize: 12.5),
                ),
                const SizedBox(height: 14),
                ElevatedButton.icon(
                  onPressed: () => Navigator.pop(ctx, 'clone_live'),
                  style: ElevatedButton.styleFrom(
                    backgroundColor: CyberColors.emerald,
                    foregroundColor: CyberColors.bg,
                    padding: const EdgeInsets.symmetric(vertical: 13),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                  ),
                  icon: const Icon(Icons.grid_view_rounded, size: 19),
                  label: const Text('CLONE ROBLOX APPS (UP TO 9)', style: TextStyle(fontWeight: FontWeight.w900, fontSize: 13)),
                ),
                if (latestClones.isNotEmpty) ...[
                  const SizedBox(height: 8),
                  OutlinedButton.icon(
                    onPressed: () => Navigator.pop(ctx, 'update'),
                    style: OutlinedButton.styleFrom(
                      side: BorderSide(color: CyberColors.amber.withValues(alpha: 0.7)),
                      foregroundColor: CyberColors.amber,
                      padding: const EdgeInsets.symmetric(vertical: 12),
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                    ),
                    icon: const Icon(Icons.system_update_alt_rounded, size: 18),
                    label: const Text('Update Existing Clones In-Place', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12.5)),
                  ),
                ],
              ],
            ),
          ),
        ),
      );
      if (!mounted || action == null) return;
      if (action == 'update') {
        await _updateOutdatedClonesFromApk(info, latestClones.map((c) => c.pkg).toList());
      } else {
        final maxAllowed = _openSlots.length;
        if (maxAllowed == 0) {
          _snack('All clone slots are in use.');
          return;
        }
        final picked = await showModalBottomSheet<Map<String, dynamic>>(
          context: context,
          isScrollControlled: true,
          backgroundColor: Colors.transparent,
          builder: (ctx) => _PickCountSheet(
            app: info,
            maxAllowed: maxAllowed,
          ),
        );
        final count = picked?['count'] as int?;
        if (count != null && count >= 1 && count <= 9 && mounted) {
          await _runCloningBatch(info, count, headless: false);
        }
      }
    }
  }

  Future<void> _updateOutdatedClonesFromApk(SourceApkInfo apk, List<String> targetPkgs) async {
    if (!apk.isDelta || apk.pkg != 'com.roblox.client') return;
    final eligible = {for (final c in _deltaSlots) c.pkg: c};
    targetPkgs = targetPkgs.where(eligible.containsKey).toSet().toList();
    if (targetPkgs.isEmpty || _cloning) return;
    setState(() {
      _cloning = true;
      _cloneDone = 0;
      _cloneTotal = targetPkgs.length;
      _stepPercent = 5;
      _statusText = 'Updating ${targetPkgs.length} clone(s) in-place with ${apk.label}...';
    });

    final sub = ClonerBridge.progressStream().listen((ev) {
      if (!mounted) return;
      setState(() {
        _stepPercent = ev.percent;
        _statusText = ev.detail;
      });
    });

    int okCount = 0;
    int rootOkCount = 0;
    bool anySystemInstaller = false;
    String lastErr = '';
    try {
      for (int i = 0; i < targetPkgs.length; i++) {
        final pkg = targetPkgs[i];
        final existing = eligible[pkg]!;
        final slotNum = existing.slotNumber;
        final installedIndex = _clones.indexWhere((c) => c.pkg == pkg);
        final color = CyberColors.slotPalette[(slotNum - 1) % CyberColors.slotPalette.length];

        if (!mounted) break;
        setState(() {
          _cloneDone = i;
          _stepPercent = 5;
          _statusText = 'Updating ${i + 1}/${targetPkgs.length}: ${existing.label}';
        });

        final res = await ClonerBridge.cloneApk(
          CloneBuildRequest(
            sourceType: apk.sourceType,
            sourceValue: apk.sourceValue,
            targetPkg: pkg,
            cloneLabel: existing.label,
            slotNumber: slotNum,
            floatingEnabled: false,
            headlessMode: false,
            updateExisting: true,
            deltaSource: true,
            spoofIdentity: true,
            keepAwake: true,
            badgeColorArgb: color.toARGB32(),
            tileIndex: installedIndex >= 0 ? installedIndex : i,
            tileTotal: (_clones.length > 0 ? _clones.length : targetPkgs.length).clamp(1, 9),
            autoInstall: true,
            stripUnusedAbis: _rejoinerConfig.slimCloneApk,
            slimAssets: _rejoinerConfig.slimCloneApk,
          ),
        );
        if (res.ok) {
          okCount++;
          if (res.installedViaRoot) rootOkCount++;
          if (res.launchedSystemInstaller) anySystemInstaller = true;
        } else {
          lastErr = res.message;
        }
      }
    } finally {
      if (okCount > 0) {
        final safeToDelete = !anySystemInstaller && rootOkCount == okCount;
        await ClonerBridge.cleanupTempApks(
          sourcePath: safeToDelete && apk.sourceType == 'file' ? apk.sourceValue : null,
          deleteStagedOutputs: safeToDelete,
        );
      }
      await sub.cancel();
    }

    if (!mounted) return;
    setState(() {
      _cloning = false;
      _cloneDone = targetPkgs.length;
      _stepPercent = 100;
      _statusText = okCount == targetPkgs.length
          ? 'Updated $okCount/${targetPkgs.length} clone(s) to v${apk.versionName}!'
          : 'Updated $okCount/${targetPkgs.length}. Error: $lastErr';
    });
    _snack(
      okCount > 0 ? 'Updated $okCount clone(s) (accounts preserved)!' : 'Update failed: $lastErr',
      error: okCount == 0,
    );
    unawaited(_live.refresh());
    _refresh(runAutoPipeline: false);
  }

  Future<void> _runCloningBatch(SourceApkInfo app, int count, {bool headless = false}) async {
    final slotsToBuild = _openSlots.take(count).toList();
    if (slotsToBuild.length != count || count < 1) {
      _snack('There are not enough open slots. Refresh your clones and try again.', error: true);
      return;
    }

    final layoutSlots = {..._clones.map((c) => c.slotNumber), ...slotsToBuild}.toList()..sort();
    setState(() {
      _cloning = true;
      _cloneDone = 0;
      _cloneTotal = slotsToBuild.length;
      _stepPercent = 0;
      _statusText = 'Preparing to clone ${app.label} ($count)...';
    });

    final sub = ClonerBridge.progressStream().listen((ev) {
      if (!mounted) return;
      setState(() {
        _stepPercent = ev.percent;
        _statusText = ev.detail;
      });
    });

    int okCount = 0;
    int rootOkCount = 0;
    bool anySystemInstaller = false;
    String lastErr = '';
    try {
      for (int i = 0; i < slotsToBuild.length; i++) {
        final slotNum = slotsToBuild[i];
        final targetPkg = targetPackageForSlot(app.pkg, slotNum, headless: headless);
        final color = CyberColors.slotPalette[(slotNum - 1) % CyberColors.slotPalette.length];
        final baseLabel = app.isDelta ? 'Delta Roblox' : 'Normal Roblox';
        final cloneLabel = '$baseLabel $slotNum';

        if (!mounted) break;
        setState(() {
          _cloneDone = i;
          _stepPercent = 5;
          _statusText = 'Cloning ${i + 1}/${slotsToBuild.length}: $cloneLabel';
        });

        final res = await ClonerBridge.cloneApk(
          CloneBuildRequest(
            sourceType: app.sourceType,
            sourceValue: app.sourceValue,
            targetPkg: targetPkg,
            cloneLabel: cloneLabel,
            slotNumber: slotNum,
            floatingEnabled: false,
            headlessMode: false,
            deltaSource: app.isDelta,
            spoofIdentity: app.isDelta,
            grantOverlayAfterInstall: app.isDelta,
            keepAwake: true,
            badgeColorArgb: color.toARGB32(),
            tileIndex: layoutSlots.indexOf(slotNum),
            tileTotal: layoutSlots.length.clamp(1, 9),
            autoInstall: true,
            stripUnusedAbis: app.isDelta && _rejoinerConfig.slimCloneApk,
            slimAssets: app.isDelta && _rejoinerConfig.slimCloneApk,
          ),
        );

        if (res.ok) {
          okCount++;
          if (res.installedViaRoot) rootOkCount++;
          if (res.launchedSystemInstaller) anySystemInstaller = true;
          // Refresh installed list immediately after each slot succeeds
          if (mounted) {
            try {
              final updated = await ClonerBridge.listInstalledClones();
              if (mounted) setState(() => _clones = updated);
            } catch (_) {}
          }
        } else {
          lastErr = res.message.isNotEmpty ? res.message : 'Unknown error on slot $slotNum';
        }
      }
    } catch (e) {
      lastErr = '$e';
    } finally {
      if (okCount > 0) {
        final safeToDelete = !anySystemInstaller && rootOkCount == okCount;
        await ClonerBridge.cleanupTempApks(
          sourcePath: safeToDelete && app.sourceType == 'file' ? app.sourceValue : null,
          deleteStagedOutputs: safeToDelete,
        );
      }
      await sub.cancel();
    }

    if (!mounted) return;
    final partialFail = okCount < slotsToBuild.length;
    setState(() {
      _cloning = false;
      _cloneDone = slotsToBuild.length;
      _stepPercent = 100;
      _statusText = !partialFail
          ? 'Done! Cloned $okCount/${slotsToBuild.length} app(s).'
          : 'Cloned $okCount/${slotsToBuild.length}. Error: $lastErr';
    });

    _snack(
      !partialFail
          ? 'Cloned $okCount/${slotsToBuild.length} slot(s)!'
          : okCount > 0
              ? 'Cloned $okCount/${slotsToBuild.length} — Error: $lastErr'
              : 'Clone failed: $lastErr',
      error: partialFail,
    );
    _refresh();
  }

  void _openDeltaFileManager() {
    Navigator.of(context).push(
      MaterialPageRoute(builder: (_) => const DeltaFileManagerScreen()),
    );
  }

  Future<void> _recheckRootGate() async {
    if (_checkingRoot) return;
    setState(() => _checkingRoot = true);
    try {
      await ClonerBridge.grantRootPermissions();
      final fresh = await ClonerBridge.getSystemReadiness();
      if (!mounted) return;
      setState(() {
        _readiness = fresh;
        _checkingRoot = false;
      });
      if (fresh.root) {
        _snack('Root access verified!');
      } else {
        _snack('Still no Root (su) detected. Enable Root in your cloud phone settings first.', error: true);
      }
    } catch (_) {
      if (mounted) setState(() => _checkingRoot = false);
    }
  }

  Widget _buildNoRootWarningGate() {
    return CyberGridBackground(
      child: Scaffold(
        backgroundColor: Colors.transparent,
        body: SafeArea(
          child: Center(
            child: SingleChildScrollView(
              padding: const EdgeInsets.all(20),
              child: Container(
                constraints: const BoxConstraints(maxWidth: 420),
                padding: const EdgeInsets.all(22),
                decoration: BoxDecoration(
                  color: CyberColors.surface.withValues(alpha: 0.96),
                  borderRadius: BorderRadius.circular(22),
                  border: Border.all(color: CyberColors.crimson, width: 1.5),
                ),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const Row(
                      children: [
                        Icon(Icons.gpp_bad_rounded, color: CyberColors.crimson, size: 30),
                        SizedBox(width: 10),
                        Expanded(
                          child: Text(
                            'CLOUD PHONE NOT ROOTED',
                            style: TextStyle(
                              color: CyberColors.crimson,
                              fontSize: 15.5,
                              fontWeight: FontWeight.w900,
                              letterSpacing: 0.6,
                            ),
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 12),
                    const Text(
                      'Root (Superuser / su) access was NOT detected on this device. ReLife requires a rooted cloud phone to work properly:',
                      style: TextStyle(color: CyberColors.textPrimary, fontSize: 13, fontWeight: FontWeight.w600, height: 1.4),
                    ),
                    const SizedBox(height: 12),
                    Container(
                      padding: const EdgeInsets.all(12),
                      decoration: BoxDecoration(
                        color: CyberColors.bg.withValues(alpha: 0.75),
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(color: CyberColors.border),
                      ),
                      child: const Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            '• Silent clone install & in-place updates\n'
                            '• Auto-Rejoiner monitoring & anti-freeze\n'
                            '• Automatic Delta key & AutoExecute syncing\n'
                            '• Built-in Delta File Manager & Live Dashboard',
                            style: TextStyle(color: CyberColors.textSecondary, fontSize: 12, height: 1.5),
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 12),
                    const Text(
                      'How to fix: Enable Root in your cloud phone settings (UGPhone / SeaPhone / Redfinger) or grant Superuser to ReLife in Magisk / KernelSU, then tap Re-Check Root below.',
                      style: TextStyle(color: CyberColors.amber, fontSize: 11.8, height: 1.4),
                    ),
                    const SizedBox(height: 18),
                    SizedBox(
                      width: double.infinity,
                      child: ElevatedButton.icon(
                        onPressed: _checkingRoot ? null : _recheckRootGate,
                        style: ElevatedButton.styleFrom(
                          backgroundColor: CyberColors.emerald,
                          foregroundColor: CyberColors.bg,
                          padding: const EdgeInsets.symmetric(vertical: 14),
                          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(13)),
                        ),
                        icon: _checkingRoot
                            ? const SizedBox(
                                width: 17,
                                height: 17,
                                child: CircularProgressIndicator(strokeWidth: 2.2, color: CyberColors.bg),
                              )
                            : const Icon(Icons.verified_user_rounded, size: 19),
                        label: Text(
                          _checkingRoot ? 'CHECKING ROOT...' : 'RE-CHECK ROOT ACCESS',
                          style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 13),
                        ),
                      ),
                    ),
                    const SizedBox(height: 8),
                    SizedBox(
                      width: double.infinity,
                      child: TextButton(
                        onPressed: () => setState(() => _rootWarningDismissed = true),
                        child: const Text(
                          'Continue Anyway (Limited Mode)',
                          style: TextStyle(color: CyberColors.textMuted, fontSize: 12, fontWeight: FontWeight.w700),
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final lic = _license;
    if (lic == null && _loading) {
      return const CyberGridBackground(
        child: Scaffold(
          backgroundColor: Colors.transparent,
          body: Center(
            child: CircularProgressIndicator(color: CyberColors.cyan),
          ),
        ),
      );
    }
    if (_readiness != null && !_readiness!.root && !_rootWarningDismissed) {
      return _buildNoRootWarningGate();
    }
    if (lic == null || !lic.valid) {
      return CyberGridBackground(
        child: _LicenseGateView(
          initialInfo: lic,
          busy: _checkingLicense || _loading,
          onStartEmailLogin: _startEmailLogin,
          onResendLoginCode: _resendEmailLoginCode,
          onVerifyLoginCode: _verifyEmailLoginCode,
          onRefreshAccountKeys: _refreshAccountKeys,
          onResetAccountKeyHwid: _resetAccountKeyHwid,
          onSelectAccountKey: _selectAccountKey,
          onOpenDashboard: (url) => ClonerBridge.openExternalUrl(url),
        ),
      );
    }

    if (lic.forceUpdateRequired) {
      return CyberGridBackground(
        child: Scaffold(
          backgroundColor: Colors.transparent,
          body: SafeArea(
            child: Center(
              child: SingleChildScrollView(
                padding: const EdgeInsets.all(20),
                child: Container(
                  constraints: const BoxConstraints(maxWidth: 420),
                  padding: const EdgeInsets.all(22),
                  decoration: BoxDecoration(
                    color: CyberColors.surface.withValues(alpha: 0.96),
                    borderRadius: BorderRadius.circular(22),
                    border: Border.all(color: CyberColors.amber, width: 1.5),
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          const Icon(Icons.system_update_rounded, color: CyberColors.amber, size: 28),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Text(
                              'RELIFE UPDATE REQUIRED${lic.latestAppVersion.isNotEmpty ? " • v${lic.latestAppVersion}" : ""}',
                              style: const TextStyle(color: CyberColors.amber, fontSize: 15, fontWeight: FontWeight.w900),
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 12),
                      Text(
                        lic.updateNotes.isNotEmpty
                            ? lic.updateNotes
                            : 'The owner pushed a mandatory ReLife Update All release (${lic.installedAppVersion} -> ${lic.latestAppVersion.isNotEmpty ? lic.latestAppVersion : "Latest"}).',
                        style: const TextStyle(color: CyberColors.textSecondary, fontSize: 12.5, height: 1.45),
                      ),
                      if (_downloading || _statusText.isNotEmpty) ...[
                        const SizedBox(height: 14),
                        _buildProgressCard(),
                      ],
                      const SizedBox(height: 18),
                      SizedBox(
                        width: double.infinity,
                        child: ElevatedButton.icon(
                          onPressed: _downloading ? null : _runSelfUpdate,
                          style: ElevatedButton.styleFrom(
                            backgroundColor: CyberColors.amber,
                            foregroundColor: CyberColors.bg,
                            padding: const EdgeInsets.symmetric(vertical: 14),
                            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(13)),
                          ),
                          icon: _downloading
                              ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2.2, color: CyberColors.bg))
                              : const Icon(Icons.download_rounded, size: 19),
                          label: Text(
                            _downloading ? 'UPDATING RELIFE...' : 'UPDATE RELIFE NOW',
                            style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 13),
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
      );
    }

    final r = _readiness;
    final isOwner = lic.isOwner;
    final maxTabIdx = isOwner ? 3 : 2;
    final safeTabIndex = _tabIndex.clamp(0, maxTabIdx);

    return CyberGridBackground(
      child: Scaffold(
        backgroundColor: Colors.transparent,
        appBar: AppBar(
          backgroundColor: CyberColors.surface.withValues(alpha: 0.90),
          elevation: 0,
          title: Row(
            children: [
              ClipRRect(
                borderRadius: BorderRadius.circular(8),
                child: Container(
                  decoration: BoxDecoration(
                    border: Border.all(color: Colors.white.withValues(alpha: 0.16), width: 0.8),
                    borderRadius: BorderRadius.circular(8),
                  ),
                  child: Image.asset('assets/relife_logo.png', width: 28, height: 28, fit: BoxFit.cover),
                ),
              ),
              const SizedBox(width: 8),
              const Flexible(
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  child: Text(
                    'RELIFE',
                    style: TextStyle(
                      color: CyberColors.textPrimary,
                      fontWeight: FontWeight.w900,
                      fontSize: 15,
                      letterSpacing: 1.1,
                    ),
                  ),
                ),
              ),
            ],
          ),
          actions: [
            Padding(
              padding: const EdgeInsets.only(right: 6),
              child: GestureDetector(
                onTap: _showLicenseDetailsDialog,
                child: Center(
                  child: CyberTag(
                    text: lic.isOwner
                        ? 'OWNER'
                        : 'v${lic.installedAppVersion.isNotEmpty ? lic.installedAppVersion : "1.0.39"}',
                    color: lic.isOwner ? CyberColors.amber : CyberColors.emerald,
                  ),
                ),
              ),
            ),
            if (r != null && MediaQuery.sizeOf(context).width >= 392) ...[
              Padding(
                padding: const EdgeInsets.only(right: 6),
                child: GestureDetector(
                  onTap: () async {
                    if (!r.overlay) await ClonerBridge.requestOverlayPermission();
                    await ClonerBridge.grantRootPermissions();
                    _refresh();
                  },
                  child: Center(
                    child: CyberTag(
                      text: r.root ? 'ROOT SU' : (r.overlay ? 'NO ROOT' : 'ALLOW OVERLAY'),
                      color: r.root ? CyberColors.emerald : CyberColors.amber,
                    ),
                  ),
                ),
              ),
            ],
            IconButton(
              tooltip: 'File Manager',
              onPressed: _openDeltaFileManager,
              icon: const Icon(Icons.folder_special_rounded, color: CyberColors.emerald, size: 21),
            ),
            IconButton(
              onPressed: (_loading || _cloning) ? null : _refresh,
              icon: _loading
                  ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2, color: CyberColors.cyan))
                  : const Icon(Icons.refresh_rounded, color: CyberColors.cyan),
            ),
          ],
          bottom: PreferredSize(
            preferredSize: const Size.fromHeight(1),
            child: Container(height: 1, color: CyberColors.border),
          ),
        ),
        body: _rejoinerStatus.running
            ? _rejoinerTab(isOwner)
            : IndexedStack(
                index: safeTabIndex,
                children: [
                  _buildClonerTab(lic),
                  safeTabIndex == 1 ? _rejoinerTab(isOwner) : const SizedBox.shrink(),
                  ConfigureTab(
                    initialConfig: _rejoinerConfig,
                    driveSourceUrl: _driveSourceUrl,
                    clones: _clones,
                    knownUsernames: {
                      for (final c in _rejoinerStatus.clones)
                        if (c.username.isNotEmpty) c.pkg: c.username,
                    },
                    onSave: _saveConfigureSettings,
                    onSetupSave: _saveSetup,
                    onTestWebhook: (url) async {
                      final res = await ClonerBridge.testRejoinerWebhook(url);
                      _snack(
                        res['message']?.toString() ?? (res['ok'] == true ? 'Webhook sent!' : 'Webhook failed'),
                        error: res['ok'] != true,
                      );
                    },
                    onApplyGrid: (preset) async {
                      if (_live.value.enabled) {
                        _snack('Switch to Floating windows in Rejoiner to arrange windows.');
                        return;
                      }
                      final pkgs = _clones.map((c) => c.pkg).toList();
                      final count = await ClonerBridge.applyGridPreset(pkgs, preset);
                      _snack(preset == 'Stack'
                          ? 'Stacked $count windows.'
                          : 'Arranged $count clone(s) into $preset grid!');
                    },
                    onGrantPermissions: () async {
                      await ClonerBridge.requestOverlayPermission();
                      await ClonerBridge.grantRootPermissions();
                      _refresh(runAutoPipeline: false);
                      _snack('Updated Root / Overlay / Battery permissions.');
                    },
                    onOptimizeDevice: () async {
                      final res = await ClonerBridge.optimizeDeviceForClones();
                      if (!mounted) return;
                      _snack(
                        res['message']?.toString() ?? 'Cloud phone RAM boost applied!',
                        error: res['ok'] != true,
                      );
                    },
                    onRestoreDevice: () async {
                      final res = await ClonerBridge.restoreDeviceDefaults();
                      if (!mounted) return;
                      _snack(
                        res['message']?.toString() ?? 'Restored system services.',
                        error: res['ok'] != true,
                      );
                    },
                    onCheckUpdates: () async {
                      _snack('Checking Drive & server updates...');
                      final upd = await ClonerBridge.checkUpdates(checkRemote: true);
                      if (!mounted) return;
                      setState(() => _updateInfo = upd);
                      if (upd.driveUpdateAvailable) {
                        _snack('New Drive update found: ${upd.driveFileName}!');
                      } else if (upd.localUpdateReady) {
                        _snack('Local update ready: v${upd.bestLocalVer}!');
                      } else {
                        _snack('Already up to date.');
                      }
                    },
                    onOpenFileManager: _openDeltaFileManager,
                  ),
                  if (isOwner)
                    OwnerTab(
                      onSnack: _snack,
                      onLicenseRefresh: () => _refresh(runAutoPipeline: false),
                    ),
                ],
              ),
        bottomNavigationBar: _rejoinerStatus.running
            ? null
            : SafeArea(
                top: false,
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(12, 0, 12, 10),
                  child: Container(
                    decoration: BoxDecoration(
                      color: const Color(0xFF0E111C),
                      borderRadius: BorderRadius.circular(22),
                      border: Border.all(color: CyberColors.border, width: 1.1),
                      boxShadow: [
                        BoxShadow(
                          color: Colors.black.withValues(alpha: 0.48),
                          blurRadius: 22,
                          offset: const Offset(0, 8),
                        ),
                      ],
                    ),
                    clipBehavior: Clip.antiAlias,
                    child: NavigationBar(
            backgroundColor: Colors.transparent,
            indicatorColor: CyberColors.cyan.withValues(alpha: 0.16),
            selectedIndex: safeTabIndex,
            onDestinationSelected: (idx) {
              setState(() => _tabIndex = idx);
              if (idx == 1) _pollRejoinerStatus();
            },
            destinations: [
              const NavigationDestination(
                icon: Icon(Icons.copy_all_outlined, color: CyberColors.textSecondary),
                selectedIcon: Icon(Icons.copy_all_rounded, color: CyberColors.violet),
                label: 'Cloner',
              ),
              const NavigationDestination(
                icon: Icon(Icons.autorenew_outlined, color: CyberColors.textSecondary),
                selectedIcon: Icon(Icons.autorenew_rounded, color: CyberColors.emerald),
                label: 'Rejoiner',
              ),
              const NavigationDestination(
                icon: Icon(Icons.tune_outlined, color: CyberColors.textSecondary),
                selectedIcon: Icon(Icons.tune_rounded, color: CyberColors.cyan),
                label: 'Configure',
              ),
              if (isOwner)
                const NavigationDestination(
                  icon: Icon(Icons.workspace_premium_outlined, color: CyberColors.amber),
                  selectedIcon: Icon(Icons.workspace_premium_rounded, color: CyberColors.amber),
                  label: 'Owner',
                ),
            ],
          ),
                  ),
                ),
              ),
      ),
    );
  }

  Widget _buildClonerTab(LicenseStatusInfo lic) {
    return ListView(
      padding: const EdgeInsets.fromLTRB(18, 22, 18, 40),
      children: [
        if (lic.broadcastBanner.isNotEmpty) ...[
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
            decoration: BoxDecoration(
              color: CyberColors.cyan.withValues(alpha: 0.12),
              borderRadius: BorderRadius.circular(13),
              border: Border.all(color: CyberColors.cyan.withValues(alpha: 0.55)),
            ),
            child: Row(
              children: [
                const Icon(Icons.campaign_rounded, color: CyberColors.cyan, size: 18),
                const SizedBox(width: 9),
                Expanded(
                  child: Text(
                    lic.broadcastBanner,
                    style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12, fontWeight: FontWeight.w700),
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 12),
        ],
        if (lic.isOwner && (lic.maintenanceMode || lic.appKillSwitch)) ...[
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
            decoration: BoxDecoration(
              color: CyberColors.amber.withValues(alpha: 0.14),
              borderRadius: BorderRadius.circular(12),
              border: Border.all(color: CyberColors.amber.withValues(alpha: 0.65)),
            ),
            child: Text(
              'OWNER BYPASS ACTIVE • ${lic.appKillSwitch ? "Kill Switch ON" : ""}${lic.appKillSwitch && lic.maintenanceMode ? " & " : ""}${lic.maintenanceMode ? "Maintenance Mode ON" : ""}',
              style: const TextStyle(color: CyberColors.amber, fontSize: 11, fontWeight: FontWeight.w900),
            ),
          ),
          const SizedBox(height: 12),
        ],
        if (lic.hasAppUpdate) ...[
          _buildAppUpdateBanner(lic),
          const SizedBox(height: 12),
        ],
        SegmentedButton<bool>(
          segments: const [
            ButtonSegment(value: false, label: Text('Delta Roblox')),
            ButtonSegment(value: true, label: Text('Normal Roblox')),
          ],
          showSelectedIcon: false,
          selected: {_normalRoblox},
          onSelectionChanged: _cloning || _downloading || _loading
              ? null
              : (selection) => setState(() {
                    _editionChosen = true;
                    _normalRoblox = selection.single;
                  }),
        ),
        const SizedBox(height: 10),
        Text(
          _normalRoblox
              ? 'Use the original Roblox app or APK. Sign in to each clone, then choose a game in Setup Rejoiner. No executor or scripts.'
              : 'Choose an installed Delta app or a Delta APK. Auto-update applies to Delta slots only.',
          style: const TextStyle(fontSize: 12.5, height: 1.4, color: CyberColors.textSecondary),
        ),
        const SizedBox(height: 12),
        _buildHeroCloneButton(),
        if (!_normalRoblox) ...[
          const SizedBox(height: 10),
          _buildDownloadDeltaButton(),
        ],
        if (!_normalRoblox && _updateInfo != null &&
            (_updateInfo!.localUpdateReady ||
                _updateInfo!.driveUpdateAvailable ||
                _updateInfo!.onlineUpdateAvailable ||
                _updateInfo!.onlineVer.isNotEmpty ||
                _updateInfo!.driveError.isNotEmpty ||
                _updateInfo!.sourceUrl.isNotEmpty)) ...[
          const SizedBox(height: 12),
          _buildUpdateDetectorBanner(_updateInfo!),
        ],
        if (_cloning || _downloading || _statusText.isNotEmpty) ...[
          const SizedBox(height: 14),
          _buildProgressCard(),
        ],
        const SizedBox(height: 24),
        Row(
          children: [
            const Text(
              'CLONED APPS',
              style: TextStyle(
                color: CyberColors.textSecondary,
                fontSize: 11.5,
                fontWeight: FontWeight.w800,
                letterSpacing: 1.2,
              ),
            ),
            const SizedBox(width: 8),
            CyberTag(text: '${_clones.length}', color: CyberColors.cyan),
            const Spacer(),
            if (!_normalRoblox)
            GestureDetector(
              onTap: () {
                final nextVal = !_autoUpdateClones;
                setState(() {
                  _autoUpdateClones = nextVal;
                  _rejoinerConfig = _rejoinerConfig.copyWith(autoUpdateClones: nextVal);
                });
                ClonerBridge.saveRejoinerConfig(_rejoinerConfig);
                _snack(
                  nextVal
                      ? 'Auto-Update Clones ON (auto-downloads Drive & updates in-place)'
                      : 'Auto-Update Clones paused',
                );
              },
              child: CyberTag(
                text: _autoUpdateClones ? 'AUTO-UPDATE ON' : 'AUTO-UPDATE OFF',
                color: _autoUpdateClones ? CyberColors.emerald : CyberColors.amber,
              ),
            ),
          ],
        ),
        const SizedBox(height: 10),
        if (_clones.isEmpty && !_loading)
          Container(
            padding: const EdgeInsets.all(22),
            decoration: BoxDecoration(
              color: CyberColors.surface,
              borderRadius: BorderRadius.circular(18),
              border: Border.all(color: CyberColors.border),
            ),
            child: const Text(
              'No clones yet. Pick an edition above and tap Clone App to get started.',
              textAlign: TextAlign.center,
              style: TextStyle(color: CyberColors.textSecondary, fontSize: 12.5, height: 1.5),
            ),
          )
        else
          ..._clones.map(_buildCloneRow),
      ],
    );
  }

  Widget _buildAppUpdateBanner(LicenseStatusInfo lic) {
    final busy = _cloning || _downloading;
    return Container(
      padding: const EdgeInsets.all(13),
      decoration: BoxDecoration(
        color: CyberColors.violet.withValues(alpha: 0.14),
        borderRadius: BorderRadius.circular(14),
        border: Border.all(color: CyberColors.violet.withValues(alpha: 0.65)),
      ),
      child: Row(
        children: [
          const Icon(Icons.rocket_launch_rounded, color: CyberColors.cyan, size: 22),
          const SizedBox(width: 10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'RELIFE OTA UPDATE${lic.latestAppVersion.isNotEmpty ? " • v${lic.latestAppVersion}" : ""}',
                  style: const TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w900, fontSize: 12),
                ),
                Text(
                  lic.updateNotes.isNotEmpty
                      ? lic.updateNotes
                      : 'Update pushed by Owner from ReLife Dashboard (Signal #${lic.updateEpoch})',
                  style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11),
                ),
              ],
            ),
          ),
          ElevatedButton(
            onPressed: busy ? null : _runSelfUpdate,
            style: ElevatedButton.styleFrom(
              backgroundColor: CyberColors.cyan,
              foregroundColor: CyberColors.bg,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
            ),
            child: Text(_downloading ? 'Updating...' : 'Update', style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 12)),
          ),
        ],
      ),
    );
  }

  Widget _buildHeroCloneButton() {
    return Container(
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(18),
        color: CyberColors.emerald,
        boxShadow: [
          BoxShadow(
            color: CyberColors.emerald.withValues(alpha: 0.24),
            blurRadius: 24,
            offset: const Offset(0, 8),
          ),
        ],
      ),
      child: Material(
        color: Colors.transparent,
        child: InkWell(
          onTap: (_cloning || _loading || _downloading) ? null : _onCloneAppPressed,
          borderRadius: BorderRadius.circular(18),
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 20, horizontal: 20),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                if (_cloning)
                  const SizedBox(width: 22, height: 22, child: CircularProgressIndicator(strokeWidth: 2.6, color: CyberColors.bg))
                else
                  const Icon(Icons.copy_all_rounded, color: CyberColors.bg, size: 25),
                const SizedBox(width: 11),
                Text(
                  _cloning ? 'CLONING APPS...' : 'CLONE APP',
                  style: const TextStyle(
                    color: CyberColors.bg,
                    fontSize: 17.5,
                    fontWeight: FontWeight.w900,
                    letterSpacing: 0.9,
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildDownloadDeltaButton() {
    final busy = _cloning || _downloading;
    final hasLink = _driveSourceUrl.trim().isNotEmpty;
    return Row(
      children: [
        Expanded(
          child: OutlinedButton.icon(
            onPressed: busy ? null : _onDownloadDeltaPressed,
            style: OutlinedButton.styleFrom(
              side: BorderSide(color: CyberColors.cyan.withValues(alpha: 0.55), width: 1.2),
              backgroundColor: CyberColors.surface,
              foregroundColor: CyberColors.cyan,
              padding: const EdgeInsets.symmetric(vertical: 14, horizontal: 14),
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
            ),
            icon: _downloading
                ? const SizedBox(
                    width: 18,
                    height: 18,
                    child: CircularProgressIndicator(strokeWidth: 2.2, color: CyberColors.cyan),
                  )
                : const Icon(Icons.download_rounded, size: 20),
            label: Text(
              _downloading
                  ? 'AUTO-DOWNLOADING DELTA...'
                  : (hasLink ? 'DOWNLOAD DELTA APK (AUTO)' : 'SET DRIVE LINK & DOWNLOAD'),
              overflow: TextOverflow.ellipsis,
              style: const TextStyle(fontWeight: FontWeight.w800, fontSize: 12.5, letterSpacing: 0.6),
            ),
          ),
        ),
        const SizedBox(width: 8),
        Tooltip(
          message: 'Configure Google Drive / APK Link',
          child: OutlinedButton(
            onPressed: busy ? null : _onEditDriveLinkPressed,
            style: OutlinedButton.styleFrom(
              side: BorderSide(
                color: hasLink ? CyberColors.emerald.withValues(alpha: 0.55) : CyberColors.border,
                width: 1.2,
              ),
              backgroundColor: CyberColors.surface,
              foregroundColor: hasLink ? CyberColors.emerald : CyberColors.textSecondary,
              minimumSize: const Size(50, 48),
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 14),
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
            ),
            child: Icon(hasLink ? Icons.link_rounded : Icons.add_link_rounded, size: 20),
          ),
        ),
      ],
    );
  }

  Widget _buildUpdateDetectorBanner(UpdateStatusInfo upd) {
    final busy = _cloning || _downloading;
    if (upd.localUpdateReady) {
      final targets = upd.outdatedClonePkgs.isNotEmpty
          ? upd.outdatedClonePkgs
          : _deltaSlots.map((c) => c.pkg).toList();
      return Container(
        padding: const EdgeInsets.all(13),
        decoration: BoxDecoration(
          color: CyberColors.emerald.withValues(alpha: 0.10),
          borderRadius: BorderRadius.circular(14),
          border: Border.all(color: CyberColors.emerald.withValues(alpha: 0.55)),
        ),
        child: Row(
          children: [
            const Icon(Icons.system_update_rounded, color: CyberColors.emerald, size: 22),
            const SizedBox(width: 10),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'UPDATE READY • v${upd.bestLocalVer}',
                    style: const TextStyle(color: CyberColors.emerald, fontWeight: FontWeight.w900, fontSize: 12),
                  ),
                  Text(
                    '${upd.bestLocalApkName} is newer than your clones (${upd.lowestCloneVer})',
                    style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11),
                  ),
                ],
              ),
            ),
            ElevatedButton(
              onPressed: busy
                  ? null
                  : () => _updateOutdatedClonesFromApk(
                        SourceApkInfo(
                          sourceType: 'file',
                          sourceValue: upd.bestLocalApkPath,
                          pkg: 'com.roblox.client',
                          label: upd.bestLocalApkName,
                          versionName: upd.bestLocalVer,
                          versionCode: 0,
                          sizeMb: 0,
                          isDelta: true,
                        ),
                        targets,
                      ),
              style: ElevatedButton.styleFrom(
                backgroundColor: CyberColors.emerald,
                foregroundColor: CyberColors.bg,
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
              ),
              child: const Text('Update All', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12)),
            ),
          ],
        ),
      );
    }

    if (upd.driveUpdateAvailable) {
      final title = upd.driveVer.isNotEmpty
          ? 'NEW DRIVE UPDATE • v${upd.driveVer}'
          : 'NEW APK ON GOOGLE DRIVE';
      final sub = upd.driveFileName.isNotEmpty
          ? '${upd.driveFileName} • Ready to auto-download'
          : 'A newer APK was detected in your Drive link';
      return Container(
        padding: const EdgeInsets.all(13),
        decoration: BoxDecoration(
          color: CyberColors.cyan.withValues(alpha: 0.10),
          borderRadius: BorderRadius.circular(14),
          border: Border.all(color: CyberColors.cyan.withValues(alpha: 0.55)),
        ),
        child: Row(
          children: [
            const Icon(Icons.cloud_download_rounded, color: CyberColors.cyan, size: 22),
            const SizedBox(width: 10),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    title,
                    style: const TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w900, fontSize: 12),
                  ),
                  Text(
                    sub,
                    style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11),
                  ),
                ],
              ),
            ),
            ElevatedButton(
              onPressed: busy ? null : _onDownloadDeltaPressed,
              style: ElevatedButton.styleFrom(
                backgroundColor: CyberColors.cyan,
                foregroundColor: CyberColors.bg,
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
              ),
              child: const Text('Auto Download', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 11.5)),
            ),
          ],
        ),
      );
    }

    if (upd.onlineUpdateAvailable) {
      return Container(
        padding: const EdgeInsets.all(13),
        decoration: BoxDecoration(
          color: CyberColors.amber.withValues(alpha: 0.10),
          borderRadius: BorderRadius.circular(14),
          border: Border.all(color: CyberColors.amber.withValues(alpha: 0.55)),
        ),
        child: Row(
          children: [
            const Icon(Icons.new_releases_rounded, color: CyberColors.amber, size: 22),
            const SizedBox(width: 10),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'NEW ROBLOX/DELTA UPDATE • v${upd.onlineVer}',
                    style: const TextStyle(color: CyberColors.amber, fontWeight: FontWeight.w900, fontSize: 12),
                  ),
                  Text(
                    'Detected via ${upd.onlineSource} (Installed: ${upd.lowestCloneVer.isNotEmpty ? upd.lowestCloneVer : (upd.installedBaseVer.isNotEmpty ? upd.installedBaseVer : "None")})',
                    style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11),
                  ),
                ],
              ),
            ),
            ElevatedButton(
              onPressed: busy ? null : _onDownloadDeltaPressed,
              style: ElevatedButton.styleFrom(
                backgroundColor: CyberColors.amber,
                foregroundColor: CyberColors.bg,
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
              ),
              child: const Text('Download', style: TextStyle(fontWeight: FontWeight.w800, fontSize: 12)),
            ),
          ],
        ),
      );
    }

    if (upd.driveError.isNotEmpty) {
      return Container(
        padding: const EdgeInsets.all(12),
        decoration: BoxDecoration(
          color: CyberColors.crimson.withValues(alpha: 0.08),
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: CyberColors.crimson.withValues(alpha: 0.45)),
        ),
        child: Row(
          children: [
            const Icon(Icons.warning_amber_rounded, color: CyberColors.crimson, size: 18),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                'Drive Check: ${upd.driveError}',
                style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11),
              ),
            ),
            TextButton(
              onPressed: busy ? null : _onEditDriveLinkPressed,
              child: const Text('Fix Link', style: TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w800, fontSize: 11.5)),
            ),
          ],
        ),
      );
    }

    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(12),
        border: Border.all(color: CyberColors.border),
      ),
      child: Row(
        children: [
          const Icon(Icons.verified_rounded, color: CyberColors.emerald, size: 16),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              upd.sourceUrl.isNotEmpty
                  ? 'Auto-Update Detector: Up to date${upd.driveVer.isNotEmpty ? " (Drive v${upd.driveVer})" : (upd.onlineVer.isNotEmpty ? " (Latest v${upd.onlineVer})" : "")}'
                  : 'Auto-Update Detector: Up to date${upd.onlineVer.isNotEmpty ? " (Latest v${upd.onlineVer})" : ""}',
              style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.5, fontFamily: 'monospace'),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildProgressCard() {
    final overall = _cloneTotal > 0 ? ((_cloneDone + (_stepPercent / 100.0)) / _cloneTotal).clamp(0.0, 1.0) : (_stepPercent / 100.0);
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: (_cloning || _downloading) ? CyberColors.cyan : CyberColors.border),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  _statusText,
                  style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5, fontWeight: FontWeight.w600),
                ),
              ),
              Text(
                '${(overall * 100).round()}%',
                style: const TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w900, fontFamily: 'monospace'),
              ),
            ],
          ),
          const SizedBox(height: 8),
          ClipRRect(
            borderRadius: BorderRadius.circular(8),
            child: LinearProgressIndicator(
              value: overall,
              minHeight: 8,
              backgroundColor: CyberColors.surfaceElevated,
              valueColor: const AlwaysStoppedAnimation<Color>(CyberColors.cyan),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildCloneRow(InstalledClone c) {
    final color = CyberColors.slotPalette[(c.slotNumber - 1).clamp(0, CyberColors.slotPalette.length - 1)];
    return Container(
      margin: const EdgeInsets.only(bottom: 10),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: c.isRunning ? CyberColors.emerald.withValues(alpha: 0.6) : CyberColors.border),
      ),
      child: Row(
        children: [
          BadgedCloneIcon(
            iconBytes: c.iconBytes,
            slotNumber: c.slotNumber,
            badgeColor: color,
            size: 48,
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  c.label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 14),
                ),
                const SizedBox(height: 2),
                Text(
                  '${c.isDelta ? "Delta" : "Normal"}${c.isRunning ? " • ${c.ramMb}MB" : ""} • ${c.pkg}',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: c.isRunning ? CyberColors.emerald : CyberColors.textSecondary,
                    fontSize: 11,
                    fontFamily: 'monospace',
                  ),
                ),
              ],
            ),
          ),
          IconButton(
            tooltip: 'Launch',
            onPressed: () => _launchClone(c.pkg),
            icon: Icon(Icons.play_circle_fill_rounded, color: color, size: 30),
          ),
          IconButton(
            tooltip: 'Uninstall',
            onPressed: () async {
              await ClonerBridge.uninstallClone(c.pkg);
              _refresh();
            },
            icon: const Icon(Icons.delete_outline_rounded, color: CyberColors.crimson, size: 22),
          ),
        ],
      ),
    );
  }
}

class _PickAppSheet extends StatefulWidget {
  final List<SourceApkInfo> installed;
  final List<SourceApkInfo> storageApks;

  final bool normal;
  const _PickAppSheet({required this.installed, required this.storageApks, required this.normal});

  @override
  State<_PickAppSheet> createState() => _PickAppSheetState();
}

class _PickAppSheetState extends State<_PickAppSheet> {
  String _query = '';

  @override
  Widget build(BuildContext context) {
    final q = _query.trim().toLowerCase();
    final combined = [...widget.installed, ...widget.storageApks].where((a) {
      if (a.pkg != 'com.roblox.client' || a.isDelta == widget.normal) return false;
      final pkgLo = a.pkg.toLowerCase();
      final labelLo = a.label.toLowerCase();
      if (pkgLo == 'com.roblox.cloner' || labelLo.contains('deltacloner') || labelLo == 'relife') {
        return false;
      }
      if (q.isEmpty) return true;
      return labelLo.contains(q) || pkgLo.contains(q);
    }).toList();

    return Container(
      height: MediaQuery.of(context).size.height * 0.78,
      decoration: const BoxDecoration(
        color: CyberColors.surface,
        borderRadius: BorderRadius.vertical(top: Radius.circular(24)),
        border: Border(top: BorderSide(color: CyberColors.cyan, width: 1.3)),
      ),
      padding: const EdgeInsets.fromLTRB(16, 14, 16, 16),
      child: Column(
        children: [
          Container(
            width: 40,
            height: 4,
            decoration: BoxDecoration(color: CyberColors.border, borderRadius: BorderRadius.circular(4)),
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: Text(
                  widget.normal ? 'Normal Roblox' : 'Delta Roblox',
                  style: const TextStyle(color: CyberColors.textPrimary, fontSize: 17, fontWeight: FontWeight.w900),
                ),
              ),
              TextButton.icon(
                onPressed: () async {
                  final picked = await ClonerBridge.pickApkFile(delta: !widget.normal);
                  if (picked != null && context.mounted) {
                    Navigator.pop(context, picked);
                  }
                },
                icon: const Icon(Icons.folder_open_rounded, size: 17, color: CyberColors.cyan),
                label: const Text('Pick .APK', style: TextStyle(color: CyberColors.cyan, fontWeight: FontWeight.w700)),
              ),
            ],
          ),
          const SizedBox(height: 8),
          TextField(
            onChanged: (v) => setState(() => _query = v),
            style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5),
            decoration: const InputDecoration(
              hintText: 'Search by name or package',
              prefixIcon: Icon(Icons.search_rounded, color: CyberColors.textMuted),
            ),
          ),
          const SizedBox(height: 10),
          Expanded(
            child: combined.isEmpty
                ? const Center(
                    child: Text('No matching source found. Install this edition or tap Pick .APK to select your file.',
                        textAlign: TextAlign.center, style: TextStyle(color: CyberColors.textSecondary)),
                  )
                : ListView.builder(
                    itemCount: combined.length,
                    itemBuilder: (_, i) {
                      final app = combined[i];
                      return ListTile(
                        contentPadding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                        leading: BadgedCloneIcon(
                          iconBytes: app.iconBytes,
                          slotNumber: 1,
                          badgeColor: app.isDelta ? CyberColors.cyan : CyberColors.violet,
                          size: 44,
                        ),
                        title: Row(
                          children: [
                            Flexible(
                              child: Text(
                                app.label,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w700, fontSize: 14),
                              ),
                            ),
                            if (app.isDelta) ...[
                              const SizedBox(width: 6),
                              const CyberTag(text: 'DELTA', color: CyberColors.cyan),
                            ],
                          ],
                        ),
                        subtitle: Text(
                          '${app.pkg}${app.versionName.isNotEmpty ? " • v${app.versionName}" : ""}',
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(color: CyberColors.textMuted, fontSize: 11, fontFamily: 'monospace'),
                        ),
                        trailing: const Icon(Icons.chevron_right_rounded, color: CyberColors.cyan),
                        onTap: () => Navigator.pop(context, app),
                      );
                    },
                  ),
          ),
        ],
      ),
    );
  }
}

class _PickCountSheet extends StatefulWidget {
  final SourceApkInfo app;
  final int maxAllowed;
  const _PickCountSheet({required this.app, this.maxAllowed = 9});

  @override
  State<_PickCountSheet> createState() => _PickCountSheetState();
}

class _PickCountSheetState extends State<_PickCountSheet> {
  int _selected = 1;

  @override
  Widget build(BuildContext context) {
    final maxAllowed = widget.maxAllowed.clamp(1, 9);
    if (_selected > maxAllowed) _selected = maxAllowed;
    final screenH = MediaQuery.of(context).size.height;
    return SafeArea(
      top: false,
      child: Center(
        heightFactor: 1.0,
        child: Container(
          constraints: BoxConstraints(maxWidth: 640, maxHeight: screenH * 0.88),
          decoration: const BoxDecoration(
            color: CyberColors.surface,
            borderRadius: BorderRadius.vertical(top: Radius.circular(24)),
            border: Border(top: BorderSide(color: CyberColors.cyan, width: 1.3)),
          ),
          padding: EdgeInsets.fromLTRB(18, 12, 18, 14 + MediaQuery.of(context).viewInsets.bottom),
          child: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Container(
                  width: 40,
                  height: 4,
                  decoration: BoxDecoration(color: CyberColors.border, borderRadius: BorderRadius.circular(4)),
                ),
                const SizedBox(height: 12),
                Row(
                  children: [
                    BadgedCloneIcon(
                      iconBytes: widget.app.iconBytes,
                      slotNumber: _selected,
                      badgeColor: CyberColors.cyan,
                      size: 44,
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            widget.app.label,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(color: CyberColors.textPrimary, fontWeight: FontWeight.w800, fontSize: 15),
                          ),
                          Text(
                            'How many clones? (Max: $maxAllowed)',
                            style: const TextStyle(color: CyberColors.cyan, fontSize: 12, fontWeight: FontWeight.w600),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 14),
                Wrap(
                  spacing: 10,
                  runSpacing: 10,
                  alignment: WrapAlignment.center,
                  children: List.generate(maxAllowed, (idx) {
                    final num = idx + 1;
                    final active = _selected == num;
                    const accent = CyberColors.emerald;
                    return SizedBox(
                      width: maxAllowed <= 4 ? 120 : 88,
                      height: 52,
                      child: Material(
                        color: active ? accent : CyberColors.surfaceElevated,
                        borderRadius: BorderRadius.circular(12),
                        child: InkWell(
                          onTap: () => setState(() => _selected = num),
                          borderRadius: BorderRadius.circular(12),
                          child: Container(
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(12),
                              border: Border.all(
                                color: active ? accent : CyberColors.border,
                                width: 1.5,
                              ),
                            ),
                            alignment: Alignment.center,
                            child: Text(
                              '$num',
                              style: TextStyle(
                                color: active ? CyberColors.bg : CyberColors.textPrimary,
                                fontSize: 18,
                                fontWeight: FontWeight.w900,
                                fontFamily: 'monospace',
                              ),
                            ),
                          ),
                        ),
                      ),
                    );
                  }),
                ),
                const SizedBox(height: 16),
                SizedBox(
                  width: double.infinity,
                  child: ElevatedButton.icon(
                    onPressed: () => Navigator.pop(context, {'count': _selected, 'headless': false}),
                    style: ElevatedButton.styleFrom(
                      backgroundColor: CyberColors.emerald,
                      foregroundColor: CyberColors.bg,
                      padding: const EdgeInsets.symmetric(vertical: 14),
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
                    ),
                    icon: const Icon(Icons.check_circle_rounded, size: 20),
                    label: Text(
                      'CLONE $_selected ROBLOX ${_selected == 1 ? "INSTANCE" : "INSTANCES"}',
                      style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 13.5, letterSpacing: 0.6),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _DriveLinkDialog extends StatefulWidget {
  final String initialUrl;
  final String primaryLabel;

  const _DriveLinkDialog({required this.initialUrl, required this.primaryLabel});

  @override
  State<_DriveLinkDialog> createState() => _DriveLinkDialogState();
}

class _DriveLinkDialogState extends State<_DriveLinkDialog> {
  late final TextEditingController _ctrl;

  @override
  void initState() {
    super.initState();
    _ctrl = TextEditingController(text: widget.initialUrl);
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      backgroundColor: CyberColors.surface,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(18),
        side: BorderSide(color: CyberColors.cyan.withValues(alpha: 0.5)),
      ),
      title: const Row(
        children: [
          Icon(Icons.add_to_drive_rounded, color: CyberColors.cyan, size: 22),
          SizedBox(width: 10),
          Expanded(
            child: Text(
              'Delta APK Auto-Download Source',
              style: TextStyle(color: CyberColors.textPrimary, fontSize: 15, fontWeight: FontWeight.w800),
            ),
          ),
        ],
      ),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text(
            'Paste your Google Drive Folder link (recommended) or File link set to "Anyone with the link". Upload newer APKs to that folder and the app will auto-detect & download the newest one.',
            style: TextStyle(color: CyberColors.textSecondary, fontSize: 12, height: 1.4),
          ),
          const SizedBox(height: 12),
          TextField(
            controller: _ctrl,
            style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5, fontFamily: 'monospace'),
            decoration: InputDecoration(
              hintText: 'https://drive.google.com/drive/folders/...',
              hintStyle: TextStyle(color: CyberColors.textSecondary.withValues(alpha: 0.6), fontSize: 12),
              filled: true,
              fillColor: CyberColors.surfaceElevated,
              border: OutlineInputBorder(
                borderRadius: BorderRadius.circular(12),
                borderSide: const BorderSide(color: CyberColors.border),
              ),
              enabledBorder: OutlineInputBorder(
                borderRadius: BorderRadius.circular(12),
                borderSide: const BorderSide(color: CyberColors.border),
              ),
              focusedBorder: OutlineInputBorder(
                borderRadius: BorderRadius.circular(12),
                borderSide: const BorderSide(color: CyberColors.cyan),
              ),
              suffixIcon: IconButton(
                icon: const Icon(Icons.clear_rounded, size: 18, color: CyberColors.textSecondary),
                onPressed: _ctrl.clear,
              ),
            ),
          ),
          const SizedBox(height: 10),
          Align(
            alignment: Alignment.centerLeft,
            child: TextButton.icon(
              onPressed: () => Navigator.pop(context, '__BROWSER__'),
              icon: const Icon(Icons.open_in_browser_rounded, size: 16, color: CyberColors.textSecondary),
              label: const Text(
                'Or open deltaexploits.gg browser manually',
                style: TextStyle(color: CyberColors.textSecondary, fontSize: 11.5),
              ),
            ),
          ),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary)),
        ),
        ElevatedButton(
          onPressed: () => Navigator.pop(context, _ctrl.text.trim()),
          style: ElevatedButton.styleFrom(
            backgroundColor: CyberColors.cyan,
            foregroundColor: CyberColors.bg,
            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
          ),
          child: Text(widget.primaryLabel, style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 12)),
        ),
      ],
    );
  }
}

class _LicenseGateView extends StatefulWidget {
  final LicenseStatusInfo? initialInfo;
  final bool busy;
  final Future<Map<String, dynamic>> Function(String email, String password, String serverUrl) onStartEmailLogin;
  final Future<Map<String, dynamic>> Function(String challengeId, String serverUrl) onResendLoginCode;
  final Future<Map<String, dynamic>> Function(String challengeId, String code, String serverUrl) onVerifyLoginCode;
  final Future<Map<String, dynamic>> Function(String selectionToken, String serverUrl) onRefreshAccountKeys;
  final Future<Map<String, dynamic>> Function(String selectionToken, String keyId, String serverUrl) onResetAccountKeyHwid;
  final Future<void> Function(String selectionToken, String keyId, String serverUrl) onSelectAccountKey;
  final Future<bool> Function(String url) onOpenDashboard;

  const _LicenseGateView({
    required this.initialInfo,
    required this.busy,
    required this.onStartEmailLogin,
    required this.onResendLoginCode,
    required this.onVerifyLoginCode,
    required this.onRefreshAccountKeys,
    required this.onResetAccountKeyHwid,
    required this.onSelectAccountKey,
    required this.onOpenDashboard,
  });

  @override
  State<_LicenseGateView> createState() => _LicenseGateViewState();
}

class _LicenseGateViewState extends State<_LicenseGateView> with WidgetsBindingObserver {
  late final TextEditingController _emailCtrl;
  late final TextEditingController _passCtrl;
  late final TextEditingController _otpCtrl;
  late final TextEditingController _urlCtrl;

  bool _obscurePass = true;
  bool _showUrl = false;
  bool _refreshingKeys = false;
  Timer? _keyPollTimer;
  Timer? _resendTimer;
  int _resendCooldownSec = 0;
  String _challengeId = '';
  String _selectionToken = '';
  String _accountLabel = '';
  List<Map<String, dynamic>> _accountKeys = const [];
  String _selectedKeyId = '';
  String _localNotice = '';
  String _localError = '';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _emailCtrl = TextEditingController();
    _passCtrl = TextEditingController();
    _otpCtrl = TextEditingController();
    _urlCtrl = TextEditingController(
      text: (widget.initialInfo?.serverUrl.isNotEmpty ?? false)
          ? widget.initialInfo!.serverUrl
          : 'https://relife-app-seven.vercel.app',
    );
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted && _selectionToken.isNotEmpty) {
      unawaited(_pollAccountKeys(manual: false));
    }
  }

  void _startKeyPolling() {
    _keyPollTimer?.cancel();
    _keyPollTimer = Timer.periodic(const Duration(seconds: 3), (_) {
      if (!mounted || _selectionToken.isEmpty || widget.busy) return;
      unawaited(_pollAccountKeys(manual: false));
    });
  }

  void _stopKeyPolling() {
    _keyPollTimer?.cancel();
    _keyPollTimer = null;
  }

  Future<void> _pollAccountKeys({required bool manual}) async {
    if (_refreshingKeys || _selectionToken.isEmpty || !mounted) return;
    if (manual) {
      setState(() => _refreshingKeys = true);
    } else {
      _refreshingKeys = true;
    }
    try {
      final res = await widget.onRefreshAccountKeys(_selectionToken, _cleanBaseUrl());
      if (!mounted || _selectionToken.isEmpty) return;
      if (res['ok'] == true) {
        final list = (res['keys'] as List<dynamic>? ?? const [])
            .whereType<Map>()
            .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
            .toList();
        final prevCount = _accountKeys.length;
        final prevSig = _accountKeys
            .map((k) => '${k['keyId']}|${k['selectable']}|${k['hwidBound']}|${k['canResetHwid']}')
            .join(',');
        final nextSig = list
            .map((k) => '${k['keyId']}|${k['selectable']}|${k['hwidBound']}|${k['canResetHwid']}')
            .join(',');
        final changed = prevCount != list.length || prevSig != nextSig;
        // Keep selection valid; never auto-pick so user explicitly clicks the key & hits Use Key
        final keepSelected = list.any(
          (k) => k['keyId']?.toString() == _selectedKeyId && k['selectable'] == true,
        );
        if (changed || manual) {
          setState(() {
            _accountKeys = list;
            if (!keepSelected) _selectedKeyId = '';
            if (list.isNotEmpty && prevCount == 0) {
              _localNotice = 'Key detected! Tap your key below, then tap Use Key.';
              _localError = '';
            }
          });
        }
      } else if (res['code'] == 'SESSION_EXPIRED') {
        _stopKeyPolling();
        setState(() {
          _selectionToken = '';
          _accountKeys = const [];
          _selectedKeyId = '';
          _localError = 'Session expired. Please sign in again.';
        });
      }
    } catch (_) {
    } finally {
      if (mounted) {
        if (manual) {
          setState(() => _refreshingKeys = false);
        } else {
          _refreshingKeys = false;
        }
      }
    }
  }

  @override
  void dispose() {
    _stopKeyPolling();
    _resendTimer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    _emailCtrl.dispose();
    _passCtrl.dispose();
    _otpCtrl.dispose();
    _urlCtrl.dispose();
    super.dispose();
  }

  void _startResendCooldown([int sec = 30]) {
    _resendTimer?.cancel();
    if (!mounted) return;
    setState(() => _resendCooldownSec = sec.clamp(0, 120));
    if (sec <= 0) return;
    _resendTimer = Timer.periodic(const Duration(seconds: 1), (t) {
      if (!mounted) {
        t.cancel();
        return;
      }
      if (_resendCooldownSec <= 1) {
        t.cancel();
        setState(() => _resendCooldownSec = 0);
      } else {
        setState(() => _resendCooldownSec -= 1);
      }
    });
  }

  String _formatResetWait(String iso) {
    if (iso.isEmpty) return '';
    final dt = DateTime.tryParse(iso);
    if (dt == null) return '';
    final diff = dt.difference(DateTime.now());
    if (diff.isNegative || diff.inSeconds <= 0) return '';
    final h = diff.inHours;
    final m = diff.inMinutes % 60;
    if (h > 0) return '${h}h ${m}m';
    return '${m.clamp(1, 59)}m';
  }

  String _cleanBaseUrl() {
    final u = _urlCtrl.text.trim();
    return (u.isEmpty ? 'https://relife-app-seven.vercel.app' : u).replaceAll(RegExp(r'/+$'), '');
  }

  Future<void> _submitEmailPassword() async {
    setState(() {
      _localError = '';
      _localNotice = '';
    });
    final res = await widget.onStartEmailLogin(
      _emailCtrl.text.trim(),
      _passCtrl.text,
      _cleanBaseUrl(),
    );
    if (!mounted) return;
    if (res['ok'] == true && (res['challengeId']?.toString().isNotEmpty ?? false)) {
      setState(() {
        _challengeId = res['challengeId'].toString();
        _otpCtrl.clear();
        _localNotice = res['message']?.toString() ??
            '6-digit code sent to your ReLife website Notifications tab!';
      });
      _startResendCooldown((res['cooldownSec'] as num?)?.toInt() ?? 30);
    } else {
      setState(() {
        _localError = res['message']?.toString() ?? 'Could not sign in. Check your Gmail & password.';
      });
    }
  }

  Future<void> _resendOtpCode() async {
    if (widget.busy || _resendCooldownSec > 0 || _challengeId.isEmpty) return;
    setState(() {
      _localError = '';
      _localNotice = '';
    });
    var res = await widget.onResendLoginCode(_challengeId, _cleanBaseUrl());
    if (!mounted) return;
    // If the old challenge expired and credentials are still in memory, start a fresh challenge seamlessly
    if (res['ok'] != true &&
        res['code'] == 'CODE_EXPIRED' &&
        _emailCtrl.text.trim().isNotEmpty &&
        _passCtrl.text.isNotEmpty) {
      res = await widget.onStartEmailLogin(_emailCtrl.text.trim(), _passCtrl.text, _cleanBaseUrl());
      if (!mounted) return;
      if (res['ok'] == true && (res['challengeId']?.toString().isNotEmpty ?? false)) {
        _challengeId = res['challengeId'].toString();
      }
    }
    if (res['ok'] == true) {
      setState(() {
        _otpCtrl.clear();
        _localNotice = res['message']?.toString() ??
            'A new 6-digit code was sent to your website Notifications tab!';
      });
      _startResendCooldown((res['cooldownSec'] as num?)?.toInt() ?? 30);
    } else {
      final wait = (res['cooldownSec'] as num?)?.toInt() ?? 0;
      if (res['code'] == 'RESEND_COOLDOWN' && wait > 0) {
        _startResendCooldown(wait);
      }
      setState(() {
        _localError = res['message']?.toString() ?? 'Could not resend verification code.';
      });
    }
  }

  Future<void> _openResetHwidPicker() async {
    final boundKeys = _accountKeys
        .where((k) => k['hwidBound'] == true && k['expired'] != true && k['banned'] != true)
        .toList();
    if (boundKeys.isEmpty || !mounted) return;

    final pickedKeyId = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: CyberColors.surface,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(18),
          side: BorderSide(color: CyberColors.amber.withValues(alpha: 0.55)),
        ),
        title: const Row(
          children: [
            Icon(Icons.restart_alt_rounded, color: CyberColors.amber, size: 22),
            SizedBox(width: 8),
            Expanded(
              child: Text(
                'Free HWID Reset (1/Day)',
                style: TextStyle(color: CyberColors.textPrimary, fontSize: 14.5, fontWeight: FontWeight.w800),
              ),
            ),
          ],
        ),
        content: SizedBox(
          width: double.maxFinite,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'Pick which linked key you want to unlink so you can use it on this device (1 free reset per 24 hours per key):',
                style: TextStyle(color: CyberColors.textSecondary, fontSize: 11.5, height: 1.35),
              ),
              const SizedBox(height: 12),
              ConstrainedBox(
                constraints: const BoxConstraints(maxHeight: 260),
                child: ListView.separated(
                  shrinkWrap: true,
                  itemCount: boundKeys.length,
                  separatorBuilder: (_, __) => const SizedBox(height: 8),
                  itemBuilder: (_, idx) {
                    final k = boundKeys[idx];
                    final keyId = k['keyId']?.toString() ?? '';
                    final canReset = k['canResetHwid'] == true;
                    final wait = _formatResetWait(k['nextSelfHwidResetAt']?.toString() ?? '');
                    final isOwnerKey = k['tier']?.toString() == 'owner';
                    final label = isOwnerKey
                        ? 'OWNER KEY'
                        : ((k['label']?.toString().isNotEmpty ?? false) ? k['label'].toString() : 'ReLife Key');
                    final device = k['boundDeviceLabel']?.toString().isNotEmpty == true
                        ? k['boundDeviceLabel'].toString()
                        : 'Linked Device';

                    return Container(
                      padding: const EdgeInsets.all(11),
                      decoration: BoxDecoration(
                        color: CyberColors.surfaceElevated,
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(
                          color: canReset
                              ? CyberColors.amber.withValues(alpha: 0.55)
                              : CyberColors.border.withValues(alpha: 0.4),
                        ),
                      ),
                      child: Row(
                        children: [
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  label,
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(
                                    color: CyberColors.textPrimary,
                                    fontSize: 12.5,
                                    fontWeight: FontWeight.w800,
                                  ),
                                ),
                                const SizedBox(height: 2),
                                Text(
                                  k['keyPreview']?.toString() ?? '',
                                  style: const TextStyle(
                                    color: CyberColors.textSecondary,
                                    fontSize: 10.5,
                                    fontFamily: 'monospace',
                                  ),
                                ),
                                const SizedBox(height: 3),
                                Text(
                                  'Device: $device',
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(
                                    color: CyberColors.cyan,
                                    fontSize: 10.5,
                                    fontWeight: FontWeight.w700,
                                  ),
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(width: 8),
                          if (canReset)
                            ElevatedButton(
                              onPressed: () => Navigator.pop(ctx, keyId),
                              style: ElevatedButton.styleFrom(
                                backgroundColor: CyberColors.amber,
                                foregroundColor: CyberColors.bg,
                                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                                minimumSize: const Size(0, 34),
                                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                              ),
                              child: const Text(
                                'RESET',
                                style: TextStyle(fontSize: 11, fontWeight: FontWeight.w900),
                              ),
                            )
                          else
                            Text(
                              wait.isNotEmpty ? 'In $wait' : 'Used today',
                              style: const TextStyle(
                                color: CyberColors.textSecondary,
                                fontSize: 10.5,
                                fontWeight: FontWeight.w700,
                              ),
                            ),
                        ],
                      ),
                    );
                  },
                ),
              ),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('Cancel', style: TextStyle(color: CyberColors.textSecondary)),
          ),
        ],
      ),
    );

    if (pickedKeyId == null || pickedKeyId.isEmpty || !mounted) return;
    setState(() {
      _localError = '';
      _localNotice = '';
    });
    final res = await widget.onResetAccountKeyHwid(_selectionToken, pickedKeyId, _cleanBaseUrl());
    if (!mounted) return;
    if (res['ok'] == true) {
      final list = (res['keys'] as List<dynamic>? ?? const [])
          .whereType<Map>()
          .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
          .toList();
      final resetId = res['resetKeyId']?.toString() ?? pickedKeyId;
      final canSelectReset = list.any((k) => k['keyId']?.toString() == resetId && k['selectable'] == true);
      setState(() {
        _accountKeys = list;
        if (canSelectReset) _selectedKeyId = resetId;
        _localNotice = res['message']?.toString() ?? 'HWID reset! Tap USE KEY to bind this device.';
        _localError = '';
      });
    } else {
      setState(() {
        _localError = res['message']?.toString() ?? 'Could not reset HWID.';
      });
    }
  }

  Future<void> _submitOtpCode() async {
    setState(() {
      _localError = '';
      _localNotice = '';
    });
    final res = await widget.onVerifyLoginCode(
      _challengeId,
      _otpCtrl.text.trim(),
      _cleanBaseUrl(),
    );
    if (!mounted) return;
    if (res['ok'] == true && (res['selectionToken']?.toString().isNotEmpty ?? false)) {
      final list = (res['keys'] as List<dynamic>? ?? const [])
          .whereType<Map>()
          .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
          .toList();
      final firstSelectable = list.where((k) => k['selectable'] == true).toList();
      setState(() {
        _selectionToken = res['selectionToken'].toString();
        _accountLabel = res['username']?.toString().isNotEmpty == true
            ? res['username'].toString()
            : (res['email']?.toString() ?? '');
        _accountKeys = list;
        _selectedKeyId = '';
        _localNotice = list.isEmpty
            ? ''
            : (firstSelectable.isNotEmpty
                ? 'Tap your key below, then tap Use Key.'
                : '');
      });
      _startKeyPolling();
    } else {
      setState(() {
        _localError = res['message']?.toString() ?? 'Invalid or expired code.';
      });
    }
  }

  String _formatKeyTimer(Map<String, dynamic> k) {
    final days = (k['durationDays'] as num?)?.toInt() ?? 0;
    final expiresAt = k['expiresAt']?.toString() ?? '';
    final firstAct = k['firstActivatedAt']?.toString() ?? '';
    if (k['expired'] == true) return 'EXPIRED';
    if (firstAct.isNotEmpty && expiresAt.isNotEmpty) {
      final dt = DateTime.tryParse(expiresAt);
      if (dt != null) {
        final diff = dt.difference(DateTime.now());
        if (diff.isNegative) return 'EXPIRED';
        if (diff.inDays > 0) return '${diff.inDays}d ${diff.inHours % 24}h left';
        return '${diff.inHours}h ${diff.inMinutes % 60}m left';
      }
    }
    if (days > 0) return '${days}d • Starts on first use';
    return 'Lifetime';
  }

  InputDecoration _inputDec({
    required String label,
    required String hint,
    Widget? suffixIcon,
  }) {
    return InputDecoration(
      labelText: label,
      labelStyle: const TextStyle(color: CyberColors.textSecondary, fontSize: 11.5),
      hintText: hint,
      hintStyle: TextStyle(color: CyberColors.textSecondary.withValues(alpha: 0.5)),
      filled: true,
      fillColor: CyberColors.surfaceElevated,
      suffixIcon: suffixIcon,
      border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
      enabledBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: const BorderSide(color: CyberColors.border),
      ),
      focusedBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: const BorderSide(color: CyberColors.cyan, width: 1.5),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final info = widget.initialInfo;
    final hasServerErr = info != null &&
        !info.valid &&
        info.message.isNotEmpty &&
        info.code != 'NOT_ACTIVATED';
    final errText = _localError.isNotEmpty
        ? _localError
        : (hasServerErr ? '${info.code}: ${info.message}' : '');

    final stepNum = _selectionToken.isNotEmpty ? 3 : (_challengeId.isNotEmpty ? 2 : 1);
    final hasAnySelectable = _accountKeys.any((k) => k['selectable'] == true);

    return Scaffold(
      backgroundColor: Colors.transparent,
      body: SafeArea(
        child: Center(
          child: SingleChildScrollView(
            padding: const EdgeInsets.all(20),
            child: Container(
              constraints: const BoxConstraints(maxWidth: 460),
              padding: const EdgeInsets.all(22),
              decoration: BoxDecoration(
                color: CyberColors.surface.withValues(alpha: 0.96),
                borderRadius: BorderRadius.circular(22),
                border: Border.all(color: CyberColors.cyan.withValues(alpha: 0.5), width: 1.4),
              ),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      ClipRRect(
                        borderRadius: BorderRadius.circular(11),
                        child: Image.asset('assets/relife_logo.png', width: 40, height: 40, fit: BoxFit.cover),
                      ),
                      const SizedBox(width: 12),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            const Text(
                              'RELIFE ACCOUNT LOGIN',
                              style: TextStyle(
                                color: CyberColors.textPrimary,
                                fontSize: 15.5,
                                fontWeight: FontWeight.w900,
                                letterSpacing: 0.9,
                              ),
                            ),
                            Text(
                              'Step $stepNum/3 • ${stepNum == 1 ? "Sign In" : stepNum == 2 ? "Website 2FA Code" : "Select Available Key"}',
                              style: const TextStyle(color: CyberColors.emerald, fontSize: 11.5, fontWeight: FontWeight.w700),
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  if ((info?.hwidPreview ?? '').isNotEmpty)
                    Container(
                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                      decoration: BoxDecoration(
                        color: CyberColors.bg,
                        borderRadius: BorderRadius.circular(10),
                        border: Border.all(color: CyberColors.border),
                      ),
                      child: Row(
                        children: [
                          const Icon(Icons.memory_rounded, size: 15, color: CyberColors.cyan),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Text(
                              'HWID: ${info!.hwidPreview}',
                              style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11, fontFamily: 'monospace'),
                            ),
                          ),
                        ],
                      ),
                    ),
                  if (_localNotice.isNotEmpty) ...[
                    const SizedBox(height: 12),
                    Container(
                      padding: const EdgeInsets.all(11),
                      decoration: BoxDecoration(
                        color: CyberColors.emerald.withValues(alpha: 0.14),
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(color: CyberColors.emerald.withValues(alpha: 0.7)),
                      ),
                      child: Row(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const Icon(Icons.notifications_active_rounded, color: CyberColors.emerald, size: 18),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Text(
                              _localNotice,
                              style: const TextStyle(color: CyberColors.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w600),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ],
                  if (errText.isNotEmpty) ...[
                    const SizedBox(height: 12),
                    Container(
                      padding: const EdgeInsets.all(11),
                      decoration: BoxDecoration(
                        color: CyberColors.crimson.withValues(alpha: 0.14),
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(color: CyberColors.crimson.withValues(alpha: 0.7)),
                      ),
                      child: Row(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const Icon(Icons.gpp_bad_rounded, color: CyberColors.crimson, size: 18),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Text(
                              errText,
                              style: const TextStyle(color: CyberColors.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w600),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ],
                  const SizedBox(height: 14),
                  if (stepNum == 1) ...[
                    const Text(
                      'Keys are dedicated to your ReLife account — no need to enter keys manually. Sign in to pick an available key.',
                      style: TextStyle(color: CyberColors.textSecondary, fontSize: 12, height: 1.4),
                    ),
                    const SizedBox(height: 12),
                    TextField(
                      controller: _emailCtrl,
                      keyboardType: TextInputType.emailAddress,
                      style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5),
                      decoration: _inputDec(label: 'REGISTERED GMAIL', hint: 'you@gmail.com'),
                    ),
                    const SizedBox(height: 11),
                    TextField(
                      controller: _passCtrl,
                      obscureText: _obscurePass,
                      style: const TextStyle(color: CyberColors.textPrimary, fontSize: 13.5),
                      decoration: _inputDec(
                        label: 'RELIFE PASSWORD',
                        hint: '••••••••',
                        suffixIcon: IconButton(
                          icon: Icon(
                            _obscurePass ? Icons.visibility_rounded : Icons.visibility_off_rounded,
                            size: 18,
                            color: CyberColors.textSecondary,
                          ),
                          onPressed: () => setState(() => _obscurePass = !_obscurePass),
                        ),
                      ),
                    ),
                    Align(
                      alignment: Alignment.centerRight,
                      child: TextButton(
                        onPressed: widget.busy
                            ? null
                            : () => widget.onOpenDashboard('${_cleanBaseUrl()}/forgot-password'),
                        child: const Text(
                          'Forgot Password?',
                          style: TextStyle(color: CyberColors.cyan, fontSize: 11.5, fontWeight: FontWeight.w700),
                        ),
                      ),
                    ),
                    SizedBox(
                      width: double.infinity,
                      child: ElevatedButton.icon(
                        onPressed: widget.busy ? null : _submitEmailPassword,
                        style: ElevatedButton.styleFrom(
                          backgroundColor: CyberColors.emerald,
                          foregroundColor: CyberColors.bg,
                          padding: const EdgeInsets.symmetric(vertical: 14),
                          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(13)),
                        ),
                        icon: widget.busy
                            ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2.2, color: CyberColors.bg))
                            : const Icon(Icons.login_rounded, size: 19),
                        label: Text(
                          widget.busy ? 'CHECKING ACCOUNT...' : 'SIGN IN & SEND WEBSITE CODE',
                          style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 12.5, letterSpacing: 0.6),
                        ),
                      ),
                    ),
                  ] else if (stepNum == 2) ...[
                    const Text(
                      'Enter the 6-digit verification code sent to your ReLife website Notifications tab:',
                      style: TextStyle(color: CyberColors.textSecondary, fontSize: 12, height: 1.4),
                    ),
                    const SizedBox(height: 10),
                    TextField(
                      controller: _otpCtrl,
                      keyboardType: TextInputType.number,
                      maxLength: 6,
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                        color: CyberColors.emerald,
                        fontSize: 22,
                        fontWeight: FontWeight.w900,
                        fontFamily: 'monospace',
                        letterSpacing: 8,
                      ),
                      decoration: _inputDec(label: '6-DIGIT WEBSITE CODE', hint: '000000'),
                    ),
                    const SizedBox(height: 8),
                    SizedBox(
                      width: double.infinity,
                      child: ElevatedButton.icon(
                        onPressed: widget.busy ? null : _submitOtpCode,
                        style: ElevatedButton.styleFrom(
                          backgroundColor: CyberColors.emerald,
                          foregroundColor: CyberColors.bg,
                          padding: const EdgeInsets.symmetric(vertical: 14),
                          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(13)),
                        ),
                        icon: widget.busy
                            ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2.2, color: CyberColors.bg))
                            : const Icon(Icons.verified_user_rounded, size: 19),
                        label: Text(
                          widget.busy ? 'VERIFYING CODE...' : 'VERIFY CODE & VIEW MY KEYS',
                          style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 12.5, letterSpacing: 0.6),
                        ),
                      ),
                    ),
                    const SizedBox(height: 8),
                    Row(
                      children: [
                        Expanded(
                          child: OutlinedButton.icon(
                            onPressed: (widget.busy || _resendCooldownSec > 0) ? null : _resendOtpCode,
                            style: OutlinedButton.styleFrom(
                              side: BorderSide(color: CyberColors.emerald.withValues(alpha: 0.65)),
                              foregroundColor: CyberColors.emerald,
                              padding: const EdgeInsets.symmetric(vertical: 11),
                              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(11)),
                            ),
                            icon: const Icon(Icons.refresh_rounded, size: 16),
                            label: Text(
                              _resendCooldownSec > 0 ? 'RESEND (${_resendCooldownSec}s)' : 'RESEND CODE',
                              style: const TextStyle(fontSize: 11, fontWeight: FontWeight.w800),
                            ),
                          ),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: OutlinedButton.icon(
                            onPressed: widget.busy
                                ? null
                                : () => widget.onOpenDashboard('${_cleanBaseUrl()}/notifications'),
                            style: OutlinedButton.styleFrom(
                              side: BorderSide(color: CyberColors.cyan.withValues(alpha: 0.6)),
                              foregroundColor: CyberColors.cyan,
                              padding: const EdgeInsets.symmetric(vertical: 11),
                              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(11)),
                            ),
                            icon: const Icon(Icons.notifications_rounded, size: 16),
                            label: const Text('NOTIFICATIONS', style: TextStyle(fontSize: 11, fontWeight: FontWeight.w800)),
                          ),
                        ),
                      ],
                    ),
                    Align(
                      alignment: Alignment.centerRight,
                      child: TextButton(
                        onPressed: widget.busy
                            ? null
                            : () {
                                _resendTimer?.cancel();
                                setState(() {
                                  _challengeId = '';
                                  _resendCooldownSec = 0;
                                  _localNotice = '';
                                  _localError = '';
                                });
                              },
                        child: const Text('Back to Sign In', style: TextStyle(color: CyberColors.textSecondary, fontSize: 11.5)),
                      ),
                    ),
                  ] else if (_accountKeys.isEmpty) ...[
                    Container(
                      width: double.infinity,
                      padding: const EdgeInsets.all(16),
                      decoration: BoxDecoration(
                        color: CyberColors.amber.withValues(alpha: 0.1),
                        borderRadius: BorderRadius.circular(14),
                        border: Border.all(color: CyberColors.amber.withValues(alpha: 0.55)),
                      ),
                      child: Column(
                        children: [
                          const Icon(Icons.key_off_rounded, color: CyberColors.amber, size: 34),
                          const SizedBox(height: 10),
                          const Text(
                            'No registered or redeemed key inside your account',
                            textAlign: TextAlign.center,
                            style: TextStyle(
                              color: CyberColors.textPrimary,
                              fontSize: 13.5,
                              fontWeight: FontWeight.w800,
                            ),
                          ),
                          const SizedBox(height: 6),
                          const Text(
                            'You must redeem it first on the website inside My Keys. Once you redeem it, this screen updates automatically!',
                            textAlign: TextAlign.center,
                            style: TextStyle(
                              color: CyberColors.textSecondary,
                              fontSize: 11.5,
                              height: 1.4,
                            ),
                          ),
                          const SizedBox(height: 10),
                          Row(
                            mainAxisAlignment: MainAxisAlignment.center,
                            children: [
                              const SizedBox(
                                width: 12,
                                height: 12,
                                child: CircularProgressIndicator(strokeWidth: 1.8, color: CyberColors.emerald),
                              ),
                              const SizedBox(width: 8),
                              Text(
                                _refreshingKeys ? 'Checking account...' : 'Listening for redeemed key...',
                                style: const TextStyle(
                                  color: CyberColors.emerald,
                                  fontSize: 11,
                                  fontWeight: FontWeight.w700,
                                ),
                              ),
                            ],
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 12),
                    SizedBox(
                      width: double.infinity,
                      child: ElevatedButton.icon(
                        onPressed: widget.busy
                            ? null
                            : () => widget.onOpenDashboard('${_cleanBaseUrl()}/keys'),
                        style: ElevatedButton.styleFrom(
                          backgroundColor: CyberColors.emerald,
                          foregroundColor: CyberColors.bg,
                          padding: const EdgeInsets.symmetric(vertical: 14),
                          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(13)),
                        ),
                        icon: const Icon(Icons.redeem_rounded, size: 19),
                        label: const Text(
                          'REDEEM KEY ON WEBSITE',
                          style: TextStyle(fontWeight: FontWeight.w900, fontSize: 12.5, letterSpacing: 0.6),
                        ),
                      ),
                    ),
                    const SizedBox(height: 8),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        TextButton.icon(
                          onPressed: _refreshingKeys ? null : () => _pollAccountKeys(manual: true),
                          icon: const Icon(Icons.refresh_rounded, size: 16, color: CyberColors.cyan),
                          label: const Text(
                            'Refresh Now',
                            style: TextStyle(color: CyberColors.cyan, fontSize: 11.5, fontWeight: FontWeight.w700),
                          ),
                        ),
                        TextButton(
                          onPressed: widget.busy
                              ? null
                              : () {
                                  _stopKeyPolling();
                                  setState(() {
                                    _selectionToken = '';
                                    _challengeId = '';
                                    _accountKeys = const [];
                                    _selectedKeyId = '';
                                    _localNotice = '';
                                    _localError = '';
                                  });
                                },
                          child: const Text('Switch Account', style: TextStyle(color: CyberColors.textSecondary, fontSize: 11.5)),
                        ),
                      ],
                    ),
                  ] else ...[
                    Text(
                      'Signed in as $_accountLabel • Your Account Keys (${_accountKeys.length})',
                      style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12.5, fontWeight: FontWeight.w800),
                    ),
                    const SizedBox(height: 4),
                    const Text(
                      'Tap an available key below, then click Use Key. Keys connected to another device are locked.',
                      style: TextStyle(color: CyberColors.textSecondary, fontSize: 11.5, height: 1.35),
                    ),
                    const SizedBox(height: 12),
                    ConstrainedBox(
                      constraints: const BoxConstraints(maxHeight: 260),
                      child: ListView.separated(
                        shrinkWrap: true,
                        itemCount: _accountKeys.length,
                        separatorBuilder: (_, __) => const SizedBox(height: 8),
                        itemBuilder: (_, idx) {
                          final k = _accountKeys[idx];
                          final keyId = k['keyId']?.toString() ?? '';
                          final selectable = k['selectable'] == true;
                          final isSelected = selectable && _selectedKeyId == keyId;
                          final boundOther = k['boundToOtherDevice'] == true;
                          final boundThis = k['boundToThisDevice'] == true;
                          final isOwnerKey = k['tier']?.toString() == 'owner';
                          final keyLabel = isOwnerKey
                              ? 'OWNER KEY'
                              : ((k['label']?.toString().isNotEmpty ?? false)
                                  ? k['label'].toString()
                                  : 'ReLife Key');
                          final stateReason = k['stateReason']?.toString() ?? '';
                          final preview = k['keyPreview']?.toString() ?? '';

                          final borderColor = !selectable
                              ? CyberColors.border.withValues(alpha: 0.4)
                              : (isSelected
                                  ? CyberColors.emerald
                                  : (boundThis ? CyberColors.cyan.withValues(alpha: 0.65) : CyberColors.border));

                          return Opacity(
                            opacity: selectable ? 1.0 : 0.48,
                            child: Material(
                              color: isSelected
                                  ? CyberColors.emerald.withValues(alpha: 0.14)
                                  : CyberColors.surfaceElevated,
                              borderRadius: BorderRadius.circular(13),
                              child: InkWell(
                                borderRadius: BorderRadius.circular(13),
                                onTap: selectable
                                    ? () => setState(() {
                                          _selectedKeyId = keyId;
                                          _localError = '';
                                        })
                                    : null,
                                child: Container(
                                  padding: const EdgeInsets.all(12),
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(13),
                                    border: Border.all(color: borderColor, width: isSelected ? 1.8 : 1.1),
                                  ),
                                  child: Row(
                                    children: [
                                      Icon(
                                        !selectable
                                            ? Icons.lock_rounded
                                            : (isSelected ? Icons.check_circle_rounded : Icons.key_rounded),
                                        size: 20,
                                        color: !selectable
                                            ? CyberColors.crimson
                                            : (isSelected
                                                ? CyberColors.emerald
                                                : (boundThis ? CyberColors.cyan : CyberColors.textSecondary)),
                                      ),
                                      const SizedBox(width: 10),
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment: CrossAxisAlignment.start,
                                          children: [
                                            Row(
                                              children: [
                                                Expanded(
                                                  child: Text(
                                                    keyLabel,
                                                    overflow: TextOverflow.ellipsis,
                                                    style: const TextStyle(
                                                      color: CyberColors.textPrimary,
                                                      fontSize: 12.5,
                                                      fontWeight: FontWeight.w800,
                                                    ),
                                                  ),
                                                ),
                                                Text(
                                                  _formatKeyTimer(k),
                                                  style: TextStyle(
                                                    color: k['expired'] == true
                                                        ? CyberColors.crimson
                                                        : CyberColors.cyan,
                                                    fontSize: 10.5,
                                                    fontWeight: FontWeight.w700,
                                                    fontFamily: 'monospace',
                                                  ),
                                                ),
                                              ],
                                            ),
                                            const SizedBox(height: 3),
                                            Text(
                                              preview,
                                              style: const TextStyle(
                                                color: CyberColors.textSecondary,
                                                fontSize: 11,
                                                fontFamily: 'monospace',
                                              ),
                                            ),
                                            const SizedBox(height: 4),
                                            Text(
                                              stateReason,
                                              style: TextStyle(
                                                color: boundOther || k['expired'] == true || k['banned'] == true
                                                    ? CyberColors.crimson
                                                    : (boundThis ? CyberColors.cyan : CyberColors.emerald),
                                                fontSize: 10.5,
                                                fontWeight: FontWeight.w800,
                                              ),
                                            ),
                                          ],
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            ),
                          );
                        },
                      ),
                    ),
                    const SizedBox(height: 12),
                    if (_accountKeys.any((k) => k['hwidBound'] == true && k['expired'] != true && k['banned'] != true)) ...[
                      SizedBox(
                        width: double.infinity,
                        child: OutlinedButton.icon(
                          onPressed: widget.busy ? null : _openResetHwidPicker,
                          style: OutlinedButton.styleFrom(
                            side: BorderSide(color: CyberColors.amber.withValues(alpha: 0.75), width: 1.3),
                            foregroundColor: CyberColors.amber,
                            backgroundColor: CyberColors.amber.withValues(alpha: 0.08),
                            padding: const EdgeInsets.symmetric(vertical: 12),
                            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                          ),
                          icon: const Icon(Icons.restart_alt_rounded, size: 18),
                          label: const Text(
                            'RESET HWID (PICK KEY • 1 FREE/DAY)',
                            style: TextStyle(fontWeight: FontWeight.w900, fontSize: 11.5, letterSpacing: 0.5),
                          ),
                        ),
                      ),
                      const SizedBox(height: 10),
                    ],
                    if (hasAnySelectable)
                      SizedBox(
                        width: double.infinity,
                        child: ElevatedButton.icon(
                          onPressed: (widget.busy || _selectedKeyId.isEmpty)
                              ? null
                              : () => widget.onSelectAccountKey(
                                    _selectionToken,
                                    _selectedKeyId,
                                    _cleanBaseUrl(),
                                  ),
                          style: ElevatedButton.styleFrom(
                            backgroundColor: CyberColors.emerald,
                            foregroundColor: CyberColors.bg,
                            padding: const EdgeInsets.symmetric(vertical: 14),
                            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(13)),
                          ),
                          icon: widget.busy
                              ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2.2, color: CyberColors.bg))
                              : const Icon(Icons.verified_user_rounded, size: 19),
                          label: Text(
                            widget.busy ? 'BINDING TO THIS DEVICE...' : 'USE KEY',
                            style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 13, letterSpacing: 0.8),
                          ),
                        ),
                      )
                    else
                      Container(
                        width: double.infinity,
                        padding: const EdgeInsets.all(11),
                        decoration: BoxDecoration(
                          color: CyberColors.amber.withValues(alpha: 0.12),
                          borderRadius: BorderRadius.circular(12),
                          border: Border.all(color: CyberColors.amber.withValues(alpha: 0.6)),
                        ),
                        child: const Text(
                          'All keys on your account are linked to other devices. Tap "RESET HWID" above to unlink a key (1 free reset/day) or redeem a new key on the website.',
                          style: TextStyle(color: CyberColors.textPrimary, fontSize: 11.5, height: 1.4),
                        ),
                      ),
                    const SizedBox(height: 8),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        TextButton.icon(
                          onPressed: widget.busy
                              ? null
                              : () => widget.onOpenDashboard('${_cleanBaseUrl()}/keys'),
                          icon: const Icon(Icons.redeem_rounded, size: 15, color: CyberColors.cyan),
                          label: const Text(
                            'Redeem Key on Site',
                            style: TextStyle(color: CyberColors.cyan, fontSize: 11.5, fontWeight: FontWeight.w700),
                          ),
                        ),
                        TextButton(
                          onPressed: widget.busy
                              ? null
                              : () {
                                  _stopKeyPolling();
                                  setState(() {
                                    _selectionToken = '';
                                    _challengeId = '';
                                    _accountKeys = const [];
                                    _selectedKeyId = '';
                                    _localNotice = '';
                                    _localError = '';
                                  });
                                },
                          child: const Text('Switch Account', style: TextStyle(color: CyberColors.textSecondary, fontSize: 11.5)),
                        ),
                      ],
                    ),
                  ],
                  Align(
                    alignment: Alignment.centerRight,
                    child: TextButton(
                      onPressed: () => setState(() => _showUrl = !_showUrl),
                      child: Text(
                        _showUrl ? 'Hide Server URL' : 'Change Server URL',
                        style: const TextStyle(color: CyberColors.textSecondary, fontSize: 11),
                      ),
                    ),
                  ),
                  if (_showUrl) ...[
                    TextField(
                      controller: _urlCtrl,
                      style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12, fontFamily: 'monospace'),
                      decoration: _inputDec(label: 'RELIFE SERVER URL', hint: 'https://relife-app-seven.vercel.app'),
                    ),
                    const SizedBox(height: 10),
                  ],
                  SizedBox(
                    width: double.infinity,
                    child: OutlinedButton.icon(
                      onPressed: widget.busy
                          ? null
                          : () => widget.onOpenDashboard('${_cleanBaseUrl()}/products'),
                      style: OutlinedButton.styleFrom(
                        side: BorderSide(color: CyberColors.cyan.withValues(alpha: 0.6)),
                        foregroundColor: CyberColors.cyan,
                        padding: const EdgeInsets.symmetric(vertical: 13),
                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(13)),
                      ),
                      icon: const Icon(Icons.shopping_bag_rounded, size: 18),
                      label: const Text(
                        'BUY SUBSCRIPTION / REDEEM ON SITE',
                        style: TextStyle(fontWeight: FontWeight.w800, fontSize: 11.5, letterSpacing: 0.5),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
