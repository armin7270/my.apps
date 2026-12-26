import 'dart:convert';

/// Lightweight recent country-quality memory for Best-ping Auto
/// (Armin, 2026-12-23): best foreign country by measured ping AND
/// real download speed, excluding direct/IR exits, without probing
/// extra countries on every connect.
///
/// Device lesson 2026-12-23 19:08 (3.0.42): GB was targeted from a
/// cached 628ms ping while the real post-TUN ping was 1989ms and
/// Telegram never opened. The old cache kept only the BEST ping
/// for 72h and rejected the fresh bad measurement, so a degraded
/// country kept winning forever. Now the LATEST real measurement
/// always replaces the old one, freshness is 24h, the winner's
/// ping is recorded post-TUN together with a real in-tunnel
/// download-speed sample, and selection scores ping x speed.
///
/// Exploration is bounded and one-country-per-connect over the
/// fast pool. NL leads (PoW and Geph can both deliver it, so the
/// race can pick a single-tunnel Geph exit instead of the double
/// WARP+Psiphon path), then DE, PL (Geph), GB, FR, LT, US, CA.
/// Tor-only
/// European countries are deliberately not in the pool: Tor
/// throughput would make the speed problem worse, not better.
class CountryPing {
  const CountryPing(
      {required this.country,
      required this.engine,
      required this.pingMs,
      required this.atMs,
      this.speedMbps});
  final String country;
  final String engine;
  final int pingMs;
  final int atMs;

  /// Real in-tunnel download speed measured through the winner's
  /// own SOCKS after TUN. Null = not measured (old cache entries,
  /// manual connects, failed speed probe): scored neutrally.
  final double? speedMbps;
}

class CountryPingCache {
  CountryPingCache([Map<String, CountryPing>? entries])
      : _entries = {...?entries};

  static const freshFor = Duration(hours: 24);
  static const maxEntries = 32;

  /// Best-ping pool, exploration order (3.0.44): NL first because
  /// both TIP PoW and Geph deliver it, then DE, PL (Geph), GB, FR,
  /// LT, US and CA (Geph/PoW). One unmeasured/stale country per
  /// connect; exploration never tears down a usable winner.
  static const exploreCountries = [
    'NL', 'DE', 'PL', 'GB', 'FR', 'LT', 'US', 'CA'
  ];
  static const bestPool = {'NL', 'DE', 'PL', 'GB', 'FR', 'LT', 'US', 'CA'};

  /// Geph free-account exits (device-proven CA/LT/NL/PL); the
  /// European ones join the BEST pool alongside the PoW regions.
  static const gephFreeCountries = {'CA', 'LT', 'NL', 'PL'};

  final Map<String, CountryPing> _entries;
  bool _dirty = false;
  bool get dirty => _dirty;
  void markSaved() => _dirty = false;

  static bool _usable(String? country) =>
      country != null &&
      country.length == 2 &&
      country != 'IR' &&
      country != 'T1';

  /// Record the latest real measurement for a country. The fresh
  /// sample ALWAYS replaces the old entry — a degraded country
  /// must stop winning on a stale good ping (3.0.42 GB lesson).
  /// IR/T1/unverifiable and non-positive pings never enter.
  ///
  /// [speedMbps] is the measured in-tunnel download speed. When it
  /// is null the previous speed is kept only while still fresh
  /// (manual connect without a speed probe), unless [clearSpeed]
  /// is set — the BEST winner always probes speed, so a failed
  /// probe honestly resets speed to unknown/neutral instead of
  /// keeping an old good number.
  void record(
      {required String? country,
      required String engine,
      required int? pingMs,
      double? speedMbps,
      bool clearSpeed = false,
      DateTime? now}) {
    if (!_usable(country) || pingMs == null || pingMs <= 0) return;
    final at = now ?? DateTime.now();
    final old = _entries[country];
    final speed = speedMbps ??
        (clearSpeed || old == null || !_fresh(old, at)
            ? null
            : old.speedMbps);
    _entries[country!] = CountryPing(
        country: country,
        engine: engine,
        pingMs: pingMs,
        atMs: at.millisecondsSinceEpoch,
        speedMbps: (speed != null && speed > 0) ? speed : null);
    _dirty = true;
    if (_entries.length > maxEntries) {
      final sorted = _entries.values.toList()
        ..sort((a, b) => a.atMs.compareTo(b.atMs));
      for (final e in sorted.take(_entries.length - maxEntries)) {
        _entries.remove(e.country);
      }
    }
  }

  /// Record a complete BEST race failure for [country] (3.0.46,
  /// device NL 2026-12-26: every engine died in traffic yet the
  /// excellent cache kept targeting NL forever). The country is
  /// demoted hard and fresh, so the next connect explores/scores
  /// away from it instead of locking onto a dead country.
  void markFailed({required String? country, required String engine}) {
    if (!_usable(country)) return;
    _entries[country!] = CountryPing(
        country: country,
        engine: engine,
        pingMs: 5000,
        atMs: DateTime.now().millisecondsSinceEpoch);
    _dirty = true;
  }

