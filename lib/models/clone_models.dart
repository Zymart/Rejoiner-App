import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import '../theme/cyber_theme.dart';

class SlotPreset {
  final int slotNumber;
  final String pkgSuffix;
  final String defaultLabel;
  final Color color;

  const SlotPreset({
    required this.slotNumber,
    required this.pkgSuffix,
    required this.defaultLabel,
    required this.color,
  });

  String get fullPkg => 'com.roblox.$pkgSuffix';
}

const List<SlotPreset> kRobloxSlotPresets = [
  SlotPreset(slotNumber: 1, pkgSuffix: 'clienv', defaultLabel: 'Rolbox Delta Global 1', color: CyberColors.cyan),
  SlotPreset(slotNumber: 2, pkgSuffix: 'clienw', defaultLabel: 'Rolbox Delta Global 2', color: CyberColors.violet),
  SlotPreset(slotNumber: 3, pkgSuffix: 'clienx', defaultLabel: 'Rolbox Delta Global 3', color: CyberColors.magenta),
  SlotPreset(slotNumber: 4, pkgSuffix: 'clieny', defaultLabel: 'Rolbox Delta Global 4', color: CyberColors.emerald),
  SlotPreset(slotNumber: 5, pkgSuffix: 'clienz', defaultLabel: 'Rolbox Delta Global 5', color: CyberColors.amber),
  SlotPreset(slotNumber: 6, pkgSuffix: 'clienu', defaultLabel: 'Rolbox Delta Global 6', color: CyberColors.crimson),
  SlotPreset(slotNumber: 7, pkgSuffix: 'clienq', defaultLabel: 'Rolbox Delta Global 7', color: CyberColors.cyan),
  SlotPreset(slotNumber: 8, pkgSuffix: 'clienr', defaultLabel: 'Rolbox Delta Global 8', color: CyberColors.violet),
  SlotPreset(slotNumber: 9, pkgSuffix: 'cliens', defaultLabel: 'Rolbox Delta Global 9', color: CyberColors.emerald),
];

// Exact 17-char package names matching "com.roblox.client" for in-place resources.arsc patching!
const List<String> kHeadlessRobloxPkgs = [
  'com.roblox.live01',
  'com.roblox.live02',
  'com.roblox.live03',
  'com.roblox.live04',
  'com.roblox.live05',
  'com.roblox.live06',
  'com.roblox.live07',
  'com.roblox.live08',
  'com.roblox.live09',
];

String targetPackageForSlot(String sourcePkg, int slotNumber, {bool headless = false}) {
  final idx = (slotNumber - 1).clamp(0, kRobloxSlotPresets.length - 1);
  if (sourcePkg == 'com.roblox.client' || sourcePkg.startsWith('com.roblox.')) {
    return headless ? kHeadlessRobloxPkgs[idx] : kRobloxSlotPresets[idx].fullPkg;
  }
  return headless ? '$sourcePkg.live$slotNumber' : '$sourcePkg.clone$slotNumber';
}

class SystemReadiness {
  final bool root;
  final bool overlay;
  final bool allFiles;
  final bool batteryExempt;
  final int screenW;
  final int screenH;
  final int densityDpi;
  final bool deltaExists;
  final bool deltaLicensed;
  final int autoexecCount;
  final int workspaceCount;

  const SystemReadiness({
    required this.root,
    required this.overlay,
    required this.allFiles,
    required this.batteryExempt,
    required this.screenW,
    required this.screenH,
    required this.densityDpi,
    required this.deltaExists,
    required this.deltaLicensed,
    required this.autoexecCount,
    required this.workspaceCount,
  });

  factory SystemReadiness.fromMap(Map<dynamic, dynamic> m) {
    return SystemReadiness(
      root: m['root'] == true,
      overlay: m['overlay'] == true,
      allFiles: m['allFiles'] == true,
      batteryExempt: m['batteryExempt'] == true,
      screenW: (m['screenW'] as num?)?.toInt() ?? 1280,
      screenH: (m['screenH'] as num?)?.toInt() ?? 720,
      densityDpi: (m['densityDpi'] as num?)?.toInt() ?? 160,
      deltaExists: m['deltaExists'] == true,
      deltaLicensed: m['deltaLicensed'] == true,
      autoexecCount: (m['autoexecCount'] as num?)?.toInt() ?? 0,
      workspaceCount: (m['workspaceCount'] as num?)?.toInt() ?? 0,
    );
  }
}

class SourceApkInfo {
  final String sourceType; // "installed" | "file" | "uri"
  final String sourceValue;
  final String pkg;
  final String label;
  final String versionName;
  final int versionCode;
  final double sizeMb;
  final int splitCount;
  final bool isDelta;
  final bool isClone;
  final Uint8List? iconBytes;

