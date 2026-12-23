import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/country_ping_cache.dart';
import 'package:tipstopnetwork/core/orchestrator.dart';

void main() {
  const deliverable = {'GB', 'FR', 'DE', 'NL', 'US', 'PL', 'LT'};
  final now = DateTime(2026, 12, 23, 19);

  CountryPingCache seeded(Map<String, int> pings,
      {DateTime? at, Map<String, double> speeds = const {}}) {
    final c = CountryPingCache();
    pings.forEach((country, ping) => c.record(
        country: country,
        engine: 'TIP PoW',
        pingMs: ping,
        speedMbps: speeds[country],
        now: at ?? now));
    return c;
  }

  test('explores one unmeasured pool country per connect, in order', () {
    var c = CountryPingCache();
    expect(
        c.target(
                deliverable: deliverable,
                score: Orchestrator.countryScore,
                now: now)
            ?.country,
        'GB');
    c = seeded({'GB': 564});
    final t = c.target(
        deliverable: deliverable, score: Orchestrator.countryScore, now: now);
    expect(t?.country, 'FR');
    expect(t?.exploring, isTrue);
  });

  test('3.0.43: US, PL and LT are explored after fast Europe', () {
    var c = seeded({'GB': 564, 'FR': 605, 'DE': 784, 'NL': 900});
    expect(
        c.target(
                deliverable: deliverable,
                score: Orchestrator.countryScore,
                now: now)
            ?.country,
        'US');
    c = seeded({'GB': 564, 'FR': 605, 'DE': 784, 'NL': 900, 'US': 817});
    expect(
        c.target(
                deliverable: deliverable,
                score: Orchestrator.countryScore,
                now: now)
            ?.country,
        'PL');
    c = seeded(
        {'GB': 564, 'FR': 605, 'DE': 784, 'NL': 900, 'US': 817, 'PL': 700});
    expect(
        c.target(
                deliverable: deliverable,
                score: Orchestrator.countryScore,
                now: now)
            ?.country,
        'LT');
  });

  test('after exploration targets best ping+speed score', () {
    final c = seeded(
        {'GB': 564, 'FR': 605, 'DE': 784, 'NL': 1420, 'US': 817, 'PL': 700, 'LT': 650});
    final t = c.target(
        deliverable: deliverable, score: Orchestrator.countryScore, now: now);
    expect(t?.country, 'GB');
    expect(t?.exploring, isFalse);
    expect(t?.pingMs, 564);
  });

  test('3.0.43: real speed beats a lower ping with dead speed', () {
    // GB ping looks best but downloads at 1Mbps; FR is faster.
    final c = seeded(
        {'GB': 500, 'FR': 700, 'DE': 784, 'NL': 900, 'US': 817, 'PL': 750, 'LT': 800},
        speeds: {'GB': 1, 'FR': 30});
    final t = c.target(
        deliverable: deliverable, score: Orchestrator.countryScore, now: now);
    expect(t?.country, 'FR');
    expect(t?.speedMbps, 30);
  });

  test('3.0.43: latest bad measurement replaces the good old one', () {
    // Device 2026-12-23 19:08: GB cached 628ms, real 1989ms, and
    // the old cache kept 628 so GB kept winning. Never again.
    final c = seeded({'GB': 628, 'FR': 729});
    c.record(
        country: 'GB',
        engine: 'TIP PoW',
        pingMs: 1989,
        speedMbps: 1.2,
        clearSpeed: true,
        now: now);
    final best = c.best(
        deliverable: deliverable, score: Orchestrator.countryScore, now: now);
    expect(best?.country, 'FR');
    expect(
        c.best(
                deliverable: const {'GB'},
                score: Orchestrator.countryScore,
                now: now)
            ?.pingMs,
        1989);
  });

  test('stale after 24h is re-explored, IR/T1 never recorded', () {
    final old = now.subtract(const Duration(hours: 25));
    final c = seeded(
        {'GB': 564, 'FR': 605, 'DE': 784, 'NL': 900, 'US': 817, 'PL': 700, 'LT': 650},
        at: old);
    expect(
        c.target(
                deliverable: deliverable,
                score: Orchestrator.countryScore,
                now: now)
            ?.country,
        'GB');
    c.record(country: 'IR', engine: 'TIP Direct', pingMs: 1, now: now);
    c.record(country: 'T1', engine: 'Tor+WebTunnel', pingMs: 1, now: now);
    expect(c.encode(), isNot(contains('"IR"')));
    expect(c.encode(), isNot(contains('"T1"')));
  });

  test('encode/decode round-trips speed, old cache without speed reads', () {
    final c = seeded({'GB': 564, 'FR': 605}, speeds: {'GB': 12.5});
    final back = CountryPingCache.decode(c.encode());
    final best = back.best(
        deliverable: deliverable, score: Orchestrator.countryScore, now: now);
    expect(best?.country, 'GB');
    expect(best?.speedMbps, 12.5);
    // Pre-3.0.43 cache shape: no 's' field.
    final oldCache = CountryPingCache.decode(
        '{"GB":{"e":"TIP PoW","p":628,"t":${now.millisecondsSinceEpoch}}}');
    final oldBest = oldCache.best(
        deliverable: deliverable, score: Orchestrator.countryScore, now: now);
    expect(oldBest?.pingMs, 628);
    expect(oldBest?.speedMbps, isNull);
    expect(CountryPingCache.decode('not json').encode(), '{}');
    expect(CountryPingCache.decode(null).encode(), '{}');
  });

  test('exclude removes a country from exploration and best', () {
    final c = seeded({'FR': 605});
    final t = c.target(
        deliverable: deliverable,
        score: Orchestrator.countryScore,
        exclude: const {'GB'},
        now: now);
    expect(t?.country, 'DE');
  });
}
