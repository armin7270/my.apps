// Pure logic for the 3.0.25 extras (Armin, 2026-12-20: every
// remaining feature of the original app, real not decorative):
// Xray profile import/build/auto-fetch, ECH resolution parsing,
// route speed-test math, live traffic graph series, monthly
// traffic ledger deltas, GPS-spoof presets/validation and pause
// options. No Flutter imports: unit-tested in test/extras_test.dart
// and mirrored by the native side where Android APIs are needed.
import 'dart:convert';

// ---------------------------------------------------------------------
// Xray profiles: parse / extract / merge / build
// ---------------------------------------------------------------------

const xraySchemes = ['vless://', 'vmess://', 'trojan://', 'ss://'];

bool isXrayLink(String line) {
  final s = line.trim().toLowerCase();
  return xraySchemes.any(s.startsWith);
}

/// One parsed profile link (enough for UI labels + validation; the
/// native engine re-parses authoritatively before connecting).
class XrayLink {
  const XrayLink({
    required this.raw,
    required this.protocol,
    required this.host,
    required this.port,
    required this.label,
    this.security = '',
    this.network = 'tcp',
    this.sni = '',
    this.ech = '',
  });
  final String raw;
  final String protocol;
  final String host;
  final int port;
  final String label;
  final String security;
  final String network;
  final String sni;

  /// ECH config list carried by the link itself (`ech=` param), if any.
  final String ech;
}

XrayLink? parseXrayLink(String rawInput) {
  final raw = rawInput.trim();
  if (!isXrayLink(raw)) return null;
  try {
    if (raw.toLowerCase().startsWith('vmess://')) {
      var body = raw.substring('vmess://'.length).trim();
      body = body.padRight((body.length + 3) ~/ 4 * 4, '=');
      final json = jsonDecode(utf8.decode(base64.decode(body)));
      if (json is! Map) return null;
      final host = (json['add'] ?? '').toString();
      if (host.isEmpty) return null;
      final port = int.tryParse('${json['port']}') ?? 443;
      final label = (json['ps'] ?? '').toString();
      return XrayLink(
        raw: raw,
        protocol: 'vmess',
        host: host,
        port: port,
        label: label.isEmpty ? '$host:$port' : label,
        security: (json['tls'] ?? '').toString() == 'tls' ? 'tls' : 'none',
        network: (json['net'] ?? 'tcp').toString(),
        sni: (json['sni'] ?? json['host'] ?? '').toString(),
      );
    }
    final uri = Uri.parse(raw);
    final host = uri.host;
    if (host.isEmpty) return null;
    final protocol = uri.scheme.toLowerCase();
    final port = uri.hasPort ? uri.port : (protocol == 'ss' ? 8388 : 443);
    final q = uri.queryParameters;
    final label = uri.fragment.isNotEmpty
        ? Uri.decodeComponent(uri.fragment)
        : '$host:$port';
    return XrayLink(
      raw: raw,
      protocol: protocol == 'ss' ? 'shadowsocks' : protocol,
      host: host,
      port: port,
      label: label,
      security: q['security'] ?? (protocol == 'trojan' ? 'tls' : 'none'),
      network: q['type'] ?? 'tcp',
      sni: q['sni'] ?? q['host'] ?? '',
      ech: (q['ech'] ?? '').trim(),
    );
  } catch (_) {
    return null;
  }
}

/// Extract every valid config link from arbitrary imported text:
/// plain lines, a whole base64 subscription body, or text with
/// links embedded in prose (QR/file/clipboard all funnel here).
/// Order preserved, duplicates dropped, capped so a hostile file
/// cannot flood storage.
List<String> extractXrayConfigs(String text, {int cap = 500}) {
  final out = <String>[];
  final seen = <String>{};
  void add(String candidate) {
    final link = candidate.trim();
    if (link.isEmpty || out.length >= cap) return;
    if (parseXrayLink(link) == null) return;
    if (seen.add(link)) out.add(link);
  }

  void scan(String body) {
    for (final token in body.split(RegExp(r'\s+'))) {
      if (isXrayLink(token)) add(token);
    }
  }

  scan(text);
  if (out.isEmpty) {
    // Whole-body base64 subscription.
    final compact = text.replaceAll(RegExp(r'\s+'), '');
    if (compact.length >= 16) {
      try {
        final padded = compact.padRight((compact.length + 3) ~/ 4 * 4, '=');
        scan(utf8.decode(base64.decode(padded), allowMalformed: true));
      } catch (_) {
        // Not base64: honestly zero configs.
      }
    }
  }
  return out;
}