  const SourceApkInfo({
    required this.sourceType,
    required this.sourceValue,
    required this.pkg,
    required this.label,
    required this.versionName,
    required this.versionCode,
    required this.sizeMb,
    this.splitCount = 0,
    this.isDelta = false,
    this.isClone = false,
    this.iconBytes,
  });

  factory SourceApkInfo.fromInstalledMap(Map<dynamic, dynamic> m) {
    final b64 = m['iconB64']?.toString();
    return SourceApkInfo(
      sourceType: 'installed',
      sourceValue: m['pkg']?.toString() ?? '',
      pkg: m['pkg']?.toString() ?? '',
      label: m['label']?.toString() ?? 'Roblox',
      versionName: m['versionName']?.toString() ?? '',
      versionCode: (m['versionCode'] as num?)?.toInt() ?? 0,
      sizeMb: (m['sizeMb'] as num?)?.toDouble() ?? 0.0,
      splitCount: (m['splitCount'] as num?)?.toInt() ?? 0,
      isDelta: m['isDelta'] == true,
      isClone: m['isClone'] == true,
      iconBytes: (b64 != null && b64.isNotEmpty) ? base64Decode(b64) : null,
    );
  }

  factory SourceApkInfo.fromStorageMap(Map<dynamic, dynamic> m) {
    final b64 = m['iconB64']?.toString();
    final path = m['path']?.toString() ?? '';
    return SourceApkInfo(
      sourceType: 'file',
      sourceValue: path,
      pkg: m['pkg']?.toString() ?? 'com.roblox.client',
      label: m['label']?.toString() ?? m['name']?.toString() ?? 'Roblox APK',
      versionName: m['versionName']?.toString() ?? '',
      versionCode: (m['versionCode'] as num?)?.toInt() ?? 0,
      sizeMb: (m['sizeMb'] as num?)?.toDouble() ?? 0.0,
      isDelta: m['isDelta'] == true,
      iconBytes: (b64 != null && b64.isNotEmpty) ? base64Decode(b64) : null,
    );
  }
}

class InstalledClone {
  final String pkg;
  final String label;
  final String versionName;
  final double sizeMb;
  final bool isDelta;
  final bool isClonedByUs;
  final bool isAppCloner;
  final int slotNumber;
  final bool floatingEnabled;
  final bool isHeadless;
  final int ramMb;
  final bool isRunning;
  final Rect? bounds;
  final Uint8List? iconBytes;

  const InstalledClone({
    required this.pkg,
    required this.label,
    required this.versionName,
    required this.sizeMb,
    required this.isDelta,
    required this.isClonedByUs,
    required this.isAppCloner,
    required this.slotNumber,
    required this.floatingEnabled,
    this.isHeadless = false,
    required this.ramMb,
    required this.isRunning,
    this.bounds,
    this.iconBytes,
  });

  factory InstalledClone.fromMap(Map<dynamic, dynamic> m) {
    final b64 = m['iconB64']?.toString();
    final b = m['bounds'] as Map?;
    Rect? rect;
    if (b != null) {
      rect = Rect.fromLTRB(
        (b['left'] as num?)?.toDouble() ?? 0,
        (b['top'] as num?)?.toDouble() ?? 0,
        (b['right'] as num?)?.toDouble() ?? 0,
        (b['bottom'] as num?)?.toDouble() ?? 0,
      );
    }
    return InstalledClone(
      pkg: m['pkg']?.toString() ?? '',
      label: m['label']?.toString() ?? 'Clone',
      versionName: m['versionName']?.toString() ?? '',
      sizeMb: (m['sizeMb'] as num?)?.toDouble() ?? 0.0,
      isDelta: m['isDelta'] == true,
      isClonedByUs: m['isClonedByUs'] == true,
      isAppCloner: m['isAppCloner'] == true,
      slotNumber: (m['slotNumber'] as num?)?.toInt() ?? 1,
      floatingEnabled: m['floatingEnabled'] == true,
      isHeadless: m['isHeadless'] == true || (m['pkg']?.toString().startsWith('com.roblox.live') ?? false),
      ramMb: (m['ramMb'] as num?)?.toInt() ?? 0,
      isRunning: m['isRunning'] == true,
      bounds: rect,
      iconBytes: (b64 != null && b64.isNotEmpty) ? base64Decode(b64) : null,
    );
  }
}

