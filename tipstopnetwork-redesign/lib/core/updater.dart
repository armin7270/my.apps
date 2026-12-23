/// In-app update — Google Drive ONLY (Armin's explicit instruction:
/// «آپدیت درون برنامه‌ای رو فقط از طریق گوگل درایو فعال کن»).
/// No GitHub or any fallback source is consulted.
///
/// Flow: fetch tipstopnetwork-version.json from Drive (anyone-with-link,
/// direct-download endpoint) -> compare version code. On Android the
/// official Drive download then opens in the browser: TipFree holds no
/// REQUEST_INSTALL_PACKAGES permission and never installs packages itself
/// (Play Protect treats self-installing sideloaded apps as dropper-like).
/// Windows keeps its verified download + Setup launch.
library;

import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';

// MUST match pubspec.yaml version (contract-tested): the log header
// and update check read these constants, and 3.0.22 shipped with the
// stale 3.0.21+22 pair, making device logs ambiguous.
const currentVersion = '3.0.43';
// Unified install code: every APK variant (universal/arm64/armeabi)
// carries this exact versionCode. Split-per-ABI builds used to add
// +1000/+2000, so the Drive universal (24) was a DOWNGRADE over an
// installed arm64 build (2023) and Android refused the install
// (2026-12-20 device). 2025 > every previously shipped code.
const currentVersionCode = 2044;

/// Windows keeps its own code line (3.2.4 = 29); comparing a Windows
/// manifest code against the Android install code would hide every
/// Windows update after the Android code jumped to 2025.
const currentWindowsVersionCode = 29;

/// Drive file id of tipstopnetwork-version.json (stable across updates:
/// content is replaced in place, the id/link never changes).
const _manifestFileId = '1Qe-lbUQw531CfzkQKGUOfERHfYylW-CJ';

/// Visible phase of an in-app update download (Armin, 3.0.10:
/// «پیغام آپدیت اومد اما شروع به دانلود نکرد و پر شدن آپدیت هم نبود» —
/// the download was invisible on home, so every phase must be shown
/// on the home banner and in Settings, never only in one place).
enum UpdatePhase { downloading, verifying }

/// Why an update failed, in terms the UI can explain honestly in
/// Persian instead of a silent «ناموفق بود؛ جزئیات در لاگ».
enum UpdateErrorKind {
  stalled,
  network,
  http,
  sizeMismatch,
  shaMismatch,
  manifestIncomplete,
  unknown,
}

class UpdateException implements Exception {
  const UpdateException(this.kind, this.detail);
  final UpdateErrorKind kind;
  final String detail;
  @override
  String toString() => 'UpdateException($kind): $detail';
}

/// Clear, honest user-facing reason for an update failure.
String describeUpdateError(Object error, {required bool fa}) {
  final kind = error is UpdateException
      ? error.kind
      : error is TimeoutException
          ? UpdateErrorKind.stalled
          : error is SocketException || error is HandshakeException
              ? UpdateErrorKind.network
              : error is HttpException
                  ? UpdateErrorKind.http
                  : UpdateErrorKind.unknown;
  if (fa) {
    return switch (kind) {
      UpdateErrorKind.stalled =>
        'دانلود آپدیت متوقف شد؛ داده‌ای از گوگل درایو نرسید. اینترنت را بررسی کن و دوباره تلاش کن',
      UpdateErrorKind.network =>
        'اتصال هنگام دانلود آپدیت قطع شد؛ اینترنت را بررسی کن و دوباره تلاش کن',
      UpdateErrorKind.http =>
        'گوگل درایو فایل آپدیت را نداد؛ کمی بعد دوباره تلاش کن',
      UpdateErrorKind.sizeMismatch =>
        'فایل دانلودشده کامل نیست (حجمش با نسخه اصلی یکی نیست) و پاک شد؛ دوباره تلاش کن',
      UpdateErrorKind.shaMismatch =>
        'فایل دانلودشده سالم نیست (راستی‌آزمایی فایل رد شد) و پاک شد؛ دوباره تلاش کن',
      UpdateErrorKind.manifestIncomplete =>
        'اطلاعات نسخه تازه در گوگل درایو کامل نیست؛ کمی بعد دوباره تلاش کن',
      UpdateErrorKind.unknown =>
        'آپدیت ناموفق بود؛ دوباره تلاش کن و اگر تکرار شد لاگ تب فعالیت را بفرست',
    };
  }
  return switch (kind) {
    UpdateErrorKind.stalled =>
      'Update download stalled; no data arrived from Google Drive. Check your connection and retry',
    UpdateErrorKind.network =>
      'Connection dropped during the update download; check your connection and retry',
    UpdateErrorKind.http =>
      'Google Drive did not serve the update file; try again shortly',
    UpdateErrorKind.sizeMismatch =>
      'Downloaded file is incomplete (size mismatch) and was deleted; please retry',
    UpdateErrorKind.shaMismatch =>
      'Downloaded file failed verification (SHA-256) and was deleted; please retry',
    UpdateErrorKind.manifestIncomplete =>
      'Update info on Google Drive is incomplete; try again shortly',
    UpdateErrorKind.unknown =>
      'Update failed; please retry, and send the Activity log if it repeats',
  };
}