/// Merge imported configs into the saved profile text. Existing
/// lines (including subscription URLs) stay first and untouched;
/// only genuinely new links are appended.
({String text, int added}) mergeXrayProfiles(
    String existing, List<String> incoming) {
  final lines = existing
      .split('\n')
      .map((l) => l.trim())
      .where((l) => l.isNotEmpty)
      .toList();
  final seen = lines.toSet();
  var added = 0;
  for (final link in incoming) {
    if (seen.add(link.trim())) {
      lines.add(link.trim());
      added++;
    }
  }
  return (text: lines.join('\n'), added: added);
}

// ---------------------------------------------------------------------
// Config builder (سازنده کانفیگ)
// ---------------------------------------------------------------------

/// Build a share link from form fields. Returns null on invalid
/// input (empty host/credential, bad port) — never a broken link.
String? buildXrayLink({
  required String protocol,
  required String host,
  required int port,
  required String credential,
  String label = '',
  String network = 'tcp',
  String security = 'tls',
  String sni = '',
  String path = '',
  String hostHeader = '',
  String flow = '',
  String method = 'aes-256-gcm',
}) {
  final h = host.trim();
  final cred = credential.trim();
  if (h.isEmpty || cred.isEmpty || port < 1 || port > 65535) return null;
  if (h.contains(' ') || h.contains('/')) return null;
  final name = label.trim().isEmpty ? 'TipFree' : label.trim();
  final frag = Uri.encodeComponent(name);
  String query(Map<String, String> params) {
    final kept = params.entries.where((e) => e.value.trim().isNotEmpty);
    if (kept.isEmpty) return '';
    return '?${kept.map((e) => '${e.key}=${Uri.encodeQueryComponent(e.value.trim())}').join('&')}';
  }

  switch (protocol) {
    case 'vless':
      return 'vless://$cred@$h:$port${query({
            'encryption': 'none',
            'type': network,
            'security': security,
            'sni': sni,
            'host': hostHeader,
            'path': path,
            'flow': flow,
          })}#$frag';
    case 'trojan':
      return 'trojan://${Uri.encodeComponent(cred)}@$h:$port${query({
            'type': network,
            'security': security.isEmpty ? 'tls' : security,
            'sni': sni,
            'host': hostHeader,
            'path': path,
          })}#$frag';
    case 'vmess':
      final json = {
        'v': '2',
        'ps': name,
        'add': h,
        'port': '$port',
        'id': cred,
        'aid': '0',
        'scy': 'auto',
        'net': network,
        'type': 'none',
        'host': hostHeader,
        'path': path,
        'tls': security == 'tls' ? 'tls' : '',
        'sni': sni,
      };
      return 'vmess://${base64.encode(utf8.encode(jsonEncode(json)))}';
    case 'ss':
      final userInfo =
          base64.encode(utf8.encode('$method:$cred')).replaceAll('=', '');
      return 'ss://$userInfo@$h:$port#$frag';
    default:
      return null;
  }
}

// ---------------------------------------------------------------------
// Automatic config fetch (Patterniha list + jsDelivr mirror) and ECH
// ---------------------------------------------------------------------

/// Public free-config list the original app fetches. The jsDelivr
/// mirror goes first: on Armin's Irancell network raw GitHub is the
/// leg that stalls, so the reachable mirror must not wait behind it.
/// Raw GitHub stays as the fallback.
const autoConfigSources = [
  'https://cdn.jsdelivr.net/gh/patterniha/Free-Configs@main/configs.txt',
  'https://raw.githubusercontent.com/patterniha/Free-Configs/main/configs.txt',
];