class CloneBuildRequest {
  final String sourceType;
  final String sourceValue;
  final String targetPkg;
  final String cloneLabel;
  final int slotNumber;
  final bool floatingEnabled;
  final bool spoofIdentity;
  final bool keepAwake;
  final int badgeColorArgb;
  final double hueShiftDeg;
  final int tileIndex;
  final int tileTotal;
  final String spoofedAndroidId;
  final bool autoInstall;
  final bool grantOverlayAfterInstall;
  final bool headlessMode;

  const CloneBuildRequest({
    required this.sourceType,
    required this.sourceValue,
    required this.targetPkg,
    required this.cloneLabel,
    required this.slotNumber,
    this.floatingEnabled = true,
    this.spoofIdentity = true,
    this.keepAwake = true,
    this.badgeColorArgb = 0xFF00F0FF,
    this.hueShiftDeg = 0.0,
    this.tileIndex = 0,
    this.tileTotal = 4,
    this.spoofedAndroidId = '',
    this.autoInstall = true,
    this.grantOverlayAfterInstall = true,
    this.headlessMode = false,
  });

  Map<String, dynamic> toMap() => {
        'sourceType': sourceType,
        'sourceValue': sourceValue,
        'targetPkg': targetPkg,
        'cloneLabel': cloneLabel,
        'slotNumber': slotNumber,
        'floatingEnabled': floatingEnabled,
        'spoofIdentity': spoofIdentity,
        'keepAwake': keepAwake,
        'badgeColorArgb': badgeColorArgb,
        'hueShiftDeg': hueShiftDeg,
        'tileIndex': tileIndex,
        'tileTotal': tileTotal,
        'spoofedAndroidId': spoofedAndroidId,
        'autoInstall': autoInstall,
        'grantOverlayAfterInstall': grantOverlayAfterInstall,
        'headlessMode': headlessMode,
      };
}

class CloneProgressEvent {
  final String stage;
  final int percent;
  final String detail;

  const CloneProgressEvent({
    required this.stage,
    required this.percent,
    required this.detail,
  });

  factory CloneProgressEvent.fromMap(Map<dynamic, dynamic> m) {
    return CloneProgressEvent(
      stage: m['stage']?.toString() ?? 'patch',
      percent: (m['percent'] as num?)?.toInt() ?? 0,
      detail: m['detail']?.toString() ?? '',
    );
  }
}

class CloneBuildResult {
  final bool ok;
  final String outputApkPath;
  final String targetPkg;
  final String cloneLabel;
  final bool installedViaRoot;
  final bool launchedSystemInstaller;
  final String message;

  const CloneBuildResult({
    required this.ok,
    required this.outputApkPath,
    required this.targetPkg,
    required this.cloneLabel,
    required this.installedViaRoot,
    required this.launchedSystemInstaller,
    required this.message,
  });

  factory CloneBuildResult.fromMap(Map<dynamic, dynamic> m) {
    return CloneBuildResult(
      ok: m['ok'] == true,
      outputApkPath: m['outputApkPath']?.toString() ?? '',
      targetPkg: m['targetPkg']?.toString() ?? '',
      cloneLabel: m['cloneLabel']?.toString() ?? '',
      installedViaRoot: m['installedViaRoot'] == true,
      launchedSystemInstaller: m['launchedSystemInstaller'] == true,
      message: m['message']?.toString() ?? '',
    );
  }
}

class UpdateStatusInfo {
  final String installedBaseVer;
  final String lowestCloneVer;
  final String bestLocalApkPath;
  final String bestLocalApkName;
  final String bestLocalVer;
  final String onlineVer;
  final String onlineSource;
  final bool localUpdateReady;
  final bool onlineUpdateAvailable;
  final List<String> outdatedClonePkgs;
  final String sourceUrl;
  final String driveFileName;
  final String driveVer;
  final bool driveUpdateAvailable;
  final String driveError;

  const UpdateStatusInfo({
    required this.installedBaseVer,
    required this.lowestCloneVer,
    required this.bestLocalApkPath,
    required this.bestLocalApkName,
    required this.bestLocalVer,
    required this.onlineVer,
    required this.onlineSource,
    required this.localUpdateReady,
    required this.onlineUpdateAvailable,
    required this.outdatedClonePkgs,
    this.sourceUrl = '',
    this.driveFileName = '',
    this.driveVer = '',
    this.driveUpdateAvailable = false,
    this.driveError = '',
  });

