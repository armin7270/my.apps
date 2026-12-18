/// In-app update — Google Drive ONLY (Armin's explicit instruction:
/// «آپدیت درون برنامه‌ای رو فقط از طریق گوگل درایو فعال کن»).
/// No GitHub or any fallback source is consulted.
///
/// Flow: fetch tipstopnetwork-version.json from Drive (anyone-with-link,
/// direct-download endpoint) -> compare version code -> download the APK
/// from Drive -> verify exact size + SHA-256 -> hand to the system
/// installer via the native channel. A mismatch deletes the file and
/// reports honestly; nothing is installed unverified.
library;

import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';

const currentVersion = '3.0.17';
const currentVersionCode = 18;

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

class UpdateInfo {
  const UpdateInfo({
    required this.version,
    required this.code,
    required this.apkFileId,
    required this.sha256,
    required this.size,
  });
  final String version;
  final int code;
  final String apkFileId;
  final String sha256;
  final int size;

  bool get isNewer => code > currentVersionCode;

  factory UpdateInfo.fromJson(Map<String, dynamic> j) => UpdateInfo(
        version: j['version']?.toString() ?? '',
        code: (j['code'] as num?)?.toInt() ?? 0,
        apkFileId: j['apkFileId']?.toString() ?? '',
        sha256: (j['sha256']?.toString() ?? '').toLowerCase(),
        size: (j['size'] as num?)?.toInt() ?? 0,
      );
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

/// Download the APK from Drive, verify size + SHA-256, return its path.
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
  final file = File('${dir.path}/TipsTopNetwork-${info.version}.apk');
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
          UpdateErrorKind.http, 'Drive APK HTTP ${res.statusCode}');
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