/// No bytes for this long = stalled download: abort, delete the
/// partial file and say so, instead of hanging forever invisibly.
const updateStallTimeout = Duration(seconds: 60);

/// Automatic update checks run on every app open. There is deliberately
/// no time throttle: a 6-hour throttle hid a fresh build from the user
/// (3.0.6 checked at 17:27, 3.0.7 shipped minutes later and was never
/// offered). Only a duplicate check inside the same app session is
/// suppressed, via [UpdateCheckGate].
const autoCheckThrottle = Duration.zero;

bool shouldAutoCheck(DateTime? lastCheck, DateTime now) =>
    lastCheck == null || now.difference(lastCheck) >= autoCheckThrottle;

/// One automatic check per app session; manual checks always run.
class UpdateCheckGate {
  bool _autoCheckedThisSession = false;

  bool claimAutoCheck() {
    if (_autoCheckedThisSession) return false;
    _autoCheckedThisSession = true;
    return true;
  }

  bool claimManualCheck() => true;
}

String driveDirectUrl(String fileId) =>
    'https://drive.usercontent.google.com/download'
    '?id=$fileId&export=download&confirm=t';

enum UpdatePlatform { android, windows }

/// The platform whose file this build must download. Root cause of
/// the Windows 3.0.18 failure: the manifest carried ONLY the Android
/// APK, Windows downloaded that APK, then `installApk` did not exist
/// on the Windows channel and the UI said «آپدیت ناموفق بود».
UpdatePlatform get currentUpdatePlatform =>
    Platform.isWindows ? UpdatePlatform.windows : UpdatePlatform.android;

class UpdateInfo {
  const UpdateInfo({
    required this.version,
    required this.code,
    required this.apkFileId,
    required this.sha256,
    required this.size,
    this.platform = UpdatePlatform.android,
    this.fileName = '',
  });
  final String version;
  final int code;

  /// Drive file id of THIS platform's file (APK on Android, Setup.exe
  /// on Windows). Name kept for the legacy manifest fields.
  final String apkFileId;
  final String sha256;
  final int size;
  final UpdatePlatform platform;
  final String fileName;

  String get fileId => apkFileId;
  String get downloadFileName => fileName.isNotEmpty
      ? fileName
      : platform == UpdatePlatform.windows
          ? 'TipFree-$version-Setup.exe'
          : 'TipFree-$version.apk';

  bool get isNewer =>
      code >
      (platform == UpdatePlatform.windows
          ? currentWindowsVersionCode
          : currentVersionCode);