  factory UpdateStatusInfo.fromMap(Map<dynamic, dynamic> m) {
    return UpdateStatusInfo(
      installedBaseVer: m['installedBaseVer']?.toString() ?? '',
      lowestCloneVer: m['lowestCloneVer']?.toString() ?? '',
      bestLocalApkPath: m['bestLocalApkPath']?.toString() ?? '',
      bestLocalApkName: m['bestLocalApkName']?.toString() ?? '',
      bestLocalVer: m['bestLocalVer']?.toString() ?? '',
      onlineVer: m['onlineVer']?.toString() ?? '',
      onlineSource: m['onlineSource']?.toString() ?? '',
      localUpdateReady: m['localUpdateReady'] == true,
      onlineUpdateAvailable: m['onlineUpdateAvailable'] == true,
      outdatedClonePkgs: (m['outdatedClonePkgs'] as List<dynamic>?)?.map((e) => e.toString()).toList() ?? const [],
      sourceUrl: m['sourceUrl']?.toString() ?? '',
      driveFileName: m['driveFileName']?.toString() ?? '',
      driveVer: m['driveVer']?.toString() ?? '',
      driveUpdateAvailable: m['driveUpdateAvailable'] == true,
      driveError: m['driveError']?.toString() ?? '',
    );
  }
}

class LicenseStatusInfo {
  final bool valid;
  final String key;
  final String tier;
  final int maxClones;
  final String boundDeviceLabel;
  final String webhookUrl;
  final String code;
  final String message;
  final String hwidPreview;
  final String serverUrl;
  final String installedAppVersion;
  final String latestAppVersion;
  final String minAppVersion;
  final bool forceUpdate;
  final String updateNotes;
  final String clonerApkUrl;
  final int updateEpoch;
  final bool hasAppUpdate;
  final bool forceUpdateRequired;
  final bool isOwner;
  final String broadcastBanner;
  final bool allowCustomScripts;
  final bool maintenanceMode;
  final bool appKillSwitch;

  const LicenseStatusInfo({
    required this.valid,
    required this.key,
    required this.tier,
    required this.maxClones,
    required this.boundDeviceLabel,
    required this.webhookUrl,
    required this.code,
    required this.message,
    required this.hwidPreview,
    required this.serverUrl,
    this.installedAppVersion = '',
    this.latestAppVersion = '',
    this.minAppVersion = '',
    this.forceUpdate = false,
    this.updateNotes = '',
    this.clonerApkUrl = '',
    this.updateEpoch = 0,
    this.hasAppUpdate = false,
    this.forceUpdateRequired = false,
    this.isOwner = false,
    this.broadcastBanner = '',
    this.allowCustomScripts = true,
    this.maintenanceMode = false,
    this.appKillSwitch = false,
  });

  factory LicenseStatusInfo.fromMap(Map<dynamic, dynamic> m) {
    return LicenseStatusInfo(
      valid: m['valid'] == true,
      key: m['key']?.toString() ?? '',
      tier: m['tier']?.toString() ?? '',
      maxClones: (m['maxClones'] as num?)?.toInt() ?? 0,
      boundDeviceLabel: m['boundDeviceLabel']?.toString() ?? '',
      webhookUrl: m['webhookUrl']?.toString() ?? '',
      code: m['code']?.toString() ?? '',
      message: m['message']?.toString() ?? '',
      hwidPreview: m['hwidPreview']?.toString() ?? '',
      serverUrl: m['serverUrl']?.toString() ?? '',
      installedAppVersion: m['installedAppVersion']?.toString() ?? '',
      latestAppVersion: m['latestAppVersion']?.toString() ?? '',
      minAppVersion: m['minAppVersion']?.toString() ?? '',
      forceUpdate: m['forceUpdate'] == true,
      updateNotes: m['updateNotes']?.toString() ?? '',
      clonerApkUrl: m['clonerApkUrl']?.toString() ?? '',
      updateEpoch: (m['updateEpoch'] as num?)?.toInt() ?? 0,
      hasAppUpdate: m['hasAppUpdate'] == true,
      forceUpdateRequired: m['forceUpdateRequired'] == true,
      isOwner: m['isOwner'] == true || (m['tier']?.toString().toLowerCase() == 'owner'),
      broadcastBanner: m['broadcastBanner']?.toString() ?? '',
      allowCustomScripts: m['allowCustomScripts'] != false,
      maintenanceMode: m['maintenanceMode'] == true,
      appKillSwitch: m['appKillSwitch'] == true,
    );
  }
}

class GamePreset {
  final String name;
  final String placeId;

  const GamePreset(this.name, this.placeId);
}

