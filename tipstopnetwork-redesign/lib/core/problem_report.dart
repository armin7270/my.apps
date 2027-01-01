/// One-tap "Report a problem" (Armin approved 2027-01-01).
///
/// Fixed text template, last 300 log lines, everything masked
/// before copy/share: passwords, tokens, API keys,
/// Authorization/Bearer, session cookies, subscription links and
/// secret-query URLs, full proxy configs (protocol + display
/// label only), UUIDs, emails, mobile numbers and the user's
/// public IP. No automatic sending anywhere.
library;

import 'log_export.dart';

final _proxyConfig = RegExp(
  r'\b(vless|vmess|trojan|ss|shadowsocks|hysteria2?|tuic|wireguard|socks5?)://([^\s]+)',
  caseSensitive: false,
);
final _secretUrl = RegExp(
  r'https?://[^\s]*(?:[?&](?:token|key|password|passwd|secret|sub|auth|api[_-]?key)=)[^\s]*',
  caseSensitive: false,
);
final _anyUrlQuery = RegExp(r'(https?://[^\s?#]+)\?[^\s]*');
final _credential = RegExp(
  r'\b(password|passwd|pwd|token|secret|api[_-]?key|access[_-]?key|private[_-]?key|auth|session|cookie|set-cookie)\b(\s*[:=]\s*)("[^"]*"|\S+)',
  caseSensitive: false,
);
final _bearer = RegExp(r'\b(Bearer|Basic)\s+\S+', caseSensitive: false);
final _uuid = RegExp(
  r'\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b',
);
final _email = RegExp(r'\b[\w.+-]+@[\w-]+\.[\w.-]+\b');
final _mobile = RegExp(r'(?<!\d)(?:\+98|0098|0)?9\d{9}(?!\d)');
final _ipv4 = RegExp(r'\b(?:\d{1,3}\.){3}\d{1,3}\b');
final _longBlob = RegExp(r'\b[A-Za-z0-9+/=_-]{40,}\b');

bool _isPrivateIp(String ip) {
  final p = ip.split('.').map(int.tryParse).toList();
  if (p.length != 4 || p.any((e) => e == null)) return false;
  final a = p[0]!, b = p[1]!;
  return a == 10 ||
      a == 127 ||
      (a == 172 && b >= 16 && b <= 31) ||
      (a == 192 && b == 168) ||
      (a == 198 && (b == 18 || b == 19)) ||
      a == 0;
}

/// Mask every secret shape in one line. Public IPs become ***;
/// private/loopback/CGNAT-test addresses stay (they identify no
/// one). Proxy configs keep only protocol + display label.
String maskSecrets(String line) {
  var out = line.replaceAllMapped(_proxyConfig, (m) {
    final rest = m.group(2)!;
    final hash = rest.indexOf('#');
    final label =
        hash >= 0 ? Uri.decodeComponent(rest.substring(hash + 1)) : '';
    final cleanLabel = label
        .replaceAll(_uuid, '***')
        .replaceAll(_email, '***')
        .replaceAll(_ipv4, '***');
    return cleanLabel.isEmpty
        ? '${m.group(1)}://***'
        : '${m.group(1)}://*** ($cleanLabel)';
  });
  out = out.replaceAll(_secretUrl, '***');
  out = out.replaceAllMapped(_anyUrlQuery, (m) => '${m.group(1)}?***');
  out = out.replaceAllMapped(
      _credential, (m) => '${m.group(1)}${m.group(2)}***');
  out = out.replaceAllMapped(_bearer, (m) => '${m.group(1)} ***');
  out = out.replaceAll(_uuid, '***');
  out = out.replaceAll(_email, '***');
  out = out.replaceAll(_mobile, '***');
  out = out.replaceAllMapped(
      _ipv4, (m) => _isPrivateIp(m.group(0)!) ? m.group(0)! : '***');
  out = out.replaceAll(_longBlob, '***');
  return out;
}

String _isoWithOffset(DateTime t) {
  final off = t.timeZoneOffset;
  final sign = off.isNegative ? '-' : '+';
  final h = off.inHours.abs().toString().padLeft(2, '0');
  final m = (off.inMinutes.abs() % 60).toString().padLeft(2, '0');
  String two(int v) => v.toString().padLeft(2, '0');
  return '${t.year}-${two(t.month)}-${two(t.day)}T'
      '${two(t.hour)}:${two(t.minute)}:${two(t.second)}$sign$h:$m';
}

/// Fixed-template problem report. [connected] must mean real
/// traffic was proven; otherwise the status never says connected.
String buildProblemReport({
  required DateTime generatedAt,
  required String device,
  required String os,
  required String network,
  required bool connected,
  required bool connecting,
  required List<String> lines,
}) {
  final status = connected
      ? 'متصل'
      : connecting
          ? 'در حال اتصال'
          : 'قطع';
  final recent =
      lines.length > 300 ? lines.sublist(lines.length - 300) : lines;
  final b = StringBuffer()
    ..writeln('TipsTopNetwork — گزارش مشکل')
    ..writeln('اپ: TipFree اندروید')
    ..writeln('نسخه: $appVersion')
    ..writeln('دستگاه: ${maskSecrets(device)} / ${maskSecrets(os)}')
    ..writeln('شبکه: ${maskSecrets(network)}')
    ..writeln('وضعیت: $status')
    ..writeln('زمان: ${_isoWithOffset(generatedAt)}')
    ..writeln('--- لاگ (ماسک‌شده، حداکثر ۳۰۰ خط آخر) ---');
  if (recent.isEmpty) {
    b.writeln('لاگی ثبت نشده');
  } else {
    for (final line in recent) {
      b.writeln(maskSecrets(line));
    }
  }
  b.writeln('--- پایان گزارش ---');
  return b.toString();
}
