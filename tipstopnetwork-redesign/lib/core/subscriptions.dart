/// Independent share-link / subscription parser for vless, trojan and
/// shadowsocks, written from the URI formats themselves.
///
/// A malformed line is reported in [SubscriptionParseResult.errors] with
/// its line number and reason — never silently dropped or guessed at.
library;

import 'dart:convert';

enum ProxyProtocol { vless, trojan, shadowsocks }

class ProxyConfig {
  const ProxyConfig({
    required this.protocol,
    required this.host,
    required this.port,
    required this.credential,
    this.name = '',
    this.method,
    this.params = const {},
    this.raw = '',
  });

  final ProxyProtocol protocol;
  final String host;
  final int port;

  /// UUID for vless, password for trojan/shadowsocks.
  final String credential;

  /// Cipher for shadowsocks (e.g. aes-256-gcm); null otherwise.
  final String? method;

  /// Display name from the #fragment.
  final String name;

  /// Query parameters (transport, security, sni, path, ...), decoded.
  final Map<String, String> params;

  /// Original link, kept so native side can consume it verbatim if needed.
  final String raw;

  @override
  String toString() =>
      '${protocol.name}://$host:$port${name.isEmpty ? '' : ' ($name)'}';
}

class SubscriptionParseResult {
  const SubscriptionParseResult(this.configs, this.errors);
  final List<ProxyConfig> configs;

  /// "line N: reason" for every non-empty line that failed to parse.
  final List<String> errors;
}

String _b64Decode(String input) {
  var s = input.trim().replaceAll('-', '+').replaceAll('_', '/');
  final pad = (4 - s.length % 4) % 4;
  s = s.padRight(s.length + pad, '=');
  return utf8.decode(base64.decode(s));
}

int _port(Uri uri, String link) {
  // Uri.port defaults to the scheme default when absent; require explicit.
  if (!uri.hasPort) {
    throw FormatException('missing port', link);
  }
  final p = uri.port;
  if (p <= 0 || p > 65535) throw FormatException('port out of range: $p', link);
  return p;
}

String _host(Uri uri, String link) {
  if (uri.host.isEmpty) throw FormatException('missing host', link);
  return uri.host;
}

ProxyConfig _parseVlessTrojan(Uri uri, String link, ProxyProtocol protocol) {
  final credential = Uri.decodeComponent(uri.userInfo);
  if (credential.isEmpty) {
    throw FormatException(
        protocol == ProxyProtocol.vless ? 'missing uuid' : 'missing password',
        link);
  }
  return ProxyConfig(
    protocol: protocol,
    host: _host(uri, link),
    port: _port(uri, link),
    credential: credential,
    name: Uri.decodeComponent(uri.fragment),
    params: uri.queryParameters,
    raw: link,
  );
}

ProxyConfig _parseShadowsocks(String link) {
  final uri = Uri.parse(link);
  final name = Uri.decodeComponent(uri.fragment);

  // SIP002: ss://base64(method:password)@host:port/?params#name
  // (userInfo may also be plain method:password in some clients.)
  // Legacy links have no '@', so userInfo is empty even though Uri.parse
  // treats the base64 blob as the authority/host.
  if (uri.host.isNotEmpty && uri.userInfo.isNotEmpty) {
    var userInfo = Uri.decodeComponent(uri.userInfo);
    if (!userInfo.contains(':')) {
      try {
        userInfo = _b64Decode(userInfo);
      } on FormatException {
        throw FormatException('invalid ss userinfo', link);
      }
    }
    final split = userInfo.indexOf(':');
    if (split <= 0) throw FormatException('missing ss method/password', link);
    return ProxyConfig(
      protocol: ProxyProtocol.shadowsocks,
      host: _host(uri, link),
      port: _port(uri, link),
      method: userInfo.substring(0, split),
      credential: userInfo.substring(split + 1),
      name: name,
      params: uri.queryParameters,
      raw: link,
    );
  }

  // Legacy: ss://base64(method:password@host:port)#name
  final body = link.substring('ss://'.length).split('#').first.split('?').first;
  final String decoded;
  try {
    decoded = _b64Decode(Uri.decodeComponent(body));
  } on FormatException {
    throw FormatException('invalid legacy ss payload', link);
  }
  final inner = Uri.parse('ss://$decoded');
  final userInfo = Uri.decodeComponent(inner.userInfo);
  final split = userInfo.indexOf(':');
  if (split <= 0) throw FormatException('missing ss method/password', link);
  return ProxyConfig(
    protocol: ProxyProtocol.shadowsocks,
    host: _host(inner, link),
    port: _port(inner, link),
    method: userInfo.substring(0, split),
    credential: userInfo.substring(split + 1),
    name: name,
    raw: link,
  );
}

/// Parse one share link. Throws [FormatException] with the real reason.
ProxyConfig parseProxyLink(String link) {
  final trimmed = link.trim();
  final uri = Uri.parse(trimmed);
  return switch (uri.scheme.toLowerCase()) {
    'vless' => _parseVlessTrojan(uri, trimmed, ProxyProtocol.vless),
    'trojan' => _parseVlessTrojan(uri, trimmed, ProxyProtocol.trojan),
    'ss' => _parseShadowsocks(trimmed),
    _ => throw FormatException('unsupported scheme: ${uri.scheme}', trimmed),
  };
}

/// Parse a subscription body: either plain lines of links, or the whole
/// body base64-encoded (the common subscription format). Blank lines and
/// `#` comment lines are skipped; bad lines land in errors, good ones in
/// configs — one broken link never sinks the rest.
SubscriptionParseResult parseSubscription(String body) {
  var text = body.trim();
  if (!text.contains('://')) {
    try {
      final decoded = _b64Decode(text.replaceAll(RegExp(r'\s+'), ''));
      if (decoded.contains('://')) text = decoded;
    } on FormatException {
      // Not base64 either; fall through and report per-line errors.
    }
  }
  final configs = <ProxyConfig>[];
  final errors = <String>[];
  final lines = text.split(RegExp(r'\r?\n'));
  for (var i = 0; i < lines.length; i++) {
    final line = lines[i].trim();
    if (line.isEmpty || line.startsWith('#')) continue;
    try {
      configs.add(parseProxyLink(line));
    } on FormatException catch (e) {
      errors.add('line ${i + 1}: ${e.message}');
    }
  }
  return SubscriptionParseResult(configs, errors);
}