const List<GamePreset> kFamousGames = [
  GamePreset('Auto (Last Place ID)', ''),
  GamePreset('Anime Adventures', '8304191830'),
  GamePreset('Anime Vanguards', '16146832113'),
  GamePreset('Anime Crusaders', '107573139811370'),
  GamePreset('Anime Defenders', '17017769292'),
  GamePreset('Anime Last Stand', '12886143095'),
  GamePreset('Blox Fruits', '2753915549'),
  GamePreset('Fisch', '16732694052'),
  GamePreset('Grow a Garden', '126884695634066'),
  GamePreset('Steal a Brainrot', '109983668079237'),
  GamePreset('Pet Simulator 99', '8737899170'),
  GamePreset('Jujutsu Infinite', '10450270085'),
  GamePreset('Dead Rails', '116495829188952'),
  GamePreset('Blue Lock: Rivals', '18668065416'),
  GamePreset('99 Nights in the Forest', '79546208627805'),
  GamePreset('Bee Swarm Simulator', '1537690962'),
];

class CloneTargetConfig {
  final String placeId;
  final String privateServerUrl;
  final String gameName;

  const CloneTargetConfig({
    this.placeId = '',
    this.privateServerUrl = '',
    this.gameName = '',
  });

  CloneTargetConfig copyWith({
    String? placeId,
    String? privateServerUrl,
    String? gameName,
  }) {
    return CloneTargetConfig(
      placeId: placeId ?? this.placeId,
      privateServerUrl: privateServerUrl ?? this.privateServerUrl,
      gameName: gameName ?? this.gameName,
    );
  }

  Map<String, dynamic> toMap() => {
        'placeId': placeId,
        'privateServerUrl': privateServerUrl,
        'gameName': gameName,
      };

  factory CloneTargetConfig.fromMap(Map<dynamic, dynamic> m) {
    return CloneTargetConfig(
      placeId: m['placeId']?.toString() ?? '',
      privateServerUrl: m['privateServerUrl']?.toString() ?? '',
      gameName: m['gameName']?.toString() ?? '',
    );
  }
}

// A selected script stays available for manual use when its AutoExecute switch is off.
class CloneScriptConfig {
  final Map<String, bool> scripts;

  const CloneScriptConfig({this.scripts = const {}});

  Map<String, dynamic> toMap() => {'scripts': scripts};

  static Map<String, bool> read(Map<dynamic, dynamic> data, {bool shared = false}) {
    final raw = data['scripts'];
    if (raw is Map) {
      return {for (final id in const ['nousigi', 'buang', 'bigfroot', 'hinahub'])
        if (raw[id] is bool) id: raw[id] as bool};
    }
    // Before v1.0.74 each selection was a single ID and switch.
    final id = data[shared ? 'selectedScript' : 'scriptId']?.toString().trim().toLowerCase();
    if (id == null || id.isEmpty || id == 'none') return {};
    return {id: data[shared ? 'scriptAutoExecute' : 'autoExecute'] == true};
  }

  factory CloneScriptConfig.fromMap(Map<dynamic, dynamic> m) => CloneScriptConfig(scripts: read(m));
}

class RejoinerModeProfile {
  final String gameMode; // "same" | "different"
  final String targetPlaceId;
  final String targetGameName;
  final String privateServerUrl;
  final Map<String, CloneTargetConfig> perCloneTargets;
  final String scriptMode; // "same" | "different"
  final Map<String, bool> scripts;
  final Map<String, CloneScriptConfig> perCloneScripts;

  const RejoinerModeProfile({
    this.gameMode = 'same',
    this.targetPlaceId = '',
    this.targetGameName = '',
    this.privateServerUrl = '',
    this.perCloneTargets = const {},
    this.scriptMode = 'same',
    this.scripts = const {},
    this.perCloneScripts = const {},
  });

  RejoinerModeProfile copyWith({
    String? gameMode,
    String? targetPlaceId,
    String? targetGameName,
    String? privateServerUrl,
    Map<String, CloneTargetConfig>? perCloneTargets,
    String? scriptMode,
    Map<String, bool>? scripts,
    Map<String, CloneScriptConfig>? perCloneScripts,
  }) {
    return RejoinerModeProfile(
      gameMode: gameMode ?? this.gameMode,
      targetPlaceId: targetPlaceId ?? this.targetPlaceId,
      targetGameName: targetGameName ?? this.targetGameName,
      privateServerUrl: privateServerUrl ?? this.privateServerUrl,
      perCloneTargets: perCloneTargets ?? this.perCloneTargets,
      scriptMode: scriptMode ?? this.scriptMode,
      scripts: scripts ?? this.scripts,
      perCloneScripts: perCloneScripts ?? this.perCloneScripts,
    );
  }

  Map<String, dynamic> toMap() => {
        'gameMode': gameMode,
        'targetPlaceId': targetPlaceId,
        'targetGameName': targetGameName,
        'privateServerUrl': privateServerUrl,
        'perCloneTargets': perCloneTargets.map((k, v) => MapEntry(k, v.toMap())),
        'scriptMode': scriptMode,
        'scripts': scripts,
        'perCloneScripts': perCloneScripts.map((k, v) => MapEntry(k, v.toMap())),
      };

