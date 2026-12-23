/// One-tap diagnostic report for Ana (Armin, 2026-12-21).
///
/// Pure builder: every value comes from real app/native state or a
/// live self-test probe. Secrets never enter the report — settings
/// are named flags/counts only, configs are counted by protocol, and
/// every free-text line passes through [sanitizeLogLine].
library;

import 'log_export.dart';

/// Count saved Xray configs by protocol without exposing any part
/// of a config or subscription URL.
Map<String, int> configProtocolCounts(String raw) {
  final counts = <String, int>{};
  for (final line in raw.split(RegExp(r'[\r\n]+'))) {
    final s = line.trim().toLowerCase();
    if (s.isEmpty) continue;
    final protocol = s.startsWith('vless://')
        ? 'vless'
        : s.startsWith('vmess://')
            ? 'vmess'
            : s.startsWith('trojan://')
                ? 'trojan'
                : (s.startsWith('ss://') || s.startsWith('shadowsocks://'))
                    ? 'shadowsocks'
                    : (s.startsWith('https://') || s.startsWith('http://'))
                        ? 'subscription'
                        : 'other';
    counts[protocol] = (counts[protocol] ?? 0) + 1;
  }
  return counts;
}

String diagnosticFileName(DateTime t) =>
    'tipfree-diagnostic-${appVersion.split('+').first}-'
    '${t.year}${t.month.toString().padLeft(2, '0')}'
    '${t.day.toString().padLeft(2, '0')}-'
    '${t.hour.toString().padLeft(2, '0')}'
    '${t.minute.toString().padLeft(2, '0')}'
    '${t.second.toString().padLeft(2, '0')}.txt';

String _v(Object? value) {
  if (value == null) return 'unknown';
  final s = value.toString().trim();
  return s.isEmpty ? 'unknown' : sanitizeLogLine(s);
}

bool _isProblem(String line) {
  final s = line.toLowerCase();
  // Benign by design, proven on device 2026-12-23 (3.0.36, PoW won
  // Auto US and connected): Psiphon briefly re-establishes its tunnel
  // when TUN changes the active network and emits LocalProxyError
  // notices while doing so (the original app does the same); the
  // post-TUN proof retries across it and succeeds. Eligibility skips
  // in Auto (cannot deliver / no exit / no profile) are normal race
  // outcomes, not errors. Neither may pose as stuck-point/last-error.
  if (s.contains('core notice: localproxyerror')) return false;
  // Cancellation is a normal race/user outcome, however it is
  // worded. The 3.0.38 report's last-error was a cancelled Tor
  // beside a healthy connected PoW.
  if (s.contains('cancelled') || s.contains('canceled')) return false;
  // Normal Auto eligibility outcomes (device 2026-12-23: Geph
  // no-US rejection posed as last-error beside a healthy PoW).
  if (s.contains('has no exit in') ||
      s.contains('geph-no-exit') ||
      s.contains('cannot deliver') ||
      s.contains('no xray profile') ||
      s.contains('skipped — cancelled') ||
      s.contains('rejected before start')) {
    return false;
  }
  return s.contains('rejected') ||
      s.contains('failed') ||
      s.contains('error') ||
      s.contains('exception') ||
      s.contains('no answer') ||
      s.contains('not ready') ||
      s.contains('timeout') ||
      s.contains('timed out');
}

