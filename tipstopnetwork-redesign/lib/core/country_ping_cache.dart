import 'dart:convert';

/// Lightweight recent country-ping memory for Auto (Armin,
/// 2026-12-23): best foreign country by measured ping, excluding
/// direct/IR exits, without probing extra countries on every
/// connect. Only pings the existing race/proof already measured
/// are recorded — no extra engines, no background probes.
///
/// Exploration is bounded and one-country-per-connect: while a
/// near candidate has no fresh measurement, Auto targets the
/// first unexplored one (GB, FR, DE, NL — the full-throughput
/// PoW regions nearest Iran); once all four are fresh it simply
/// targets the lowest quality score. A measurement goes stale
/// after [freshFor], so a country is re-measured at most once
/// per freshness window instead of on every connect.
class CountryPing {
  const CountryPing(
      {required this.country,
      required this.engine,
      required this.pingMs,
      required this.atMs});
  final String country;
  final String engine;
  final int pingMs;
  final int atMs;
}

class CountryPingCache {
  CountryPingCache([Map<String, CountryPing>? entries])
      : _entries = {...?entries};

  static const freshFor = Duration(hours: 72);
  static const maxEntries = 32;

  /// Bounded exploration set, nearest full-throughput regions
  /// first. Deliberately not every PoW region: US/CA/JP/SG are
  /// far enough from Iran that they cannot win on ping against a
  /// healthy European exit, and probing them would only add
  /// connects. A fresh measurement for one of them (from a
  /// manual lock) still competes in [best] below.
  static const exploreCountries = ['GB', 'FR', 'DE', 'NL'];

  final Map<String, CountryPing> _entries;
  bool _dirty = false;
  bool get dirty => _dirty;
  void markSaved() => _dirty = false;

  static bool _usable(String? country) =>
      country != null &&
      country.length == 2 &&
      country != 'IR' &&
      country != 'T1';

  /// Record one already-measured ping. IR/T1/unverifiable and
  /// non-positive pings never enter. Keeps the better (lower
  /// quality) measurement per country while fresh, so one bad
  /// sample cannot evict a proven good one; a stale entry is
  /// always replaced by the new measurement.
  void record(
      {required String? country,
      required String engine,
      required int? pingMs,
      required double Function(String engine, int pingMs) score,
      DateTime? now}) {
    if (!_usable(country) || pingMs == null || pingMs <= 0) return;
    final at = now ?? DateTime.now();
    final old = _entries[country];
    if (old != null &&
        _fresh(old, at) &&
        score(old.engine, old.pingMs) <= score(engine, pingMs)) {
      return;
    }
    _entries[country!] = CountryPing(
        country: country,
        engine: engine,
        pingMs: pingMs,
        atMs: at.millisecondsSinceEpoch);
    _dirty = true;
    if (_entries.length > maxEntries) {
      final sorted = _entries.values.toList()
        ..sort((a, b) => a.atMs.compareTo(b.atMs));
      for (final e in sorted.take(_entries.length - maxEntries)) {
        _entries.remove(e.country);
      }
    }
  }

  bool _fresh(CountryPing e, DateTime now) =>
      now.millisecondsSinceEpoch - e.atMs <= freshFor.inMilliseconds;

  /// Lowest quality score among fresh entries the caller can
  /// actually deliver ([deliverable] = PoW region list), or null.
  CountryPing? best(
      {required Set<String> deliverable,
      required double Function(String engine, int pingMs) score,
      DateTime? now}) {
    final at = now ?? DateTime.now();
    CountryPing? winner;
    for (final e in _entries.values) {
      if (!deliverable.contains(e.country) || !_fresh(e, at)) continue;
      if (winner == null ||
          score(e.engine, e.pingMs) < score(winner.engine, winner.pingMs)) {
        winner = e;
      }
    }
    return winner;
  }

  /// Country Auto should target on this connect: the first
  /// exploration country without a fresh measurement, else the
  /// best fresh one. Null only when nothing is known and the
  /// exploration set is somehow empty.
  ({String country, bool exploring, int? pingMs})? target(
      {required Set<String> deliverable,
      required double Function(String engine, int pingMs) score,
      DateTime? now}) {
    final at = now ?? DateTime.now();
    for (final c in exploreCountries) {
      if (!deliverable.contains(c)) continue;
      final e = _entries[c];
      if (e == null || !_fresh(e, at)) {
        return (country: c, exploring: true, pingMs: e?.pingMs);
      }
    }
    final b = best(deliverable: deliverable, score: score, now: at);
    if (b == null) return null;
    return (country: b.country, exploring: false, pingMs: b.pingMs);
  }

  String encode() => jsonEncode({
        for (final e in _entries.values)
          e.country: {'e': e.engine, 'p': e.pingMs, 't': e.atMs}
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
        entries[country] = CountryPing(
            country: country,
            engine: v['e']?.toString() ?? '',
            pingMs: ping,
            atMs: at);
      }
      return CountryPingCache(entries);
    } on FormatException {
      return CountryPingCache();
    }
  }
}