/// Hard budget for one auto-fetch source (connect + response + body).
/// 3.0.46 only bounded the connect, so a stalled body hung the button
/// silently forever.
const autoConfigSourceTimeout = Duration(seconds: 10);

/// How many auto-fetched configs are kept (fastest-probed by the
/// Xray engine scan; a bounded list keeps scan time sane).
const autoConfigCap = 120;

/// Parse a fetched list body into valid links (plain or base64).
List<String> parseAutoConfigBody(String body) =>
    extractXrayConfigs(body, cap: autoConfigCap);

/// Outcome of one auto-fetch attempt across [autoConfigSources].
class AutoConfigFetchResult {
  const AutoConfigFetchResult({
    required this.configs,
    required this.source,
    required this.failures,
  });
  final List<String> configs;

  /// Source that produced [configs], '' when every source failed.
  final String source;

  /// One short reason per failed source (never config contents).
  final List<String> failures;
  bool get ok => configs.isNotEmpty;
}

/// Try each source in order until one returns a body that actually
/// parses into configs. A source that throws, times out, returns an
/// empty body or a body with no valid config falls through to the
/// next mirror instead of ending the fetch (3.0.47 fix: 3.0.46
/// stopped at the first non-empty body and never bounded the body
/// read, so the button looked dead). [fetchBody] does the network
/// read for one source and throws on HTTP/network failure.
Future<AutoConfigFetchResult> fetchAutoConfigs({
  required Future<String> Function(String source) fetchBody,
  List<String> sources = autoConfigSources,
}) async {
  final failures = <String>[];
  for (final source in sources) {
    try {
      final body = await fetchBody(source);
      final configs = parseAutoConfigBody(body);
      if (configs.isNotEmpty) {
        return AutoConfigFetchResult(
            configs: configs, source: source, failures: failures);
      }
      failures.add('$source: no valid config in body');
    } catch (e) {
      failures.add('$source: $e');
    }
  }
  return AutoConfigFetchResult(
      configs: const [], source: '', failures: failures);
}

/// ECH: extract the `ech=` value from a DNS-over-HTTPS JSON answer
/// for an HTTPS (SVCB) record, e.g. Cloudflare/Google DoH:
/// {"Answer":[{"type":65,"data":"1 . alpn=\"h2\" ech=\"<base64>\""}]}
/// Returns '' when the record carries no ECH config.
String echFromDohJson(String jsonText) {
  try {
    final decoded = jsonDecode(jsonText);
    if (decoded is! Map) return '';
    final answers = decoded['Answer'];
    if (answers is! List) return '';
    for (final answer in answers) {
      if (answer is! Map) continue;
      final data = (answer['data'] ?? '').toString();
      final match = RegExp(r'ech="?([A-Za-z0-9+/=_-]+)"?').firstMatch(data);
      if (match != null) {
        final value = match.group(1)!;
        // A real ECHConfigList is a decent-size base64 blob; reject
        // presentation-format noise.
        if (value.length >= 24) return value;
      }
    }
  } catch (_) {
    // Malformed answer: no ECH, honestly.
  }
  return '';
}

/// Hosts (SNI or address) of TLS configs that still need an ECH key
/// resolved: tls security, no ech param of their own, real hostname.
List<String> echHostsNeeded(List<String> links) {
  final hosts = <String>{};
  for (final raw in links) {
    final link = parseXrayLink(raw);
    if (link == null || link.security != 'tls' || link.ech.isNotEmpty) {
      continue;
    }
    final name = link.sni.isNotEmpty ? link.sni : link.host;
    if (name.contains('.') &&
        !RegExp(r'^\d+\.\d+\.\d+\.\d+$').hasMatch(name)) {
      hosts.add(name.toLowerCase());
    }
  }
  return hosts.toList()..sort();
}

// ---------------------------------------------------------------------
// Route speed test + live graph math
// ---------------------------------------------------------------------