/// Full diagnostic text. [native] is the Android diagnosticInfo map
/// (device/OS/network/native libraries/core classes), [settings] and
/// [selfTest] are already secret-free name/value facts, and [lines]
/// are the timestamped real activity log.
String buildDiagnosticReport({
  required DateTime generatedAt,
  required String platform,
  required String selectedEngine,
  required String? lastAttemptEngine,
  required String? lock,
  required String status,
  required bool connected,
  required bool busy,
  required String? connectedEngine,
  required String? exitIp,
  required String? exitCountry,
  required int? pingMs,
  required Map<String, Object?> native,
  required Map<String, Object?> settings,
  required Map<String, Object?> selfTest,
  required Map<String, int> configCounts,
  required List<String> lines,
}) {
  final recent = lines.length > 40 ? lines.sublist(lines.length - 40) : lines;
  // Stale last-error (device 2026-12-23 BG report): a Tor reset
  // from an earlier JP attempt posed as last-error beside a
  // healthy connected BG tunnel. While connected, only
  // problems after the latest successful connect count.
  var problemLines = lines;
  if (connected) {
    final idx = lines.lastIndexWhere(
        (l) => l.contains('connected engine=') || l.contains('· connected · done'));
    if (idx >= 0) problemLines = lines.sublist(idx + 1);
  }
  final problems = problemLines.where(_isProblem).toList();
  final lastProblem = problems.isEmpty ? null : problems.last;
  final stuckPoint = busy
      ? (recent.isEmpty ? 'connecting (no step logged yet)' : recent.last)
      : connected
          ? 'none (connected)'
          : (lastProblem ?? 'none recorded');
  final totalConfigs =
      configCounts.values.fold<int>(0, (sum, n) => sum + n);
  final b = StringBuffer()
    ..writeln('TipFree diagnostic report for Ana')
    ..writeln('generated: ${logTimestamp(generatedAt)}')
    ..writeln('timezone-offset-minutes: ${generatedAt.timeZoneOffset.inMinutes}')
    ..writeln()
    ..writeln('[app and cores]')
    ..writeln('app-version: $appVersion')
    ..writeln('platform: $platform')
    ..writeln('package: ${_v(native['package'])}')
    ..writeln('native-version: ${_v(native['versionName'])}'
        '+${_v(native['versionCode'])}')
    ..writeln('engines: Auto, Xray, TIP PoW, TIP Direct, '
        'Tor+WebTunnel, Geph, Clean IP, GameDNS')
    ..writeln('native-libraries: ${_v(native['nativeLibraries'])}')
    ..writeln('core-classes: ${_v(native['coreClasses'])}')
    ..writeln()
    ..writeln('[device and OS]')
    ..writeln('manufacturer: ${_v(native['manufacturer'])}')
    ..writeln('brand: ${_v(native['brand'])}')
    ..writeln('model: ${_v(native['model'])}')
    ..writeln('device: ${_v(native['device'])}')
    ..writeln('android: ${_v(native['androidRelease'])} '
        '(sdk ${_v(native['sdkInt'])})')
    ..writeln('abi: ${_v(native['abi'])}')
    ..writeln()
    ..writeln('[current state]')
    ..writeln('status: ${_v(status)}')
    ..writeln('connected: $connected')
    ..writeln('busy-connecting: $busy')
    ..writeln('selected-engine: $selectedEngine')
    ..writeln('last-attempt-engine: ${lastAttemptEngine ?? 'none'}')
    ..writeln('connected-engine: ${connectedEngine ?? 'none'}')
    ..writeln('country-lock: ${lock ?? 'none'}')
    ..writeln('stuck-point: ${_v(stuckPoint)}')
    ..writeln()
    ..writeln('[last error]')
    ..writeln(lastProblem == null
        ? 'none recorded'
        : sanitizeLogLine(lastProblem))
    ..writeln()
    ..writeln('[network]')
    ..writeln('operator: ${_v(native['operator'])}')
    ..writeln('sim-operator: ${_v(native['simOperator'])}')
    ..writeln('network-type: ${_v(native['networkType'])}')
    ..writeln('network-validated: ${_v(native['networkValidated'])}')
    ..writeln('vpn-transport-active: ${_v(native['vpnTransportActive'])}')
    ..writeln('exit-ip: ${exitIp ?? _v(selfTest['probeIp'])}')
    ..writeln('exit-country: ${exitCountry ?? _v(selfTest['probeCountry'])}')
    ..writeln('ping-ms: ${pingMs ?? _v(selfTest['httpsMs'])}')
    ..writeln()
    ..writeln('[settings - secrets redacted]');
  if (settings.isEmpty) {
    b.writeln('unknown');
  } else {
    for (final e in settings.entries) {
      b.writeln('${e.key}: ${_v(e.value)}');
    }
  }
  b
    ..writeln()
    ..writeln('[self-test - live probe]')
    ..writeln('scope: ${_v(selfTest['scope'])}')
    ..writeln('dns-ok: ${_v(selfTest['dnsOk'])}')
    ..writeln('dns-ms: ${_v(selfTest['dnsMs'])}')
    ..writeln('trace-ok: ${_v(selfTest['traceOk'])}')
    ..writeln('trace-ms: ${_v(selfTest['traceMs'])}')
    ..writeln('probe-ip: ${_v(selfTest['probeIp'])}')
    ..writeln('probe-country: ${_v(selfTest['probeCountry'])}')
    ..writeln('https-ok: ${_v(selfTest['httpsOk'])}')
    ..writeln('https-ms: ${_v(selfTest['httpsMs'])}')
    ..writeln('verdict: ${_v(selfTest['verdict'])}')
    ..writeln('error: ${selfTest['error'] ?? 'none'}')
    ..writeln()
    ..writeln('[configs - counts only, no secrets]')
    ..writeln('total: $totalConfigs');
  if (configCounts.isEmpty) {
    b.writeln('none saved');
  } else {
    final keys = configCounts.keys.toList()..sort();
    for (final k in keys) {
      b.writeln('$k: ${configCounts[k]}');
    }
  }
  b
    ..writeln()
    ..writeln('[recent actions - exact times]');
  if (recent.isEmpty) {
    b.writeln('(no actions recorded yet)');
  } else {
    for (final line in recent) {
      b.writeln(sanitizeLogLine(line));
    }
  }
  b
    ..writeln()
    ..writeln('[full activity log - exact times]');
  if (lines.isEmpty) {
    b.writeln('(no connection steps yet)');
  } else {
    for (final line in lines) {
      b.writeln(sanitizeLogLine(line));
    }
  }
  return b.toString();
}
