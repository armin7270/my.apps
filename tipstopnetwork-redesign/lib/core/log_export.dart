/// Log export for the Activity tab: copy / save / share.
///
/// The exported text contains only real connection steps, errors and
/// rejection reasons. Anything that looks like a credential is redacted
/// before the text ever leaves the app: tokens, passwords, secrets,
/// authorization values, URL query strings and long opaque blobs.
library;

import 'engine_contract.dart';
import 'updater.dart';

/// Real installed version — single source in updater.dart, so the
/// log header can never go stale again.
const appVersion = '$currentVersion+$currentVersionCode';

final _credentialPattern = RegExp(
  r'(token|password|passwd|pwd|secret|authorization|api[_-]?key|access[_-]?key|private[_-]?key)\s*[:=]\s*\S+',
  caseSensitive: false,
);
final _urlQueryPattern = RegExp(r'(https?://[^\s?#]+)\?[^\s]*');
final _bearerPattern = RegExp(r'Bearer\s+\S+', caseSensitive: false);
final _longBlobPattern = RegExp(r'\b[A-Za-z0-9+/=_-]{40,}\b');

/// Redact anything credential-shaped from one log line.
String sanitizeLogLine(String line) {
  var out = line.replaceAllMapped(
      _credentialPattern, (m) => '${m.group(1)}=[redacted]');
  out = out.replaceAll(_bearerPattern, 'Bearer [redacted]');
  out = out.replaceAllMapped(_urlQueryPattern, (m) => '${m.group(1)}?[redacted]');
  out = out.replaceAll(_longBlobPattern, '[redacted]');
  return out;
}

String _two(int v) => v.toString().padLeft(2, '0');

String logTimestamp(DateTime t) =>
    '${t.year}-${_two(t.month)}-${_two(t.day)} '
    '${_two(t.hour)}:${_two(t.minute)}:${_two(t.second)}';

/// File name carrying date/time and version, e.g.
/// tipstopnetwork-log-3.0.0-20261216-203045.txt
String logFileName(DateTime t) =>
    'tipstopnetwork-log-${appVersion.split('+').first}-'
    '${t.year}${_two(t.month)}${_two(t.day)}-'
    '${_two(t.hour)}${_two(t.minute)}${_two(t.second)}.txt';

/// One real connection step as a log line (engine, phase, state,
/// detail/rejection reason, measured ping).
String stepLogLine(ConnectionStep s, DateTime at) {
  final ping = s.pingMs == null ? '' : ' ping=${s.pingMs}ms';
  final detail = s.detail.isEmpty ? '' : ' — ${s.detail}';
  return sanitizeLogLine(
      '[${logTimestamp(at)}] ${s.engine} · ${s.phase.name} · '
      '${s.state.name}$ping$detail');
}

/// Full exportable log text with header (time + version).
String buildLogText({
  required List<String> lines,
  required DateTime generatedAt,
  required String platform,
  required String engine,
  required String? lock,
  required String status,
}) {
  final b = StringBuffer()
    ..writeln('TipsTopNetwork log')
    ..writeln('version: $appVersion')
    ..writeln('generated: ${logTimestamp(generatedAt)}')
    ..writeln('platform: $platform')
    ..writeln('engine: $engine')
    ..writeln('country-lock: ${lock ?? 'none'}')
    ..writeln('status: ${sanitizeLogLine(status)}')
    ..writeln('---');
  if (lines.isEmpty) {
    b.writeln('(no connection steps yet)');
  } else {
    for (final line in lines) {
      b.writeln(sanitizeLogLine(line));
    }
  }
  return b.toString();
}