  factory RejoinerModeProfile.fromMap(Map<dynamic, dynamic> m) {
    final rawTargets = m['perCloneTargets'];
    final targets = <String, CloneTargetConfig>{};
    if (rawTargets is Map) {
      rawTargets.forEach((k, v) {
        final key = k.toString();
        if (key.isNotEmpty && v is Map) {
          targets[key] = CloneTargetConfig.fromMap(v);
        }
      });
    }
    final rawScripts = m['perCloneScripts'];
    final scripts = <String, CloneScriptConfig>{};
    if (rawScripts is Map) {
      rawScripts.forEach((k, v) {
        final key = k.toString();
        if (key.isNotEmpty && v is Map) {
          scripts[key] = CloneScriptConfig.fromMap(v);
        }
      });
    }
    return RejoinerModeProfile(
      gameMode: m['gameMode']?.toString() == 'different' ? 'different' : 'same',
      targetPlaceId: m['targetPlaceId']?.toString() ?? '',
      targetGameName: m['targetGameName']?.toString() ?? '',
      privateServerUrl: m['privateServerUrl']?.toString() ?? '',
      perCloneTargets: targets,
      scriptMode: m['scriptMode']?.toString() == 'different' ? 'different' : 'same',
      scripts: CloneScriptConfig.read(m, shared: true),
      perCloneScripts: scripts,
    );
  }
}

class RejoinerConfig {
  final String gameMode; // "same" | "different"
  final String targetPlaceId;
  final String targetGameName;
  final String privateServerUrl;
  final Map<String, CloneTargetConfig> perCloneTargets;
  final String scriptMode; // "same" | "different"
  final Map<String, bool> scripts;
  final Map<String, CloneScriptConfig> perCloneScripts;
  // Separate mode profile for Live Dashboard Mode (independent games & scripts; Delta key still shared).
  final RejoinerModeProfile? liveProfile;
  // Script IDs only. Actual keys are never part of the configuration or its backup.
  final Set<String> savedScriptKeys;
  final bool autoStartOnBoot;
  final bool autoTileOnLaunch;
  final bool antiFreezeEnabled;
  final bool autoRelaunchCrashed;
  final bool autoUpdateClones;
  final bool keepAwake;
  final bool fpsOptimization;
  final bool webhookEnabled;
  final String webhookUrl;
  final int staggerDelaySec;
  final int startupGraceSec;
  final int checkIntervalSec;

  const RejoinerConfig({
    this.gameMode = 'same',
    this.targetPlaceId = '',
    this.targetGameName = '',
    this.privateServerUrl = '',
    this.perCloneTargets = const {},
    this.scriptMode = 'same',
    this.scripts = const {},
    this.perCloneScripts = const {},
    this.liveProfile,
    this.savedScriptKeys = const {},
    this.autoStartOnBoot = true,
    this.autoTileOnLaunch = true,
    this.antiFreezeEnabled = true,
    this.autoRelaunchCrashed = true,
    this.autoUpdateClones = false,
    this.keepAwake = true,
    this.fpsOptimization = true,
    this.webhookEnabled = false,
    this.webhookUrl = '',
    this.staggerDelaySec = 15,
    this.startupGraceSec = 180,
    this.checkIntervalSec = 20,
  });

  RejoinerModeProfile normalProfile() => RejoinerModeProfile(
        gameMode: gameMode,
        targetPlaceId: targetPlaceId,
        targetGameName: targetGameName,
        privateServerUrl: privateServerUrl,
        perCloneTargets: perCloneTargets,
        scriptMode: scriptMode,
        scripts: scripts,
        perCloneScripts: perCloneScripts,
      );

  RejoinerModeProfile effectiveLiveProfile() => liveProfile ?? normalProfile();

