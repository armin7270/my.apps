// NOTE: written but NOT executed — no Flutter/Dart SDK in the authoring
// environment. Run with `flutter test test/adapters_test.dart` once the
// SDK is available; treat any failure there as the source of truth.
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/adapters.dart';
import 'package:tipstopnetwork/core/engine_contract.dart';
import 'package:tipstopnetwork/core/native_bridge.dart';
import 'package:tipstopnetwork/core/peer_scan.dart';

void main() {
  group('peer_scan (Windows 2.8.5 rebuild)', () {
    test('pool is 48 distinct candidates in 162.159.198.0/24', () {
      final pool = directPeerPool();
      expect(pool.length, 48);
      expect(pool.toSet().length, 48);
      expect(pool.every((p) => p.startsWith('162.159.198.')), isTrue);
    });

    test('verified first, then cache, then pool; duplicates dropped', () {
      final poolFirst = directPeerPool().first;
      final candidates = peerCandidates(
        verifiedPeer: '162.159.198.99',
        cachedPeers: ['162.159.198.100', poolFirst],
      );
      expect(candidates[0].peer, '162.159.198.99');
      expect(candidates[0].source, PeerSource.verified);
      expect(candidates[1].peer, '162.159.198.100');
      expect(candidates[1].source, PeerSource.cache);
      // poolFirst appears once (as cache), so total = 48 pool + 2 extra.
      expect(candidates.length, 50);
      expect(candidates.where((c) => c.peer == poolFirst).length, 1);
    });

    test('fastest accepted wins; none accepted means null, no forced peer',
        () {
      expect(selectFastest(const []), isNull);
      final best = selectFastest(const [
        AcceptedPeer('162.159.198.1', 90),
        AcceptedPeer('162.159.198.2', 41),
        AcceptedPeer('162.159.198.3', 41),
      ]);
      expect(best?.peer, '162.159.198.2'); // tie keeps scan order
    });

    test('parseAcceptedPeers skips malformed entries', () {
      final parsed = parseAcceptedPeers([
        {'peer': '162.159.198.1', 'pingMs': 55},
        {'peer': '162.159.198.2'},
        'junk',
      ]);
      expect(parsed.length, 1);
      expect(parsed.single.pingMs, 55);
      expect(parseAcceptedPeers(null), isEmpty);
    });
  });

  group('bridge dedupe', () {
    test('keeps last fingerprint per address', () {
      final out = dedupeBridges([
        '192.0.2.82:443:AAA:webtunnel',
        '198.51.100.7:443:BBB:webtunnel',
        '192.0.2.82:443:CCC:webtunnel',
      ]);
      expect(out, [
        '198.51.100.7:443:BBB:webtunnel',
        '192.0.2.82:443:CCC:webtunnel',
      ]);
    });
  });

  group('error mapping', () {
    test('PlatformException keeps its native code', () {
      final e = NativeBridge.mapPlatformException(
          PlatformException(code: 'SCAN_FAILED', message: 'no route'));
      expect(e.code, EngineErrorCode.nativeError);
      expect(e.nativeCode, 'SCAN_FAILED');
      expect(e.message, 'no route');
    });

    test('missing native side is nativeUnavailable, honestly', () async {
      final bridge = NativeBridge(
        invoker: (method, args) async =>
            throw MissingPluginException('no implementation'),
      );
      await expectLater(
        bridge.scan('tip_direct'),
        throwsA(isA<EngineException>()
            .having((e) => e.code, 'code', EngineErrorCode.nativeUnavailable)),
      );
    });

    test('phase timeout maps to timeout code', () async {
      final bridge = NativeBridge(
        invoker: (method, args) =>
            Future<dynamic>.delayed(const Duration(milliseconds: 200)),
        timeouts: const PhaseTimeouts(scan: Duration(milliseconds: 10)),
      );
      await expectLater(
        bridge.scan('xray'),
        throwsA(isA<EngineException>()
            .having((e) => e.code, 'code', EngineErrorCode.timeout)),
      );
    });

    test('cancellation maps to cancelled and stops the engine', () async {
      final calls = <String>[];
      final bridge = NativeBridge(
        invoker: (method, args) async {
          calls.add(method);
          await Future<void>.delayed(const Duration(milliseconds: 200));
          return null;
        },
      );
      final token = CancelToken();
      final future = bridge.start('geph', cancelToken: token);
      token.cancel();
      await expectLater(
        future,
        throwsA(isA<EngineException>()
            .having((e) => e.code, 'code', EngineErrorCode.cancelled)),
      );
      expect(calls, contains('stop'));
    });

    test('exit proof answered by another engine is rejected', () async {
      final bridge = NativeBridge(
        invoker: (method, args) async =>
            {'ip': '203.0.113.7', 'country': 'US', 'engine': 'xray'},
      );
      await expectLater(
        bridge.proveExit('tor_webtunnel'),
        throwsA(isA<EngineException>()
            .having((e) => e.code, 'code', EngineErrorCode.badResponse)),
      );
    });
  });

  group('adapters', () {
    NativeBridge fakeBridge(List<(String, Map<String, dynamic>)> log,
        {Map<String, dynamic>? scanResponse}) {
      return NativeBridge(invoker: (method, args) async {
        log.add((method, args));
        return switch (method) {
          'scan' => scanResponse ??
              {'checked': 48, 'total': 48, 'accepted': 15, 'selected': 'x'},
          'probeTraffic' => 42,
          'proveExit' => {'ip': '203.0.113.7', 'country': 'US'},
          _ => null,
        };
      });
    }

    test('Direct is network-decided and picks fastest accepted peer',
        () async {
      final log = <(String, Map<String, dynamic>)>[];
      final direct = DirectAdapter(
        fakeBridge(log, scanResponse: {
          'checked': 50,
          'total': 50,
          'accepted': 2,
          'selected': '162.159.198.1',
          'acceptedPeers': [
            {'peer': '162.159.198.1', 'pingMs': 90},
            {'peer': '162.159.198.2', 'pingMs': 41},
          ],
        }),
        verifiedPeer: '162.159.198.99',
      );
      expect(direct.networkDecidedExit, isTrue);
      final scan = await direct.scan(lock: 'US');
      expect(scan.selected, '162.159.198.2');
      final params = log.single.$2['params'] as Map<String, dynamic>;
      expect((params['candidates'] as List).first, '162.159.198.99');
      expect((params['candidates'] as List).length, 49);
    });

    test('Tor dedupes bridges and asks new circuit on prove retry',
        () async {
      final log = <(String, Map<String, dynamic>)>[];
      final tor = TorAdapter(fakeBridge(log), bridges: [
        '192.0.2.82:443:AAA:webtunnel',
        '192.0.2.82:443:CCC:webtunnel',
      ]);
      final scan = await tor.scan(lock: 'US');
      await tor.start(scan);
      await tor.proveExit();
      await tor.proveExit();
      final startParams = log
          .firstWhere((e) => e.$1 == 'start')
          .$2['params'] as Map<String, dynamic>;
      expect(startParams['bridges'], ['192.0.2.82:443:CCC:webtunnel']);
      expect(startParams['exitNodes'], '{US}');
      final proves = log.where((e) => e.$1 == 'proveExit').toList();
      expect((proves[0].$2['params'] as Map)['newCircuit'], isFalse);
      expect((proves[1].$2['params'] as Map)['newCircuit'], isTrue);
      expect((proves[1].$2['params'] as Map)['proofPath'], 'own');
    });

    test('stop is idempotent: one native stop, repeats are no-ops',
        () async {
      final log = <(String, Map<String, dynamic>)>[];
      final geph = GephAdapter(fakeBridge(log));
      await geph.stop(); // never started: no native call
      expect(log.where((e) => e.$1 == 'stop'), isEmpty);
      await geph.scan();
      await Future.wait([geph.stop(), geph.stop()]);
      await geph.stop();
      expect(log.where((e) => e.$1 == 'stop').length, 1);
    });


    test('PoW start gets 150s deadline, sent to native as timeoutMs',
        () async {
      final log = <(String, Map<String, dynamic>)>[];
      final pow = PowAdapter(fakeBridge(log));
      expect(pow.startTimeout, const Duration(seconds: 150));
      final scan = await pow.scan(lock: 'US');
      await pow.start(scan);
      final startArgs =
          log.firstWhere((e) => e.$1 == 'start').$2;
      expect(startArgs['engine'], 'tip_pow');
      expect(startArgs['timeoutMs'], 150000);
      // Every bridge call carries timeoutMs so native matches Dart.
      expect(log.firstWhere((e) => e.$1 == 'scan').$2['timeoutMs'],
          const PhaseTimeouts().scan.inMilliseconds);
    });

    test('friendly engine errors are short FA/EN, never raw', () {
      const timeout = EngineException(
          EngineErrorCode.timeout, 'start for tip_pow timed out after 150s');
      expect(friendlyEngineError(timeout, fa: true),
          'مهلت اتصال تمام شد؛ دوباره تلاش کن');
      expect(friendlyEngineError(timeout, fa: false),
          'Connection timed out; try again');
      const notImpl = EngineException(
          EngineErrorCode.nativeError, 'nope',
          nativeCode: 'NOT_IMPLEMENTED');
      expect(friendlyEngineError(notImpl, fa: true),
          'این موتور هنوز در این نسخه فعال نیست');
      expect(friendlyEngineErrorDetail('$timeout', fa: true),
          'مهلت اتصال تمام شد؛ دوباره تلاش کن');
      expect(friendlyEngineErrorDetail('48/48 accepted=8', fa: true),
          isNull);
    });

    test('PoW deliverable list and GameDNS delivers no locked country', () {
      final bridge = fakeBridge([]);
      expect(PowAdapter(bridge).deliverableCountries, contains('US'));
      expect(GameDnsAdapter(bridge).deliverableCountries, isEmpty);
      // WARP-family exits from Iran are IR: a foreign lock must
      // pre-reject Direct/Clean IP instead of starting them.
      expect(DirectAdapter(bridge).deliverableCountries, {'IR'});
      expect(CleanIpAdapter(bridge).deliverableCountries, {'IR'});
      // Direct and PoW share the WARP outer core resource group.
      expect(DirectAdapter(bridge).resourceGroup, 'warp-outer');
      expect(PowAdapter(bridge).resourceGroup, 'warp-outer');
    });

    test('Tor start timeout covers slow bootstrap + fragment retry', () {
      expect(TorAdapter(fakeBridge([])).startTimeout,
          const Duration(seconds: 240));
    });

    test('buildAdapters returns the full real set', () {
      final names = buildAdapters().map((a) => a.name).toSet();
      expect(names, {
        'TIP PoW',
        'TIP Direct',
        'Geph',
        'Tor+WebTunnel',
        'Clean IP',
        'GameDNS',
        'TIP Front',
        'TIP Conduit',
        'TIP Front CDN',
      });
    });

    test('prototype engines are manual-only (never in Auto)', () {
      final bridge = fakeBridge([]);
      final front = FrontAdapter(bridge);
      final conduit = ConduitAdapter(bridge);
      final frontCdn = FrontCdnAdapter(bridge);
      expect(front.autoEligible, isFalse);
      expect(conduit.autoEligible, isFalse);
      expect(frontCdn.autoEligible, isFalse);
      expect(front.engineId, 'tip_front');
      expect(conduit.engineId, 'tip_conduit');
      expect(frontCdn.engineId, 'tip_front_cdn');
      expect(frontCdn.deliverableCountries, contains('US'));
      // Same egress region promise as PoW; lock outside is rejected
      // up front by the orchestrator prefilter.
      expect(front.deliverableCountries, contains('US'));
      expect(conduit.deliverableCountries, contains('US'));
      // Every pre-existing engine stays Auto-eligible.
      for (final a in buildAdapters(bridge: bridge)) {
        if (a.name == 'TIP Front' ||
            a.name == 'TIP Conduit' ||
            a.name == 'TIP Front CDN') continue;
        expect(a.autoEligible, isTrue, reason: a.name);
      }
    });

    // Device 2026-12-19 hang: cancelling while a prototype engine is
    // connecting must complete the phase at once and fire native
    // stop (which sets the handler cancel flag, ending the retry
    // loop) instead of waiting out the 90/120/180s budget.
    test('prototype start cancel fires native stop immediately',
        () async {
      for (final make in <NativeEngineAdapter Function(NativeBridge)>[
        FrontAdapter.new,
        ConduitAdapter.new,
        FrontCdnAdapter.new,
      ]) {
        final calls = <String>[];
        final bridge = NativeBridge(invoker: (method, args) async {
          calls.add(method);
          if (method == 'start') {
            await Future<void>.delayed(const Duration(seconds: 30));
          }
          return null;
        });
        final adapter = make(bridge);
        final token = CancelToken();
        adapter.cancelToken = token;
        final future = adapter.start(
            const ScanResult(checked: 1, total: 1, accepted: 1));
        await Future<void>.delayed(const Duration(milliseconds: 20));
        token.cancel();
        await expectLater(
          future.timeout(const Duration(seconds: 2)),
          throwsA(isA<EngineException>()
              .having((e) => e.code, 'code', EngineErrorCode.cancelled)),
        );
        expect(calls, contains('stop'), reason: adapter.name);
      }
    });
  });
}