  /// Manifest v2 (backward compatible): top-level apkFileId/sha256/size
  /// stay the Android universal APK so old Android clients keep
  /// working; `android`/`windows` objects carry each platform's own
  /// {version, code, fileId, sha256, size, fileName}. Version/code
  /// MUST come from the platform's own section: the top level tracks
  /// Android, so reading it on Windows made a 3.0.20 install see the
  /// Android-only 3.0.21, reinstall its own 3.0.20 Setup, and loop
  /// forever (2026-12-18). Sections without version/code (old
  /// manifests) fall back to the top level. A platform with no entry
  /// gets an empty fileId -> manifestIncomplete, never the other
  /// platform's file.
  factory UpdateInfo.fromJson(Map<String, dynamic> j,
      {UpdatePlatform? platform}) {
    final p = platform ?? currentUpdatePlatform;
    final section = j[p.name];
    if (section is Map) {
      final m = section.map((k, v) => MapEntry(k.toString(), v));
      return UpdateInfo(
        version: m['version']?.toString() ?? j['version']?.toString() ?? '',
        code: (m['code'] as num?)?.toInt() ??
            (j['code'] as num?)?.toInt() ??
            0,
        apkFileId: (m['fileId'] ?? m['apkFileId'])?.toString() ?? '',
        sha256: (m['sha256']?.toString() ?? '').toLowerCase(),
        size: (m['size'] as num?)?.toInt() ?? 0,
        platform: p,
        fileName: m['fileName']?.toString() ?? '',
      );
    }
    if (p == UpdatePlatform.windows) {
      // Legacy manifest has no Windows file: refuse honestly instead
      // of downloading the Android APK on Windows (3.0.18 bug).
      return UpdateInfo(
        version: j['version']?.toString() ?? '',
        code: (j['code'] as num?)?.toInt() ?? 0,
        apkFileId: '',
        sha256: '',
        size: 0,
        platform: p,
      );
    }
    return UpdateInfo(
      version: j['version']?.toString() ?? '',
      code: (j['code'] as num?)?.toInt() ?? 0,
      apkFileId: j['apkFileId']?.toString() ?? '',
      sha256: (j['sha256']?.toString() ?? '').toLowerCase(),
      size: (j['size'] as num?)?.toInt() ?? 0,
      platform: p,
    );
  }
}

Future<UpdateInfo> checkForUpdate() async {
  final client = HttpClient()
    ..connectionTimeout = const Duration(seconds: 45);
  try {
    final req = await client.getUrl(Uri.parse(driveDirectUrl(_manifestFileId)));
    req.headers.set(HttpHeaders.userAgentHeader, 'TipsTopNetwork');
    final res = await req.close().timeout(const Duration(seconds: 30));
    if (res.statusCode != 200) {
      throw HttpException('Drive manifest HTTP ${res.statusCode}');
    }
    final body = await res
        .transform(utf8.decoder)
        .join()
        .timeout(const Duration(seconds: 30));
    return UpdateInfo.fromJson(jsonDecode(body) as Map<String, dynamic>);
  } finally {
    client.close(force: true);
  }
}

/// Stream [source] into [file], reporting clamped 0..1 progress.
/// Aborts with [UpdateErrorKind.stalled] when no chunk arrives for
/// [stallTimeout]; on ANY error the partial file is deleted so a
/// broken APK can never be installed or mistaken for a finished one.
Future<int> downloadStreamToFile(
  Stream<List<int>> source,
  File file, {
  required int expectedSize,
  void Function(double progress)? onProgress,
  Duration stallTimeout = updateStallTimeout,
  String? updateDirPath,
}) async {
  final sink = file.openWrite();
  var received = 0;
  try {
    await for (final chunk in source.timeout(
      stallTimeout,
      onTimeout: (eventSink) => eventSink.addError(UpdateException(
          UpdateErrorKind.stalled,
          'no data for ${stallTimeout.inSeconds}s at $received/$expectedSize bytes')),
    )) {
      sink.add(chunk);
      received += chunk.length;
      if (expectedSize > 0) {
        onProgress?.call((received / expectedSize).clamp(0.0, 1.0));
      }
    }
    await sink.flush();
    await sink.close();
  } catch (e) {
    try {
      await sink.close();
    } catch (_) {}
    if (await file.exists()) await file.delete();
    if (e is UpdateException) rethrow;
    if (e is SocketException || e is HandshakeException) {
      throw UpdateException(UpdateErrorKind.network, '$e');
    }
    rethrow;
  }
  return received;
}