  bool _fresh(CountryPing e, DateTime now) =>
      now.millisecondsSinceEpoch - e.atMs <= freshFor.inMilliseconds;

  /// Lowest selection score among fresh entries the caller can
  /// actually deliver, skipping [exclude]d countries, or null.
  CountryPing? best(
      {required Set<String> deliverable,
      required double Function(CountryPing entry) score,
      Set<String> exclude = const {},
      DateTime? now}) {
    final at = now ?? DateTime.now();
    CountryPing? winner;
    for (final e in _entries.values) {
      if (!deliverable.contains(e.country) ||
          exclude.contains(e.country) ||
          !_fresh(e, at)) {
        continue;
      }
      if (winner == null || score(e) < score(winner)) {
        winner = e;
      }
    }
    return winner;
  }

  /// A fresh cached country this good must not be preempted by
  /// distant exploration (device 2026-12-26: DE was cached at
  /// 409ms/3.8Mbps, yet BEST explored far CA first, rejected it
  /// at 888ms/2.2Mbps and only then landed on DE — 22s total).
  static const goodPingMs = 800;
  static const goodSpeedMbps = 3.0;

  /// A fresh cached country this good is targeted directly;
  /// exploration waits until it degrades or goes stale.
  static const excellentPingMs = 550;

  static bool _good(CountryPing e) =>
      e.pingMs <= goodPingMs &&
      (e.speedMbps == null || e.speedMbps! >= goodSpeedMbps);

  static bool _excellent(CountryPing e) =>
      e.pingMs <= excellentPingMs &&
      e.speedMbps != null &&
      e.speedMbps! >= goodSpeedMbps;

  /// Country Best-ping Auto should target on this connect.
  /// Exploration is bounded one-country-per-connect in pool
  /// order (Europe before US/CA), but it never preempts a known
  /// good country: an excellent fresh cache entry is targeted
  /// directly, and distant US/CA exploration only runs when no
  /// fresh good country is known. Otherwise the first pool
  /// country without a fresh measurement is explored, else the
  /// best fresh one by ping+speed score wins. [exclude] removes
  /// countries already tried in this connect (the one automatic
  /// switch). Null only when no pool country is deliverable.
  ({String country, bool exploring, int? pingMs, double? speedMbps})? target(
      {required Set<String> deliverable,
      required double Function(CountryPing entry) score,
      Set<String> exclude = const {},
      DateTime? now}) {
    final at = now ?? DateTime.now();
    final b =
        best(deliverable: deliverable, score: score, exclude: exclude, now: at);
    ({String country, bool exploring, int? pingMs, double? speedMbps})?
        exploit() => b == null
            ? null
            : (
                country: b.country,
                exploring: false,
                pingMs: b.pingMs,
                speedMbps: b.speedMbps
              );
    if (b != null && _excellent(b)) return exploit();
    for (final c in exploreCountries) {
      if (!deliverable.contains(c) || exclude.contains(c)) continue;
      final e = _entries[c];
      if (e == null || !_fresh(e, at)) {
        // Distant exploration never jumps ahead of a known good
        // (nearer) country; near exploration still fills the
        // European pool while the best cache is merely good.
        if ((c == 'US' || c == 'CA') && b != null && _good(b)) {
          return exploit();
        }
        return (
          country: c,
          exploring: true,
          pingMs: e?.pingMs,
          speedMbps: e?.speedMbps
        );
      }
    }
    return exploit();
  }

  String encode() => jsonEncode({
        for (final e in _entries.values)
          e.country: {
            'e': e.engine,
            'p': e.pingMs,
            't': e.atMs,
            if (e.speedMbps != null) 's': e.speedMbps,
          }
      });

  static CountryPingCache decode(String? raw) {
    if (raw == null || raw.isEmpty) return CountryPingCache();
    try {
      final map = jsonDecode(raw);
      if (map is! Map) return CountryPingCache();
      final entries = <String, CountryPing>{};
      for (final kv in map.entries) {
        final country = kv.key.toString();
        final v = kv.value;
        if (!_usable(country) || v is! Map) continue;
        final ping = (v['p'] as num?)?.toInt();
        final at = (v['t'] as num?)?.toInt();
        if (ping == null || ping <= 0 || at == null) continue;
        // Old caches have no 's' speed field: reads as unknown.
        final speed = (v['s'] as num?)?.toDouble();
        entries[country] = CountryPing(
            country: country,
            engine: v['e']?.toString() ?? '',
            pingMs: ping,
            atMs: at,
            speedMbps: (speed != null && speed > 0) ? speed : null);
      }
      return CountryPingCache(entries);
    } on FormatException {
      return CountryPingCache();
    }
  }
}