  RejoinerConfig copyWith({
    String? gameMode,
    String? targetPlaceId,
    String? targetGameName,
    String? privateServerUrl,
    Map<String, CloneTargetConfig>? perCloneTargets,
    String? scriptMode,
    Map<String, bool>? scripts,
    Map<String, CloneScriptConfig>? perCloneScripts,
    RejoinerModeProfile? liveProfile,
    bool? autoStartOnBoot,
    bool? autoTileOnLaunch,
    bool? antiFreezeEnabled,
    bool? autoRelaunchCrashed,
    bool? autoUpdateClones,
    bool? keepAwake,
    bool? fpsOptimization,
    bool? webhookEnabled,
    String? webhookUrl,
    int? staggerDelaySec,
    int? startupGraceSec,
    int? checkIntervalSec,
  }) {
    return RejoinerConfig(
      gameMode: gameMode ?? this.gameMode,
      targetPlaceId: targetPlaceId ?? this.targetPlaceId,
      targetGameName: targetGameName ?? this.targetGameName,
      privateServerUrl: privateServerUrl ?? this.privateServerUrl,
      perCloneTargets: perCloneTargets ?? this.perCloneTargets,
      scriptMode: scriptMode ?? this.scriptMode,
      scripts: scripts ?? this.scripts,
      perCloneScripts: perCloneScripts ?? this.perCloneScripts,
      liveProfile: liveProfile ?? this.liveProfile,
      savedScriptKeys: savedScriptKeys,
      autoStartOnBoot: autoStartOnBoot ?? this.autoStartOnBoot,
      autoTileOnLaunch: autoTileOnLaunch ?? this.autoTileOnLaunch,
      antiFreezeEnabled: antiFreezeEnabled ?? this.antiFreezeEnabled,
      autoRelaunchCrashed: autoRelaunchCrashed ?? this.autoRelaunchCrashed,
      autoUpdateClones: autoUpdateClones ?? this.autoUpdateClones,
      keepAwake: keepAwake ?? this.keepAwake,
      fpsOptimization: fpsOptimization ?? this.fpsOptimization,
      webhookEnabled: webhookEnabled ?? this.webhookEnabled,
      webhookUrl: webhookUrl ?? this.webhookUrl,
      staggerDelaySec: staggerDelaySec ?? this.staggerDelaySec,
      startupGraceSec: startupGraceSec ?? this.startupGraceSec,
      checkIntervalSec: checkIntervalSec ?? this.checkIntervalSec,
    );
  }

  Map<String, dynamic> toMap() => {
        'gameMode': gameMode,
        'targetPlaceId': targetPlaceId,
        'targetGameName': targetGameName,
        'privateServerUrl': privateServerUrl,
        'perCloneTargets': perCloneTargets.map((k, v) => MapEntry(k, v.toMap())),
        'scriptMode': scriptMode,
        'scripts': scripts,
        'perCloneScripts': perCloneScripts.map((k, v) => MapEntry(k, v.toMap())),
        if (liveProfile != null) 'liveProfile': liveProfile!.toMap(),
        'autoStartOnBoot': autoStartOnBoot,
        'autoTileOnLaunch': autoTileOnLaunch,
        'antiFreezeEnabled': antiFreezeEnabled,
        'autoRelaunchCrashed': autoRelaunchCrashed,
        'autoUpdateClones': autoUpdateClones,
        'keepAwake': keepAwake,
        'fpsOptimization': fpsOptimization,
        'webhookEnabled': webhookEnabled,
        'webhookUrl': webhookUrl,
        'staggerDelaySec': staggerDelaySec,
        'startupGraceSec': startupGraceSec,
        'checkIntervalSec': checkIntervalSec,
      };

  factory RejoinerConfig.fromMap(Map<dynamic, dynamic> m) {
    final rawTargets = m['perCloneTargets'];
    final targets = <String, CloneTargetConfig>{};
    if (rawTargets is Map) {
      rawTargets.forEach((k, v) {
        final key = k.toString();
        if (key.isNotEmpty && v is Map) {
          targets[key] = CloneTargetConfig.fromMap(v);
        }
      });
    }
    final rawScripts = m['perCloneScripts'];
    final scripts = <String, CloneScriptConfig>{};
    if (rawScripts is Map) {
      rawScripts.forEach((k, v) {
        final key = k.toString();
        if (key.isNotEmpty && v is Map) {
          scripts[key] = CloneScriptConfig.fromMap(v);
        }
      });
    }
    final rawLive = m['liveProfile'];
    final parsedLive = rawLive is Map ? RejoinerModeProfile.fromMap(rawLive) : null;
    return RejoinerConfig(
      gameMode: m['gameMode']?.toString() == 'different' ? 'different' : 'same',
      targetPlaceId: m['targetPlaceId']?.toString() ?? '',
      targetGameName: m['targetGameName']?.toString() ?? '',
      privateServerUrl: m['privateServerUrl']?.toString() ?? '',
      perCloneTargets: targets,
      scriptMode: m['scriptMode']?.toString() == 'different' ? 'different' : 'same',
      scripts: CloneScriptConfig.read(m, shared: true),
      perCloneScripts: scripts,
      liveProfile: parsedLive,
      savedScriptKeys: (m['savedScriptKeys'] as List?)?.whereType<String>().toSet() ?? const {},
      autoStartOnBoot: m['autoStartOnBoot'] != false,
      autoTileOnLaunch: m['autoTileOnLaunch'] != false,
      antiFreezeEnabled: m['antiFreezeEnabled'] != false,
      autoRelaunchCrashed: m['autoRelaunchCrashed'] != false,
      autoUpdateClones: m['autoUpdateClones'] == true,
      keepAwake: m['keepAwake'] != false,
      fpsOptimization: m['fpsOptimization'] != false,
      webhookEnabled: m['webhookEnabled'] == true,
      webhookUrl: m['webhookUrl']?.toString() ?? '',
      staggerDelaySec: ((m['staggerDelaySec'] as num?)?.toInt() ?? 15).clamp(5, 60),
      startupGraceSec: ((m['startupGraceSec'] as num?)?.toInt() ?? 180).clamp(45, 360),
      checkIntervalSec: ((m['checkIntervalSec'] as num?)?.toInt() ?? 20).clamp(10, 60),
    );
  }
}

