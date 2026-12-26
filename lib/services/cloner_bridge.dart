import 'package:flutter/services.dart';
import '../models/clone_models.dart';

class ClonerBridge {
  static const MethodChannel _method = MethodChannel('com.roblox.cloner/engine');
  static const EventChannel _progress = EventChannel('com.roblox.cloner/progress');

  static Stream<CloneProgressEvent> progressStream() {
    return _progress.receiveBroadcastStream().map((ev) {
      if (ev is Map) return CloneProgressEvent.fromMap(ev);
      return const CloneProgressEvent(stage: 'patch', percent: 0, detail: '');
    });
  }

  static Future<SystemReadiness> getSystemReadiness() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('getSystemReadiness');
    return SystemReadiness.fromMap(res ?? const {});
  }

  static Future<List<SourceApkInfo>> scanInstalledSources() async {
    final list = await _method.invokeMethod<List<dynamic>>('scanInstalledSources') ?? const [];
    return list.whereType<Map>().map(SourceApkInfo.fromInstalledMap).toList();
  }

  static Future<List<SourceApkInfo>> scanStorageApks() async {
    final list = await _method.invokeMethod<List<dynamic>>('scanStorageApks') ?? const [];
    return list.whereType<Map>().map(SourceApkInfo.fromStorageMap).toList();
  }

  static Future<SourceApkInfo?> inspectApkFile(String path) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('inspectApkFile', {'path': path});
    if (res == null || res['ok'] != true) return null;
    return SourceApkInfo.fromStorageMap(res);
  }

  static Future<SourceApkInfo?> pickApkFile({required bool delta}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('pickApkFile');
    if (res == null) return null;
    return SourceApkInfo(
      sourceType: 'uri',
      sourceValue: res['uri']?.toString() ?? '',
      pkg: 'com.roblox.client',
      label: res['name']?.toString() ?? 'Picked Roblox APK',
      versionName: 'Picked APK',
      versionCode: 0,
      sizeMb: 0,
      // The native installer checks the selected edition after opening the URI.
      isDelta: delta,
    );
  }

  static Future<List<InstalledClone>> listInstalledClones() async {
    final list = await _method.invokeMethod<List<dynamic>>('listInstalledClones') ?? const [];
    return list.whereType<Map>().map(InstalledClone.fromMap).toList();
  }

  static Future<CloneBuildResult> cloneApk(CloneBuildRequest req) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('cloneApk', req.toMap());
    return CloneBuildResult.fromMap(res ?? const {'ok': false, 'message': 'No native response'});
  }

  static Future<bool> launchClone(String pkg) async =>
      (await _method.invokeMethod<bool>('launchClone', {'pkg': pkg})) == true;

  static Future<bool> stopClone(String pkg) async =>
      (await _method.invokeMethod<bool>('stopClone', {'pkg': pkg})) == true;

  static Future<bool> clearCloneCache(String pkg) async =>
      (await _method.invokeMethod<bool>('clearCloneCache', {'pkg': pkg})) == true;

  static Future<bool> uninstallClone(String pkg) async =>
      (await _method.invokeMethod<bool>('uninstallClone', {'pkg': pkg})) == true;

  static Future<int> applyGridPreset(List<String> pkgs, String preset) async =>
      (await _method.invokeMethod<int>('applyGridPreset', {'pkgs': pkgs, 'preset': preset})) ?? 0;

  static Future<int> killAllClones(List<String> pkgs) async =>
      (await _method.invokeMethod<int>('killAllClones', {'pkgs': pkgs})) ?? 0;

  static Future<void> requestOverlayPermission() async =>
      _method.invokeMethod('requestOverlayPermission');

  static Future<void> requestAllFilesPermission() async =>
      _method.invokeMethod('requestAllFilesPermission');

  static Future<bool> cleanupTempApks({
    String? sourcePath,
    bool deleteStagedOutputs = true,
  }) async =>
      (await _method.invokeMethod<bool>(
        'cleanupTempApks',
        {
          if (sourcePath != null && sourcePath.trim().isNotEmpty) 'sourcePath': sourcePath.trim(),
          'deleteStagedOutputs': deleteStagedOutputs,
        },
      )) == true;

  static Future<bool> grantRootPermissions() async =>
      (await _method.invokeMethod<bool>('grantRootPermissions')) == true;

  static Future<Map<String, dynamic>> optimizeDeviceForClones() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('optimizeDeviceForClones');
    return {
      'ok': res?['ok'] == true,
      'disabledCount': (res?['disabledCount'] as num?)?.toInt() ?? 0,
      'freedMb': (res?['freedMb'] as num?)?.toInt() ?? 0,
      'memAfterMb': (res?['memAfterMb'] as num?)?.toInt() ?? 0,
      'message': res?['message']?.toString() ?? 'Optimization finished.',
    };
  }

  static Future<Map<String, dynamic>> restoreDeviceDefaults() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('restoreDeviceDefaults');
    return {
      'ok': res?['ok'] == true,
      'restoredCount': (res?['restoredCount'] as num?)?.toInt() ?? 0,
      'message': res?['message']?.toString() ?? 'Restored system services.',
    };
  }

  static Future<int> applyPotatoFFlagsNow({bool enabled = true, int fpsCap = 30}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'applyPotatoFFlagsNow',
      {'enabled': enabled, 'fpsCap': fpsCap},
    );
    return (res?['appliedCount'] as num?)?.toInt() ?? 0;
  }

  static Future<UpdateStatusInfo> checkUpdates({bool checkRemote = true}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('checkUpdates', {'checkRemote': checkRemote});
    return UpdateStatusInfo.fromMap(res ?? const {});
  }

  static Future<String> getDriveSource() async =>
      (await _method.invokeMethod<String>('getDriveSource')) ?? '';

  static Future<bool> setDriveSource(String url) async =>
      (await _method.invokeMethod<bool>('setDriveSource', {'url': url.trim()})) == true;

  static Future<Map<String, dynamic>> downloadFromDrive({String? url}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'downloadFromDrive',
      url != null && url.trim().isNotEmpty ? {'url': url.trim()} : null,
    );
    return {
      'ok': res?['ok'] == true,
      'path': res?['path']?.toString() ?? '',
      'name': res?['name']?.toString() ?? 'Delta.apk',
      'version': res?['version']?.toString() ?? '',
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<Map<String, String>?> openDeltaBrowser({String? url}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'openDeltaBrowser',
      url != null ? {'url': url} : null,
    );
    if (res == null || res['ok'] != true) return null;
    return {
      'path': res['path']?.toString() ?? '',
      'name': res['name']?.toString() ?? 'Delta.apk',
    };
  }

  static Future<LicenseStatusInfo> getLicenseStatus({bool forceCheck = true}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'getLicenseStatus',
      {'forceCheck': forceCheck},
    );
    return LicenseStatusInfo.fromMap(res ?? const {});
  }

  static Future<LicenseStatusInfo> activateLicense(String key, {String? serverUrl}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'activateLicense',
      {
        'key': key.trim(),
        if (serverUrl != null && serverUrl.trim().isNotEmpty) 'serverUrl': serverUrl.trim(),
      },
    );
    return LicenseStatusInfo.fromMap(res ?? const {});
  }

  static Future<Map<String, dynamic>> startAppEmailLogin(
    String email,
    String password, {
    String? serverUrl,
  }) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'startAppEmailLogin',
      {
        'email': email.trim(),
        'password': password,
        if (serverUrl != null && serverUrl.trim().isNotEmpty) 'serverUrl': serverUrl.trim(),
      },
    );
    return {
      'ok': res?['ok'] == true,
      'challengeId': res?['challengeId']?.toString() ?? '',
      'cooldownSec': (res?['cooldownSec'] as num?)?.toInt() ?? 30,
      'code': res?['code']?.toString() ?? '',
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<Map<String, dynamic>> resendAppLoginCode(
    String challengeId, {
    String? serverUrl,
  }) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'resendAppLoginCode',
      {
        'challengeId': challengeId.trim(),
        if (serverUrl != null && serverUrl.trim().isNotEmpty) 'serverUrl': serverUrl.trim(),
      },
    );
    return {
      'ok': res?['ok'] == true,
      'challengeId': res?['challengeId']?.toString() ?? challengeId.trim(),
      'cooldownSec': (res?['cooldownSec'] as num?)?.toInt() ?? 30,
      'code': res?['code']?.toString() ?? '',
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<Map<String, dynamic>> resetAppAccountKeyHwid(
    String selectionToken,
    String keyId, {
    String? serverUrl,
  }) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'resetAppAccountKeyHwid',
      {
        'selectionToken': selectionToken.trim(),
        'keyId': keyId.trim(),
        if (serverUrl != null && serverUrl.trim().isNotEmpty) 'serverUrl': serverUrl.trim(),
      },
    );
    final rawKeys = (res?['keys'] as List<dynamic>?) ?? const [];
    final parsedKeys = rawKeys
        .whereType<Map>()
        .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
        .toList();
    return {
      'ok': res?['ok'] == true,
      'resetKeyId': res?['resetKeyId']?.toString() ?? keyId.trim(),
      'keys': parsedKeys,
      'code': res?['code']?.toString() ?? '',
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<Map<String, dynamic>> verifyAppLoginCode(
    String challengeId,
    String code, {
    String? serverUrl,
  }) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'verifyAppLoginCode',
      {
        'challengeId': challengeId.trim(),
        'code': code.trim(),
        if (serverUrl != null && serverUrl.trim().isNotEmpty) 'serverUrl': serverUrl.trim(),
      },
    );
    final rawKeys = (res?['keys'] as List<dynamic>?) ?? const [];
    final parsedKeys = rawKeys
        .whereType<Map>()
        .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
        .toList();
    return {
      'ok': res?['ok'] == true,
      'selectionToken': res?['selectionToken']?.toString() ?? '',
      'email': res?['email']?.toString() ?? '',
      'username': res?['username']?.toString() ?? '',
      'keys': parsedKeys,
      'code': res?['code']?.toString() ?? '',
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<Map<String, dynamic>> refreshAppAccountKeys(
    String selectionToken, {
    String? serverUrl,
  }) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'refreshAppAccountKeys',
      {
        'selectionToken': selectionToken.trim(),
        if (serverUrl != null && serverUrl.trim().isNotEmpty) 'serverUrl': serverUrl.trim(),
      },
    );
    final rawKeys = (res?['keys'] as List<dynamic>?) ?? const [];
    final parsedKeys = rawKeys
        .whereType<Map>()
        .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
        .toList();
    return {
      'ok': res?['ok'] == true,
      'keys': parsedKeys,
      'code': res?['code']?.toString() ?? '',
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<LicenseStatusInfo> selectAppAccountKey(
    String selectionToken,
    String keyId, {
    String? serverUrl,
  }) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'selectAppAccountKey',
      {
        'selectionToken': selectionToken.trim(),
        'keyId': keyId.trim(),
        if (serverUrl != null && serverUrl.trim().isNotEmpty) 'serverUrl': serverUrl.trim(),
      },
    );
    return LicenseStatusInfo.fromMap(res ?? const {});
  }

  static Future<Map<String, dynamic>> ownerAppAction(
    String action, [
    Map<String, dynamic>? params,
  ]) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'ownerAppAction',
      {
        'action': action,
        'params': params ?? const <String, dynamic>{},
      },
    );
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<LicenseStatusInfo> logoutLicense() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('logoutLicense');
    return LicenseStatusInfo.fromMap(res ?? const {});
  }

  static Future<Map<String, dynamic>> installSelfUpdate({String? url}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'installSelfUpdate',
      url != null && url.trim().isNotEmpty ? {'url': url.trim()} : null,
    );
    return {
      'ok': res?['ok'] == true,
      'installedViaRoot': res?['installedViaRoot'] == true,
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<bool> openExternalUrl(String url) async =>
      (await _method.invokeMethod<bool>('openExternalUrl', {'url': url.trim()})) == true;

  static Future<RejoinerConfig> getRejoinerConfig() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('getRejoinerConfig');
    return RejoinerConfig.fromMap(res ?? const {});
  }

  static Future<RejoinerConfig> saveRejoinerConfig(RejoinerConfig cfg, {Map<String, String> keyEdits = const {}, void Function(String)? onWarning}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('saveRejoinerConfig', {
      ...cfg.toMap(),
      if (keyEdits.isNotEmpty) 'scriptKeyEdits': keyEdits,
    });
    final warning = res?['scriptWarning'];
    if (warning is String && warning.isNotEmpty) onWarning?.call(warning);
    return RejoinerConfig.fromMap(res ?? cfg.toMap());
  }

  static Future<RejoinerStatusInfo> getRejoinerStatus() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('getRejoinerStatus');
    return RejoinerStatusInfo.fromMap(res ?? const {});
  }

  static Future<Map<String, dynamic>> startRejoiner() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('startRejoiner');
    return {
      'ok': res?['ok'] == true,
      'running': res?['running'] == true,
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<Map<String, dynamic>> pauseRejoiner() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('pauseRejoiner');
    return {
      'ok': res?['ok'] == true,
      'running': res?['running'] == true,
      'paused': res?['paused'] == true,
    };
  }

  static Future<Map<String, dynamic>> resumeRejoiner() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('resumeRejoiner');
    return {
      'ok': res?['ok'] == true,
      'running': res?['running'] == true,
      'paused': res?['paused'] == true,
    };
  }

  static Future<Map<String, dynamic>> stopRejoiner() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('stopRejoiner');
    return {
      'ok': res?['ok'] == true,
      'running': res?['running'] == true,
      'paused': res?['paused'] == true,
    };
  }

  static Future<Map<String, dynamic>> testRejoinerWebhook(String url) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'testRejoinerWebhook',
      {'url': url.trim()},
    );
    return {
      'ok': res?['ok'] == true,
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<Map<String, dynamic>> inspectModeAccounts({
    required bool fromLive,
    required bool toLive,
  }) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'inspectModeAccounts',
      {'fromLive': fromLive, 'toLive': toLive},
    );
    if (res == null) return const {'case': 'none'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> migrateModeAccounts({
    required bool fromLive,
    required bool toLive,
  }) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'migrateModeAccounts',
      {'fromLive': fromLive, 'toLive': toLive},
    );
    return {
      'ok': res?['ok'] == true,
      'migratedCount': (res?['migratedCount'] as num?)?.toInt() ?? 0,
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<Map<String, dynamic>> logoutModeAccounts({required bool liveMode}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'logoutModeAccounts',
      {'liveMode': liveMode},
    );
    return {
      'ok': res?['ok'] == true,
      'clearedCount': (res?['clearedCount'] as num?)?.toInt() ?? 0,
      'message': res?['message']?.toString() ?? '',
    };
  }

  static Future<Map<String, dynamic>> fmGetOverview() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmGetOverview');
    if (res == null) return const {};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmListDir(String path, {bool showHidden = true}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'fmListDir',
      {'path': path, 'showHidden': showHidden},
    );
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmSearchFiles(String path, String query) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'fmSearchFiles',
      {'path': path, 'query': query},
    );
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmReadFile(String path) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmReadFile', {'path': path});
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmWriteFile(String path, String content) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'fmWriteFile',
      {'path': path, 'content': content},
    );
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmDeletePaths(List<String> paths) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmDeletePaths', {'paths': paths});
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmCreateDir(String path) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmCreateDir', {'path': path});
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmRenamePath(String src, String newName) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'fmRenamePath',
      {'src': src, 'newName': newName},
    );
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmCopyOrMove(List<String> sources, String destDir, {required bool move}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'fmCopyOrMove',
      {'sources': sources, 'destDir': destDir, 'move': move},
    );
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmChmodPath(String path, String mode, {bool recursive = false}) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'fmChmodPath',
      {'path': path, 'mode': mode, 'recursive': recursive},
    );
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmFixMediaPerms(String path) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmFixMediaPerms', {'path': path});
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmListZip(String path) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmListZip', {'path': path});
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmExtractZip(String zipPath, String destDir) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'fmExtractZip',
      {'zipPath': zipPath, 'destDir': destDir},
    );
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmCompressZip(List<String> sources, String zipPath) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>(
      'fmCompressZip',
      {'sources': sources, 'zipPath': zipPath},
    );
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmInstallApk(String path) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmInstallApk', {'path': path});
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmPullWorkspaceToMaster(String path) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmPullWorkspaceToMaster', {'path': path});
    if (res == null) return const {'ok': false, 'message': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmWatchStart(String pkg) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmWatchStart', {'pkg': pkg});
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmWatchPoll() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmWatchPoll');
    if (res == null) return const {'ok': false, 'active': false, 'events': []};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmWatchStop() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmWatchStop');
    if (res == null) return const {'ok': true, 'active': false};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmWatchClear() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmWatchClear');
    if (res == null) return const {'ok': true, 'active': false, 'logs': []};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmInspectKeys(String pkg) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmInspectKeys', {'pkg': pkg});
    if (res == null) return const {'ok': false, 'error': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmApplyManualKey(String key) async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmApplyManualKey', {'key': key});
    if (res == null) return const {'ok': false, 'message': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }

  static Future<Map<String, dynamic>> fmSyncAllNow() async {
    final res = await _method.invokeMethod<Map<dynamic, dynamic>>('fmSyncAllNow');
    if (res == null) return const {'ok': false, 'message': 'No response'};
    return res.map((k, v) => MapEntry(k.toString(), v));
  }
}
