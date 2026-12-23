import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/country_ping_cache.dart';
import 'package:tipstopnetwork/core/orchestrator.dart';

void main() {
  const deliverable = {'US', 'DE', 'NL', 'GB', 'FR', 'CA', 'JP', 'SG'};
  final now = DateTime(2026, 12, 23, 12);

  CountryPingCache seeded(Map<String, int> pings, {DateTime? at}) {
    final c = CountryPingCache();
    pings.forEach((country, ping) => c.record(
        country: country,
        engine: 'TIP PoW',
        pingMs: ping,
        score: Orchestrator.qualityScore,
        now: at ?? now));
    return c;
  }

  test('explores one unmeasured near country per connect, in order', () {
    var c = CountryPingCache();
    expect(
        c.target(deliverable: deliverable, score: Orchestrator.qualityScore, now: now)?.country,
        'GB');
    c = seeded({'GB': 564});
    final t = c.target(
        deliverable: deliverable, score: Orchestrator.qualityScore, now: now);
    expect(t?.country, 'FR');
    expect(t?.exploring, isTrue);
  });

  test('after exploration targets best cached ping', () {
    final c = seeded({'GB': 564, 'FR': 605, 'DE': 784, 'NL': 1420});
    final t = c.target(
        deliverable: deliverable, score: Orchestrator.qualityScore, now: now);
    expect(t?.country, 'GB');
    expect(t?.exploring, isFalse);
    expect(t?.pingMs, 564);
  });

  test('stale measurement is re-explored, IR/T1 never recorded', () {
    final old = now.subtract(const Duration(hours: 73));
    final c = seeded({'GB': 564, 'FR': 605, 'DE': 784, 'NL': 900}, at: old);
    expect(
        c.target(deliverable: deliverable, score: Orchestrator.qualityScore, now: now)?.country,
        'GB');
    c.record(
        country: 'IR',
        engine: 'TIP Direct',
        pingMs: 1,
        score: Orchestrator.qualityScore,
        now: now);
    c.record(
        country: 'T1',
        engine: 'Tor+WebTunnel',
        pingMs: 1,
        score: Orchestrator.qualityScore,
        now: now);
    expect(c.encode(), isNot(contains('"IR"')));
    expect(c.encode(), isNot(contains('"T1"')));
  });

  test('encode/decode round-trips, corrupt cache reads empty', () {
    final c = seeded({'GB': 564, 'FR': 605});
    final back = CountryPingCache.decode(c.encode());
    expect(
        back.best(deliverable: deliverable, score: Orchestrator.qualityScore, now: now)?.country,
        'GB');
    expect(CountryPingCache.decode('not json').encode(), '{}');
    expect(CountryPingCache.decode(null).encode(), '{}');
  });

  test('one bad sample does not evict a fresh good one', () {
    final c = seeded({'GB': 564});
    c.record(
        country: 'GB',
        engine: 'TIP PoW',
        pingMs: 2000,
        score: Orchestrator.qualityScore,
        now: now);
    expect(
        c.best(deliverable: deliverable, score: Orchestrator.qualityScore, now: now)?.pingMs,
        564);
  });
}