class RejoinerCloneStatus {
  final String pkg;
  final String label;
  final String username;
  final int userId;
  final String avatarUrl;
  final String targetGame;
  final int slotNumber;
  final String versionName;
  final int ramMb;
  final int pingMs;
  final bool isRunning;
  final bool isLoggedOut;
  final bool isHeadless;
  final String state; // RUNNING | STARTING | FROZEN | LOGGED OUT | PAUSED | STOPPED
  final String detail;
  final int relaunchCount;
  final int lastLaunchAtMs;
  final Uint8List? iconBytes;

  const RejoinerCloneStatus({
    required this.pkg,
    required this.label,
    this.username = '',
    this.userId = 0,
    this.avatarUrl = '',
    this.targetGame = '',
    required this.slotNumber,
    required this.versionName,
    required this.ramMb,
    this.pingMs = 0,
    required this.isRunning,
    this.isLoggedOut = false,
    this.isHeadless = false,
    required this.state,
    required this.detail,
    required this.relaunchCount,
    required this.lastLaunchAtMs,
    this.iconBytes,
  });

  factory RejoinerCloneStatus.fromMap(Map<dynamic, dynamic> m) {
    final b64 = m['iconB64']?.toString();
    return RejoinerCloneStatus(
      pkg: m['pkg']?.toString() ?? '',
      label: m['label']?.toString() ?? 'Clone',
      username: m['username']?.toString() ?? '',
      userId: (m['userId'] as num?)?.toInt() ?? 0,
      avatarUrl: m['avatarUrl']?.toString() ?? '',
      targetGame: m['targetGame']?.toString() ?? '',
      slotNumber: (m['slotNumber'] as num?)?.toInt() ?? 1,
      versionName: m['versionName']?.toString() ?? '',
      ramMb: (m['ramMb'] as num?)?.toInt() ?? 0,
      pingMs: (m['pingMs'] as num?)?.toInt() ?? 0,
      isRunning: m['isRunning'] == true,
      isLoggedOut: m['isLoggedOut'] == true,
      isHeadless: m['isHeadless'] == true || (m['pkg']?.toString().startsWith('com.roblox.live') ?? false),
      state: m['state']?.toString() ?? 'STOPPED',
      detail: m['detail']?.toString() ?? 'Not running',
      relaunchCount: (m['relaunchCount'] as num?)?.toInt() ?? 0,
      lastLaunchAtMs: (m['lastLaunchAtMs'] as num?)?.toInt() ?? 0,
      iconBytes: (b64 != null && b64.isNotEmpty) ? _safeB64(b64) : null,
    );
  }
}

class RejoinerStatusInfo {
  final bool running;
  final bool paused;
  final int startedAtMs;
  final int lastTickAtMs;
  final int totalRelaunches;
  final List<RejoinerCloneStatus> clones;

  const RejoinerStatusInfo({
    this.running = false,
    this.paused = false,
    this.startedAtMs = 0,
    this.lastTickAtMs = 0,
    this.totalRelaunches = 0,
    this.clones = const [],
  });

  factory RejoinerStatusInfo.fromMap(Map<dynamic, dynamic> m) {
    final rawList = m['clones'] as List<dynamic>? ?? const [];
    return RejoinerStatusInfo(
      running: m['running'] == true,
      paused: m['paused'] == true,
      startedAtMs: (m['startedAtMs'] as num?)?.toInt() ?? 0,
      lastTickAtMs: (m['lastTickAtMs'] as num?)?.toInt() ?? 0,
      totalRelaunches: (m['totalRelaunches'] as num?)?.toInt() ?? 0,
      clones: rawList.whereType<Map>().map(RejoinerCloneStatus.fromMap).toList(),
    );
  }
}

Uint8List? _safeB64(String b64) {
  try {
    return base64Decode(b64);
  } catch (_) {
    return null;
  }
}
