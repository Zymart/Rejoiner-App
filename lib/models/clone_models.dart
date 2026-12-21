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

String targetPackageForSlot(String sourcePkg, int slotNumber) {
  final idx = (slotNumber - 1).clamp(0, kRobloxSlotPresets.length - 1);
  if (sourcePkg == 'com.roblox.client' || sourcePkg.startsWith('com.roblox.')) {
    return kRobloxSlotPresets[idx].fullPkg;
  }
  return '$sourcePkg.clone$slotNumber';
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
    );
  }
}
