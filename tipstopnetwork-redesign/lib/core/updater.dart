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

import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';

const currentVersion = '3.0.9';
const currentVersionCode = 10;

/// Drive file id of tipstopnetwork-version.json (stable across updates:
/// content is replaced in place, the id/link never changes).
const _manifestFileId = '1Qe-lbUQw531CfzkQKGUOfERHfYylW-CJ';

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
    ..connectionTimeout = const Duration(seconds: 20);
  try {
    final req = await client.getUrl(Uri.parse(driveDirectUrl(_manifestFileId)));
    req.headers.set(HttpHeaders.userAgentHeader, 'TipsTopNetwork');
    final res = await req.close().timeout(const Duration(seconds: 30));
    if (res.statusCode != 200) {
      throw HttpException('Drive manifest HTTP ${res.statusCode}');
    }
    final body = await res.transform(utf8.decoder).join();
    return UpdateInfo.fromJson(jsonDecode(body) as Map<String, dynamic>);
  } finally {
    client.close(force: true);
  }
}

/// Download the APK from Drive, verify size + SHA-256, return its path.
Future<String> downloadUpdate(
  UpdateInfo info, {
  void Function(double progress)? onProgress,
}) async {
  if (info.apkFileId.isEmpty || info.sha256.length != 64 || info.size <= 0) {
    throw StateError('update manifest incomplete');
  }
  final dir = Directory('${Directory.systemTemp.path}/updates');
  await dir.create(recursive: true);
  final file = File('${dir.path}/TipsTopNetwork-${info.version}.apk');
  final client = HttpClient()
    ..connectionTimeout = const Duration(seconds: 20);
  try {
    final req = await client.getUrl(Uri.parse(driveDirectUrl(info.apkFileId)));
    req.headers.set(HttpHeaders.userAgentHeader, 'TipsTopNetwork');
    final res = await req.close().timeout(const Duration(seconds: 60));
    if (res.statusCode != 200) {
      throw HttpException('Drive APK HTTP ${res.statusCode}');
    }
    final sink = file.openWrite();
    var received = 0;
    await for (final chunk in res) {
      sink.add(chunk);
      received += chunk.length;
      if (info.size > 0) onProgress?.call(received / info.size);
    }
    await sink.close();
  } finally {
    client.close(force: true);
  }
  final actualSize = await file.length();
  if (actualSize != info.size) {
    await file.delete();
    throw StateError('size mismatch: $actualSize != ${info.size}');
  }
  final digest = await sha256.bind(file.openRead()).first;
  if (digest.toString() != info.sha256) {
    await file.delete();
    throw StateError('SHA-256 mismatch');
  }
  return file.path;
}