double mbps(int bytes, Duration elapsed) {
  if (bytes <= 0 || elapsed.inMilliseconds <= 0) return 0;
  return bytes * 8 / (elapsed.inMilliseconds / 1000) / 1000000;
}

String formatBytes(int bytes) {
  if (bytes < 1024) return '$bytes B';
  final units = ['KB', 'MB', 'GB', 'TB'];
  var value = bytes / 1024;
  var unit = units.first;
  for (final u in units) {
    unit = u;
    if (value < 1024 || u == units.last) break;
    value /= 1024;
  }
  return '${value.toStringAsFixed(value >= 100 ? 0 : 1)} $unit';
}

String formatRate(double bytesPerSecond) {
  if (bytesPerSecond <= 0) return '0 B/s';
  return '${formatBytes(bytesPerSecond.round())}/s';
}

/// Normalise a sample series to 0..1 points for the live graph.
/// Keeps at most [maxPoints] (downsamples by max-pooling so spikes
/// stay visible), all-zero series stays flat at 0.
List<double> graphPoints(List<double> samples, {int maxPoints = 60}) {
  if (samples.isEmpty) return const [];
  var series = samples;
  if (series.length > maxPoints) {
    final bucket = series.length / maxPoints;
    series = [
      for (var i = 0; i < maxPoints; i++)
        series
            .sublist((i * bucket).floor(),
                ((i + 1) * bucket).ceil().clamp(0, samples.length).toInt())
            .fold(0.0, (a, b) => a > b ? a : b),
    ];
  }
  final peak = series.fold(0.0, (a, b) => a > b ? a : b);
  if (peak <= 0) return List.filled(series.length, 0);
  return [for (final v in series) (v / peak).clamp(0.0, 1.0).toDouble()];
}

// ---------------------------------------------------------------------
// Monthly traffic ledger deltas
// ---------------------------------------------------------------------

String monthKey(DateTime at) =>
    '${at.year}-${at.month.toString().padLeft(2, '0')}';

/// Delta between two cumulative UID counter reads. Counters reset
/// on reboot/process death: a lower current value means the whole
/// current value is new traffic since the reset, never negative.
/// TrafficStats.UNSUPPORTED (-1) yields 0.
int counterDelta(int previous, int current) {
  if (current < 0) return 0;
  if (previous < 0) return 0;
  if (current >= previous) return current - previous;
  return current;
}

// ---------------------------------------------------------------------
// GPS spoof presets / validation
// ---------------------------------------------------------------------

class GpsPreset {
  const GpsPreset(this.nameFa, this.nameEn, this.lat, this.lng);
  final String nameFa;
  final String nameEn;
  final double lat;
  final double lng;
}

const gpsPresets = [
  GpsPreset('تهران', 'Tehran', 35.6892, 51.3890),
  GpsPreset('ارومیه', 'Urmia', 37.5527, 45.0761),
  GpsPreset('استانبول', 'Istanbul', 41.0082, 28.9784),
  GpsPreset('دبی', 'Dubai', 25.2048, 55.2708),
  GpsPreset('فرانکفورت', 'Frankfurt', 50.1109, 8.6821),
  GpsPreset('آمستردام', 'Amsterdam', 52.3676, 4.9041),
  GpsPreset('لندن', 'London', 51.5074, -0.1278),
  GpsPreset('نیویورک', 'New York', 40.7128, -74.0060),
];

bool validCoordinates(double? lat, double? lng) =>
    lat != null &&
    lng != null &&
    lat >= -90 &&
    lat <= 90 &&
    lng >= -180 &&
    lng <= 180 &&
    !(lat == 0 && lng == 0);

// ---------------------------------------------------------------------
// Pause / resume
// ---------------------------------------------------------------------

const pauseMinuteOptions = [5, 15, 30, 60];

/// Remaining pause time from the native deadline (epoch ms).
Duration pauseRemaining(int deadlineMs, DateTime now) {
  final left = deadlineMs - now.millisecondsSinceEpoch;
  return left <= 0 ? Duration.zero : Duration(milliseconds: left);
}
