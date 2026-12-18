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

  test('current version is 3.0.20+21', () {
    expect(currentVersion, '3.0.20');
    expect(currentVersionCode, 21);
  });

  test('update APK lives under the FileProvider cache root', () {
    // Regression 3.0.10: APK downloaded into code_cache (systemTemp)
    // but file_paths.xml only exposes cacheDir -> installer failed
    // with "Failed to find configured root".
    final paths =
        File('android/app/src/main/res/xml/file_paths.xml').readAsStringSync();
    expect(paths, contains('<cache-path name="updates" path="updates/" />'));
    final activity = File(
            'android/app/src/main/kotlin/ir/tipstopnetwork/app/MainActivity.kt')
        .readAsStringSync();
    expect(activity, contains('File(cacheDir, "updates")'));
    expect(activity, contains('"updateDir"'));
    final updater = File('lib/core/updater.dart').readAsStringSync();
    expect(updater, contains('updateDirPath'));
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
        'fileName': 'TipsTopNetwork-Android-universal.apk',
      },
      'windows': {
        'fileId': 'setup-id',
        'sha256': 'b' * 64,
        'size': 200,
        'fileName': 'TipsTopNetwork-3.0.20-Setup.exe',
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

  test('windows runner installs Setup, android installs APK', () {
    final win = File('windows/runner/engine_channel_handler.cpp')
        .readAsStringSync();
    expect(win, contains('"installUpdate"'));
    expect(win, contains('"updateDir"'));
    expect(win, contains('ShellExecuteW'));
    final main = File('lib/main.dart').readAsStringSync();
    expect(main, contains("'installUpdate'"));
    expect(main, contains("'installApk'"));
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