/// Download this platform's file (APK/Setup) from Drive, verify size + SHA-256, return its path.
/// [onProgress] fires from the first byte, [onPhase] marks the
/// verifying step, and [onLog] records start/progress milestones/
/// finish/failure with the reason for the Activity log.
Future<String> downloadUpdate(
  UpdateInfo info, {
  void Function(double progress)? onProgress,
  void Function(UpdatePhase phase)? onPhase,
  void Function(String line)? onLog,
  Duration stallTimeout = updateStallTimeout,
  String? updateDirPath,
  int attempt = 0,
}) async {
  if (info.apkFileId.isEmpty || info.sha256.length != 64 || info.size <= 0) {
    throw const UpdateException(
        UpdateErrorKind.manifestIncomplete, 'update manifest incomplete');
  }
  // Android: Directory.systemTemp is code_cache, which FileProvider
  // cannot serve (no configured root) — the caller passes the native
  // cacheDir/updates path (the file_paths.xml cache-path root) instead.
  final dir = Directory(updateDirPath ?? '${Directory.systemTemp.path}/updates');
  await dir.create(recursive: true);
  final file = File('${dir.path}/${info.downloadFileName}');
  onLog?.call('update download started: version=${info.version} '
      'code=${info.code} size=${info.size} source=GoogleDrive');
  onPhase?.call(UpdatePhase.downloading);
  onProgress?.call(0);
  var lastLoggedPercent = 0;
  final client = HttpClient()
    ..connectionTimeout = const Duration(seconds: 45);
  try {
    final req = await client.getUrl(Uri.parse(driveDirectUrl(info.apkFileId)));
    req.headers.set(HttpHeaders.userAgentHeader, 'TipsTopNetwork');
    final res = await req.close().timeout(const Duration(seconds: 60));
    if (res.statusCode != 200) {
      throw UpdateException(
          UpdateErrorKind.http, 'Drive update HTTP ${res.statusCode}');
    }
    final received = await downloadStreamToFile(
      res,
      file,
      expectedSize: info.size,
      stallTimeout: stallTimeout,
      onProgress: (v) {
        onProgress?.call(v);
        final percent = (v * 100).floor();
        if (percent >= lastLoggedPercent + 25 && percent < 100) {
          lastLoggedPercent = percent;
          onLog?.call('update download progress: $percent%');
        }
      },
    );
    onLog?.call('update download finished: $received/${info.size} bytes');
  } catch (e) {
    onLog?.call('update download failed (attempt ${attempt + 1}): $e');
    if (await file.exists()) await file.delete();
    final retryable = e is TimeoutException ||
        e is SocketException ||
        e is HandshakeException ||
        (e is UpdateException &&
            (e.kind == UpdateErrorKind.network ||
                e.kind == UpdateErrorKind.stalled));
    if (retryable && attempt == 0) {
      onLog?.call('update download retrying once from Google Drive');
      client.close(force: true);
      return downloadUpdate(info,
          onProgress: onProgress,
          onPhase: onPhase,
          onLog: onLog,
          stallTimeout: stallTimeout,
          updateDirPath: updateDirPath,
          attempt: 1);
    }
    if (e is UpdateException) rethrow;
    if (e is TimeoutException) {
      throw UpdateException(UpdateErrorKind.stalled, '$e');
    }
    if (e is SocketException || e is HandshakeException) {
      throw UpdateException(UpdateErrorKind.network, '$e');
    }
    rethrow;
  } finally {
    client.close(force: true);
  }
  onPhase?.call(UpdatePhase.verifying);
  onProgress?.call(1);
  onLog?.call('update verifying size+sha256…');
  final actualSize = await file.length();
  if (actualSize != info.size) {
    await file.delete();
    onLog?.call(
        'update verify failed: size mismatch $actualSize != ${info.size}');
    throw UpdateException(UpdateErrorKind.sizeMismatch,
        'size mismatch: $actualSize != ${info.size}');
  }
  final digest = await sha256.bind(file.openRead()).first;
  if (digest.toString() != info.sha256) {
    await file.delete();
    onLog?.call('update verify failed: SHA-256 mismatch');
    throw const UpdateException(
        UpdateErrorKind.shaMismatch, 'SHA-256 mismatch');
  }
  onLog?.call('update verified ok: sha256=${info.sha256}');
  return file.path;
}
