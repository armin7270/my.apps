import 'dart:async';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/updater.dart';

void main() {
  test('update source is Google Drive only', () {
    final url = driveDirectUrl('abc123');
    expect(url, startsWith('https://drive.usercontent.google.com/'));
    expect(url, isNot(contains('github')));
  });

  test('current version is 3.0.40+2041', () {
    expect(currentVersion, '3.0.40');
    expect(currentVersionCode, 2041);
  });

  test('android update never self-installs (Play Protect)', () {
    // 3.0.29: no REQUEST_INSTALL_PACKAGES, no in-app APK install; the
    // official Drive download opens in the browser instead.
    final paths =
        File('android/app/src/main/res/xml/file_paths.xml').readAsStringSync();
    expect(paths, isNot(contains('name="updates"')));
    final activity = File(
            'android/app/src/main/kotlin/ir/tipstopnetwork/app/MainActivity.kt')
        .readAsStringSync();
    expect(activity, contains('"openUpdateDownload"'));
    expect(activity, contains('drive.usercontent.google.com'));
  });

  test('newer code wins, same/older does not', () {
    UpdateInfo info(int code) => UpdateInfo(
        version: 'x', code: code, apkFileId: 'id', sha256: 'a' * 64, size: 1);
    expect(info(currentVersionCode + 1).isNewer, isTrue);
    expect(info(currentVersionCode).isNewer, isFalse);
    expect(info(currentVersionCode - 1).isNewer, isFalse);
  });

  test('manifest v2: each platform gets its own file', () {
    final manifest = <String, dynamic>{
      'version': '3.0.20',
      'code': 21,
      // Legacy top-level = Android universal APK (old clients).
      'apkFileId': 'apk-id',
      'sha256': 'a' * 64,
      'size': 100,
      'android': {
        'fileId': 'apk-id',
        'sha256': 'a' * 64,
        'size': 100,
        'fileName': 'TipFree-Android-universal.apk',
      },
      'windows': {
        'fileId': 'setup-id',
        'sha256': 'b' * 64,
        'size': 200,
        'fileName': 'TipFree-3.0.20-Setup.exe',
      },
    };
    final win =
        UpdateInfo.fromJson(manifest, platform: UpdatePlatform.windows);
    expect(win.fileId, 'setup-id');
    expect(win.downloadFileName, endsWith('-Setup.exe'));
    expect(win.size, 200);
    final and =
        UpdateInfo.fromJson(manifest, platform: UpdatePlatform.android);
    expect(and.fileId, 'apk-id');
    expect(and.downloadFileName, endsWith('.apk'));
  });

  test('per-platform version/code: Android-only release is no Windows update',
      () {
    // Regression 2026-12-18: Android 3.0.21+22 shipped, top level
    // moved to 3.0.21/22, windows section stayed on the 3.0.20 Setup.
    // Windows read version/code from the top level, saw an update,
    // reinstalled its own 3.0.20 and looped. Each platform must read
    // version/code from its own section.
    Map<String, dynamic> manifest(int winCode, String winVersion) => {
          'version': '3.0.21',
          'code': 22,
          'apkFileId': 'apk-id',
          'sha256': 'a' * 64,
          'size': 100,
          'android': {
            'version': '3.0.21',
            'code': 22,
            'fileId': 'apk-id',
            'sha256': 'a' * 64,
            'size': 100,
            'fileName': 'TipFree-Android-universal.apk',
          },
          'windows': {
            'version': winVersion,
            'code': winCode,
            'fileId': 'setup-id',
            'sha256': 'b' * 64,
            'size': 200,
            'fileName': 'TipFree-$winVersion-Setup.exe',
          },
        };
    // Windows still on 3.0.20/21 while Android/top level is 3.0.21/22:
    // an installed Windows 3.0.20+21 (code 21) must NOT see an update.
    final stale = UpdateInfo.fromJson(manifest(21, '3.0.20'),
        platform: UpdatePlatform.windows);
    expect(stale.version, '3.0.20');
    expect(stale.code, 21);
    expect(stale.code > 21, isFalse,
        reason: 'Android-only 3.0.21 must not look like a Windows update');
    // A genuinely newer Windows section IS an update.
    final fresh = UpdateInfo.fromJson(manifest(30, '3.2.5'),
        platform: UpdatePlatform.windows);
    expect(fresh.version, '3.2.5');
    expect(fresh.code, 30);
    expect(fresh.isNewer, isTrue);
    // Android reads its own section too.
    final and = UpdateInfo.fromJson(manifest(21, '3.0.20'),
        platform: UpdatePlatform.android);
    expect(and.version, '3.0.21');
    expect(and.code, 22);
    // Old manifest: section without version/code falls back to top.
    final legacy = UpdateInfo.fromJson(
      {
        'version': '3.0.20',
        'code': 21,
        'windows': {
          'fileId': 'setup-id',
          'sha256': 'b' * 64,
          'size': 200,
          'fileName': 'TipFree-3.0.20-Setup.exe',
        },
      },
      platform: UpdatePlatform.windows,
    );
    expect(legacy.version, '3.0.20');
    expect(legacy.code, 21);
  });

  test('legacy manifest on Windows refuses the Android APK', () {
    // Regression 3.0.18: Windows downloaded the APK, then failed.
    final win = UpdateInfo.fromJson(
      {
        'version': '3.0.19',
        'code': 20,
        'apkFileId': 'apk-id',
        'sha256': 'a' * 64,
        'size': 100,
      },
      platform: UpdatePlatform.windows,
    );
    expect(win.fileId, isEmpty);
    expect(win.size, 0);
  });

  test('windows installs Setup, android opens Drive in browser', () {
    final win = File('windows/runner/engine_channel_handler.cpp')
        .readAsStringSync();
    expect(win, contains('"installUpdate"'));
    expect(win, contains('"updateDir"'));
    expect(win, contains('ShellExecuteW'));
    final main = File('lib/main.dart').readAsStringSync();
    expect(main, contains("'installUpdate'"));
    expect(main, contains("'openUpdateDownload'"));
    expect(main, isNot(contains("'installApk'")));
    final manifest =
        File('android/app/src/main/AndroidManifest.xml').readAsStringSync();
    expect(manifest, isNot(contains('REQUEST_INSTALL_PACKAGES"')));
    expect(manifest, isNot(contains('ACCESS_COARSE_LOCATION')));
    expect(manifest, isNot(contains('QUERY_ALL_PACKAGES"')));
    expect(manifest, isNot(contains('SYSTEM_ALERT_WINDOW')));
    expect(manifest, isNot(contains('BIND_ACCESSIBILITY_SERVICE')));
    expect(manifest, isNot(contains('RECORD_AUDIO')));
  });

  test('auto-check runs on every open, no time throttle', () {
    final now = DateTime(2026, 12, 17, 17, 40);
    // Regression: 3.0.6 checked at 17:27 and the 6h throttle hid 3.0.7.
    expect(shouldAutoCheck(DateTime(2026, 12, 17, 17, 27), now), isTrue);
    expect(shouldAutoCheck(now, now), isTrue);
    expect(shouldAutoCheck(null, now), isTrue);
    expect(autoCheckThrottle, Duration.zero);
  });

  test('gate: one auto check per session, manual always runs', () {
    final gate = UpdateCheckGate();
    expect(gate.claimAutoCheck(), isTrue);
    expect(gate.claimAutoCheck(), isFalse);
    expect(gate.claimManualCheck(), isTrue);
    expect(gate.claimManualCheck(), isTrue);
    expect(UpdateCheckGate().claimAutoCheck(), isTrue);
  });

  test('clear Persian reason for every update failure kind', () {
    String fa(UpdateErrorKind k) =>
        describeUpdateError(UpdateException(k, 'x'), fa: true);
    expect(fa(UpdateErrorKind.stalled), contains('متوقف شد'));
    expect(fa(UpdateErrorKind.network), contains('قطع شد'));
    expect(fa(UpdateErrorKind.sizeMismatch), contains('کامل نیست'));
    expect(fa(UpdateErrorKind.shaMismatch), contains('راستی‌آزمایی'));
    expect(describeUpdateError(TimeoutException('t'), fa: true),
        contains('متوقف شد'));
    expect(describeUpdateError(const SocketException('s'), fa: false),
        contains('Connection dropped'));
  });

  test('download stream reports progress and writes all bytes', () async {
    final dir = await Directory.systemTemp.createTemp('upd-test');
    addTearDown(() => dir.delete(recursive: true));
    final file = File('${dir.path}/a.apk');
    final seen = <double>[];
    final received = await downloadStreamToFile(
      Stream.fromIterable([
        List.filled(40, 1),
        List.filled(60, 2),
      ]),
      file,
      expectedSize: 100,
      onProgress: seen.add,
    );
    expect(received, 100);
    expect(seen, [0.4, 1.0]);
    expect(await file.length(), 100);
  });

  test('stalled stream aborts, deletes partial file, says why', () async {
    final dir = await Directory.systemTemp.createTemp('upd-stall');
    addTearDown(() => dir.delete(recursive: true));
    final file = File('${dir.path}/a.apk');
    final controller = StreamController<List<int>>();
    addTearDown(controller.close);
    final future = downloadStreamToFile(
      controller.stream,
      file,
      expectedSize: 100,
      stallTimeout: const Duration(milliseconds: 150),
    );
    controller.add(List.filled(10, 1));
    await expectLater(
      future,
      throwsA(isA<UpdateException>()
          .having((e) => e.kind, 'kind', UpdateErrorKind.stalled)),
    );
    expect(await file.exists(), isFalse,
        reason: 'partial file must be deleted on stall');
  });
}
