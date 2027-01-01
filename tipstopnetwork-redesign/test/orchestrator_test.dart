import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/engine_contract.dart';
import 'package:tipstopnetwork/core/native_bridge.dart';
import 'package:tipstopnetwork/core/country_ping_cache.dart';
import 'package:tipstopnetwork/core/orchestrator.dart';

class Fake extends EngineAdapter {
  Fake(this.name, this.country,
      {this.networkDecided = false,
      this.proofs,
      this.group,
      this.deliverable,
      this.tracker,
      this.autoEligible = true,
      this.ping = 42,
      this.tunPing,
      this.cancelOnStart = false,
      this.tunProofFails = false,
      this.retryMismatch = false,
      this.probePings,
      this.speed,
      this.tunPings,
      this.speeds,
      this.exitFollowsLock = false,
      this.speedThrows = false,
      this.startDelay = const Duration(milliseconds: 30),
      this.probeFailures = 0,
      this.retrySelected});
  @override
  final String name;
  final String? country;
  final bool networkDecided;
  final List<ExitProof>? proofs;
  final String? group;
  final Set<String>? deliverable;
  final List<String>? tracker;
  @override
  final bool autoEligible;
  final int ping;
  final int? tunPing;
  final bool cancelOnStart;
  final bool tunProofFails;
  final bool retryMismatch;
  final List<int>? probePings;
  final double? speed;
  final Map<String, int>? tunPings;
  final Map<String, double>? speeds;
  final bool exitFollowsLock;
  final bool speedThrows;
  final Duration startDelay;
  int probeFailures;
  final String? retrySelected;
  bool _retryUsed = false;
  final List<String?> startedSelected = [];
  String? lastLock;
  bool tun = false;
  bool stopped = false;

  @override
  bool get networkDecidedExit => networkDecided;
  @override
  bool get exitRetryOnMismatch => retryMismatch;
  @override
  int get exitProofAttempts => retryMismatch ? 6 : 3;
  @override
  String? get resourceGroup => group;
  @override
  Set<String>? get deliverableCountries => deliverable;

  @override
  Future<ScanResult> scan({String? lock}) async {
    lastLock = lock;
    return const ScanResult(
        checked: 48, total: 48, accepted: 15, selected: 'peer');
  }

  @override
  Future<void> start(ScanResult scan) async {
    startedSelected.add(scan.selected);
    tracker?.add('start:$name');
    if (cancelOnStart) {
      throw const EngineException(
          EngineErrorCode.cancelled, "phase 'start' cancelled");
    }
    await Future<void>.delayed(startDelay);
    tracker?.add('started:$name');
  }

  @override
  Future<int> probeTraffic() async {
    if (probeFailures > 0) {
      probeFailures--;
      throw const EngineException(
          EngineErrorCode.timeout, 'probeTraffic timed out');
    }
    return probePings?.isNotEmpty == true ? probePings!.removeAt(0) : ping;
  }

  @override
  ScanResult? retryScanAfterProbeFailure() {
    if (_retryUsed || retrySelected == null) return null;
    _retryUsed = true;
    return ScanResult(
        checked: 1, total: 1, accepted: 1, selected: retrySelected);
  }

  @override
  Future<ExitProof> proveExit() async => proofs?.isNotEmpty == true
      ? proofs!.removeAt(0)
      : ExitProof(
          ip: '203.0.113.7',
          country: exitFollowsLock ? (lastLock ?? country) : country);

  @override
  Future<void> startTun() async => tun = true;

  @override
  Future<int> probeThroughTun() async {
    tracker?.add('tunProof:$name');
    if (tunProofFails) {
      throw StateError('domain CONNECT dead inside TUN');
    }
    return tunPings?[lastLock] ?? tunPing ?? ping;
  }

  @override
  Future<double?> probeSpeed() async {
    tracker?.add('speed:$name:$lastLock');
    if (speedThrows) throw StateError('speed probe dead');
    return speeds?[lastLock] ?? speed;
  }

  @override
  Future<void> stop() async => stopped = true;
}

void main() {
  test('Direct IR exit rejected, Tor US wins', () async {
    final direct = Fake('uac_direct', 'IR', networkDecided: true);
    final tor = Fake('tor_webtunnel', 'US');
    final r = await Orchestrator([direct, tor]).connect(lock: 'US');
    expect(r.connected, isTrue);
    expect(r.engine, 'tor_webtunnel');
    expect(r.exitCountry, 'US');
  });

  test('prototype (autoEligible=false) never races in Auto, manual works',
      () async {
    final proto = Fake('ManualOnly', 'US', autoEligible: false, ping: 1);
    final tor = Fake('tor_webtunnel', 'US', ping: 900);
    final auto = await Orchestrator([proto, tor]).connect(lock: 'US');
    expect(auto.connected, isTrue);
    expect(auto.engine, 'tor_webtunnel');
    expect(proto.tun, isFalse);

    final proto2 = Fake('ManualOnly2', 'US', autoEligible: false);
    final manual = await Orchestrator([proto2])
        .connect(lock: 'US', manualEngine: 'ManualOnly2');
    expect(manual.connected, isTrue);
    expect(manual.engine, 'ManualOnly2');
    expect(proto2.tun, isTrue);
  });

  test('Auto: winner failing post-TUN proof falls back to backup',
      () async {
    // 2026-12-18 device: PoW won Auto US, Tor was cancelled, no app
    // opened. Now the winner must prove domain traffic inside the
    // TUN path first; on failure the backup (Tor) takes over and
    // was never cancelled before that proof.
    final tracker = <String>[];
    final pow = Fake('tip_pow', 'US',
        ping: 100, tunProofFails: true, tracker: tracker);
    final tor = Fake('tor_webtunnel', 'US', ping: 900, tracker: tracker);
    final r = await Orchestrator([pow, tor]).connect(lock: 'US');
    expect(r.connected, isTrue);
    expect(r.engine, 'tor_webtunnel');
    expect(pow.stopped, isTrue);
    expect(tor.tun, isTrue);
    expect(
        r.steps.any((s) =>
            s.engine == 'tip_pow' &&
            s.detail.contains('post-TUN proof failed')),
        isFalse); // failure steps live in failures, winner steps clean
    expect(tracker, contains('tunProof:tip_pow'));
    expect(tracker, contains('tunProof:tor_webtunnel'));
  });

  test('manual: post-TUN proof failure is never connected', () async {
    final pow = Fake('tip_pow', 'US', tunProofFails: true);
    final r = await Orchestrator([pow])
        .connect(lock: 'US', manualEngine: 'tip_pow');
    expect(r.connected, isFalse);
    expect(pow.stopped, isTrue);
  });

  test('T1 unknown never satisfies a lock', () async {
    final tor = Fake('tor_webtunnel', null,
        proofs: List.filled(
            3, const ExitProof(ip: '204.8.96.70', country: 'T1'),
            growable: true));
    final r = await Orchestrator([tor]).connect(lock: 'US');
    expect(r.connected, isFalse);
    expect(r.reason, contains('unverifiable'));
    expect(tor.tun, isFalse);
  });

  test('Tor wrong-country proof retries fresh circuits for any lock',
      () async {
    // Device 2026-12-21 04:16: HK lock, first Tor circuit exited US
    // and was rejected with no retry. Fresh circuits must retry
    // until the locked country is proven (Armin: every location).
    final tor = Fake('tor_webtunnel', 'HK',
        retryMismatch: true,
        proofs: [
          const ExitProof(ip: '203.0.113.1', country: 'US'),
          const ExitProof(ip: '203.0.113.2', country: 'US'),
          const ExitProof(ip: '203.0.113.3', country: 'HK'),
        ]);
    final r = await Orchestrator([tor]).connect(lock: 'HK');
    expect(r.connected, isTrue);
    expect(r.exitCountry, 'HK');
    expect(
        r.steps.any((s) => s.detail.contains('exit US != HK')), isTrue);
  });

  test('Tor mismatch rejected honestly after bounded circuits', () async {
    final tor = Fake('tor_webtunnel', 'HK',
        retryMismatch: true,
        proofs: List.filled(
            6, const ExitProof(ip: '203.0.113.1', country: 'US'),
            growable: true));
    final r = await Orchestrator([tor]).connect(lock: 'HK');
    expect(r.connected, isFalse);
    expect(r.reason, contains('mismatch'));
    expect(tor.tun, isFalse);
  });

  test('Auto quietly skips unconfigured/unwired engines', () async {
    final panel = _Unconfigured('Geph');
    final direct = Fake('EngineA', 'GB');
    final steps = <ConnectionStep>[];
    final r = await Orchestrator([panel, direct], onStep: steps.add).connect();
    expect(r.connected, isTrue);
    final skip = steps.lastWhere((s) => s.engine == 'Geph');
    expect(skip.state, StepState.skipped);
    expect(skip.detail, 'not configured');
  });

  test('live steps emit queued/testing before done', () async {
    final steps = <ConnectionStep>[];
    final r = await Orchestrator([Fake('EngineA', 'GB')],
            onStep: steps.add)
        .connect();
    expect(r.connected, isTrue);
    expect(steps.any((s) => s.state == StepState.queued), isTrue);
    expect(
        steps.any((s) =>
            s.phase == StepPhase.scan && s.state == StepState.testing),
        isTrue);
    expect(
        steps.any((s) =>
            s.phase == StepPhase.connected && s.state == StepState.done),
        isTrue);
  });

  test('manual unwired engine skips honestly, no scary raw error', () async {
    final r = await Orchestrator([_Unconfigured('EngineB')])
        .connect(manualEngine: 'EngineB');
    expect(r.connected, isFalse);
    expect(r.reason, 'EngineB: not configured');
    expect(r.reason, isNot(contains('EngineException')));
    expect(r.steps.last.state, StepState.skipped);
    expect(r.steps.last.detail, 'not configured');
  });

  test('manual timeout reason is short FA/EN, raw stays in steps',
      () async {
    final r = await Orchestrator([_TimingOut('TIP PoW')])
        .connect(manualEngine: 'TIP PoW');
    expect(r.connected, isFalse);
    expect(r.reason, 'TIP PoW: Connection timed out; try again');
    expect(friendlyEngineError(r.error!, fa: true),
        'مهلت اتصال تمام شد؛ دوباره تلاش کن');
    expect(
        r.steps.any((s) => s.detail.contains('timed out after 150s')),
        isTrue);
  });

  test('shared-resource group runs sequentially, foreign lock skips Direct',
      () async {
    final tracker = <String>[];
    final direct = Fake('EngineA', 'IR',
        networkDecided: true,
        group: 'warp-outer',
        deliverable: const {'IR'},
        tracker: tracker);
    final pow = Fake('TIP PoW', 'US', group: 'warp-outer', tracker: tracker);
    final steps = <ConnectionStep>[];
    final r = await Orchestrator([pow, direct], onStep: steps.add)
        .connect(lock: 'US');
    expect(r.reason, 'connected');
    expect(r.connected, isTrue);
    expect(r.engine, 'TIP PoW');
    // Direct never started under a US lock; it was skipped up slow.
    expect(tracker, ['start:TIP PoW', 'started:TIP PoW', 'tunProof:TIP PoW', 'speed:TIP PoW:US']);
    expect(
        steps.any((s) =>
            s.engine == 'EngineA' &&
            s.state == StepState.skipped &&
            s.detail == 'cannot deliver US'),
        isTrue);
  });

  test('same group without lock: first engine first, second only after failure',
      () async {
    final tracker = <String>[];
    final direct = Fake('EngineA', 'IR',
        networkDecided: true, group: 'warp-outer', tracker: tracker);
    final pow = Fake('TIP PoW', 'US', group: 'warp-outer', tracker: tracker);
    final r = await Orchestrator([pow, direct]).connect(lock: 'IR');
    expect(r.connected, isTrue);
    expect(r.engine, 'EngineA');
    expect(tracker, ['start:EngineA', 'started:EngineA', 'tunProof:EngineA', 'speed:EngineA:IR']);
  });

  test('Auto: slow Tor 5973ms does not beat PoW 1456ms in window',
      () async {
    // Device 2026-12-18, US lock: Tor proved ping=5973ms, PoW manual
    // proved ping=1456ms (~17s total). Scaled-down timings, same pings.
    final tor = Fake('Tor+WebTunnel', 'US',
        ping: 5973, startDelay: const Duration(milliseconds: 10));
    final pow = Fake('TIP PoW', 'US',
        ping: 1456, startDelay: const Duration(milliseconds: 120));
    final r = await Orchestrator([tor, pow],
            raceWindow: const Duration(seconds: 2))
        .connect(lock: 'US');
    expect(r.connected, isTrue);
    expect(r.engine, 'TIP PoW');
    expect(r.pingMs, 1456);
    expect(r.exitCountry, 'US');
    expect(pow.tun, isTrue);
    expect(tor.tun, isFalse, reason: 'loser must never raise TUN');
    expect(tor.stopped, isTrue);
  });

  test('Auto: slow Tor wins when window closes with nothing faster',
      () async {
    final tor = Fake('Tor+WebTunnel', 'US',
        ping: 5973, startDelay: const Duration(milliseconds: 10));
    final pow = Fake('TIP PoW', 'US',
        ping: 1456, startDelay: const Duration(seconds: 5));
    final sw = Stopwatch()..start();
    final r = await Orchestrator([tor, pow],
            raceWindow: const Duration(milliseconds: 200),
            raceWindowMid: const Duration(milliseconds: 200))
        .connect(lock: 'US');
    expect(sw.elapsed, lessThan(const Duration(seconds: 2)),
        reason: 'Auto must not wait forever');
    expect(r.engine, 'Tor+WebTunnel');
    expect(tor.tun, isTrue);
    expect(pow.tun, isFalse);
  });

  test('Auto: fast proof wins immediately, no window wait', () async {
    final pow = Fake('TIP PoW', 'US',
        ping: 1456, startDelay: const Duration(milliseconds: 10));
    final tor = Fake('Tor+WebTunnel', 'US',
        ping: 5973, startDelay: const Duration(seconds: 5));
    final sw = Stopwatch()..start();
    final r = await Orchestrator([tor, pow]).connect(lock: 'US');
    expect(sw.elapsed, lessThan(const Duration(seconds: 2)));
    expect(r.engine, 'TIP PoW');
  });

  test('scan counts clamp: 96/48 can never display', () {
    final scan = ScanResult.clamped(checked: 96, total: 48, accepted: 96);
    expect(scan.checked, 48);
    expect(scan.accepted, 48);
    final bridge = NativeBridge(
        invoker: (method, args) async =>
            {'checked': 96, 'total': 48, 'accepted': 60, 'selected': 'x'});
    expect(bridge.parseScan(
        {'checked': 96, 'total': 48, 'accepted': 60}, 'tip_pow').checked, 48);
  });

  test('bridge dedupe keeps last fingerprint', () {
    final out = dedupeBridges([
      '192.0.2.82:443:AAA:webtunnel',
      '192.0.2.82:443:CCC:webtunnel',
    ]);
    expect(out, ['192.0.2.82:443:CCC:webtunnel']);
  });

  // Device 2026-12-19: long-budget connecting trapped the UI
  // for the whole budget — no disconnect, no engine switch. Cancel
  // must return immediately, stop the engine, and free the way for
  // the next connect.
  test('cancel mid-connect returns at once, stops engine, no TUN',
      () async {
    final slow = Fake('ManualOnly', 'US',
        autoEligible: false, startDelay: const Duration(seconds: 30));
    final token = CancelToken();
    final future = Orchestrator([slow]).connect(
        manualEngine: 'ManualOnly', cancelToken: token);
    await Future<void>.delayed(const Duration(milliseconds: 50));
    token.cancel();
    final r = await future.timeout(const Duration(seconds: 2));
    expect(r.connected, isFalse);
    expect(r.reason, 'cancelled');
    expect(slow.stopped, isTrue);
    expect(slow.tun, isFalse);
  });

  test('after cancel, next engine connects (switch mid-connect)',
      () async {
    final slow = Fake('ManualOnly', 'US',
        autoEligible: false, startDelay: const Duration(seconds: 30));
    final other = Fake('ManualOnly2', 'US', autoEligible: false);
    final orch = Orchestrator([slow, other]);
    final token = CancelToken();
    final first = orch.connect(manualEngine: 'ManualOnly', cancelToken: token);
    await Future<void>.delayed(const Duration(milliseconds: 50));
    token.cancel();
    final r1 = await first.timeout(const Duration(seconds: 2));
    expect(r1.reason, 'cancelled');
    final r2 = await orch
        .connect(manualEngine: 'ManualOnly2', cancelToken: CancelToken())
        .timeout(const Duration(seconds: 2));
    expect(r2.connected, isTrue);
    expect(r2.engine, 'ManualOnly2');
    expect(other.tun, isTrue);
  });

  test('cancel during Auto race stops every racer', () async {
    final a = Fake('TIP PoW', 'US',
        startDelay: const Duration(seconds: 30));
    final b = Fake('Geph', 'NL', startDelay: const Duration(seconds: 30));
    final token = CancelToken();
    final future = Orchestrator([a, b]).connect(cancelToken: token);
    await Future<void>.delayed(const Duration(milliseconds: 50));
    token.cancel();
    final r = await future.timeout(const Duration(seconds: 2));
    expect(r.connected, isFalse);
    expect(r.reason, 'cancelled');
    expect(a.stopped, isTrue);
    expect(b.stopped, isTrue);
    expect(a.tun, isFalse);
    expect(b.tun, isFalse);
  });
  qualityRaceContracts();
}

class _TimingOut extends EngineAdapter {
  _TimingOut(this.name);
  @override
  final String name;
  @override
  Future<ScanResult> scan({String? lock}) async =>
      const ScanResult(checked: 1, total: 1, accepted: 1, selected: 'x');
  @override
  Future<void> start(ScanResult scan) async => throw const EngineException(
      EngineErrorCode.timeout, 'start for tip_pow timed out after 150s');
  @override
  Future<int> probeTraffic() async => 1;
  @override
  Future<ExitProof> proveExit() async => const ExitProof();
  @override
  Future<void> startTun() async {}
  @override
  Future<void> stop() async {}
}

class _Unconfigured extends EngineAdapter {
  _Unconfigured(this.name);
  @override
  final String name;
  @override
  Future<ScanResult> scan({String? lock}) async =>
      throw const EngineException(
          EngineErrorCode.invalidConfig, 'panel URL not configured');
  @override
  Future<void> start(ScanResult scan) async {}
  @override
  Future<int> probeTraffic() async => 1;
  @override
  Future<ExitProof> proveExit() async => const ExitProof();
  @override
  Future<void> startTun() async {}
  @override
  Future<void> stop() async {}
}

void qualityRaceContracts() {
  test('Auto DE 22:36: fast Tor proof does not cancel healthy PoW',
      () async {
    // Device 2026-12-20: Tor proved ~14s, window was 0s, PoW
    // (manual ping=621ms) was cancelled. Scaled timings, same
    // pings: Tor ping is even fast here, quality must still win.
    final tor = Fake('Tor+WebTunnel', 'DE',
        ping: 800, startDelay: const Duration(milliseconds: 10));
    final pow = Fake('TIP PoW', 'DE',
        ping: 621, startDelay: const Duration(milliseconds: 150));
    final r = await Orchestrator([tor, pow],
            raceWindow: const Duration(seconds: 2))
        .connect(lock: 'DE');
    expect(r.connected, isTrue);
    expect(r.engine, 'TIP PoW');
    expect(tor.tun, isFalse);
    expect(tor.stopped, isTrue);
  });

  test('Auto quality: Tor lower ping still loses on throughput class',
      () async {
    final tor = Fake('Tor+WebTunnel', 'DE',
        ping: 300, startDelay: const Duration(milliseconds: 10));
    final pow = Fake('TIP PoW', 'DE',
        ping: 900, startDelay: const Duration(milliseconds: 120));
    final r = await Orchestrator([tor, pow],
            raceWindow: const Duration(seconds: 2))
        .connect(lock: 'DE');
    expect(r.engine, 'TIP PoW',
        reason: 'score Tor 300x4=1200 > PoW 900x1=900');
  });

  test('3.0.39: default quality window is 12s/8s, not 40s/20s', () {
    final o = Orchestrator(const []);
    expect(o.raceWindow, const Duration(seconds: 12));
    expect(o.raceWindowMid, const Duration(seconds: 8));
    // Ready Tor at the 3.0.38 log's 1406ms ping: bounded 12s.
    expect(
        o.windowFor('Tor+WebTunnel', 1406, fasterClassPending: true),
        const Duration(seconds: 12));
    expect(
        o.windowFor('Tor+WebTunnel', 2780, fasterClassPending: true),
        const Duration(seconds: 8));
  });

  test('3.0.39: displayed ping is post-TUN proof ping (Auto+manual)',
      () async {
    // 3.0.38 log: pre-TUN 788 shown, TUN proof measured 954.
    final pow = Fake('TIP PoW', 'US', ping: 788, tunPing: 954);
    final auto = await Orchestrator([pow]).connect(lock: 'US');
    expect(auto.connected, isTrue);
    expect(auto.pingMs, 954);
    final pow2 = Fake('TIP PoW', 'US', ping: 788, tunPing: 954);
    final manual = await Orchestrator([pow2])
        .connect(lock: 'US', manualEngine: 'TIP PoW');
    expect(manual.connected, isTrue);
    expect(manual.pingMs, 954);
  });

  test('3.0.39: cancelled engine is one skipped step, never rejected',
      () async {
    final tor = Fake('Tor+WebTunnel', 'US', cancelOnStart: true);
    final pow = Fake('TIP PoW', 'US', ping: 700);
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([tor, pow], onStep: seen.add)
        .connect(lock: 'US');
    expect(r.connected, isTrue);
    final torSteps = seen.where((s) => s.engine == 'Tor+WebTunnel');
    expect(
        torSteps.any((s) => s.state == StepState.rejected), isFalse);
    expect(
        torSteps
            .where((s) =>
                s.state == StepState.skipped &&
                s.detail.contains('cancelled'))
            .length,
        1);
  });

  test('Auto quality window closes early when PoW fails', () async {
    final tor = Fake('Tor+WebTunnel', 'DE',
        ping: 800, startDelay: const Duration(milliseconds: 10));
    final pow = Fake('TIP PoW', 'FR',
        ping: 621, startDelay: const Duration(milliseconds: 60));
    final sw = Stopwatch()..start();
    final r = await Orchestrator([tor, pow],
            raceWindow: const Duration(seconds: 30))
        .connect(lock: 'DE');
    expect(r.engine, 'Tor+WebTunnel');
    expect(sw.elapsed, lessThan(const Duration(seconds: 5)),
        reason: 'never hold the user for a dead racer');
  });

  test('3.0.42: Auto no-lock is normal, IR direct can win', () async {
    final direct = Fake('TIP Direct', 'IR',
        ping: 1, deliverable: const {'IR'}, networkDecided: true);
    final pow = Fake('TIP PoW', 'GB',
        ping: 564,
        deliverable: const {'US', 'DE', 'NL', 'GB', 'FR', 'CA', 'JP', 'SG'});
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([direct, pow], onStep: seen.add).connect();
    expect(r.connected, isTrue);
    expect(r.exitCountry, 'IR');
    expect(seen.any((s) => s.detail.contains('best-country')), isFalse);
  });

  test('3.0.42: BEST lock is best-country foreign, direct excluded',
      () async {
    final direct = Fake('TIP Direct', 'IR',
        ping: 1, deliverable: const {'IR'}, networkDecided: true);
    final game = Fake('GameDNS', 'IR', ping: 2, deliverable: const {});
    final pow = Fake('TIP PoW', 'NL',
        ping: 564,
        exitFollowsLock: true,
        deliverable: const {'US', 'DE', 'NL', 'GB', 'FR', 'CA', 'JP', 'SG'});
    final seen = <ConnectionStep>[];
    final cache = CountryPingCache();
    final r = await Orchestrator([direct, game, pow],
            countryPings: cache, onStep: seen.add)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.engine, 'TIP PoW');
    expect(r.exitCountry, 'NL');
    expect(direct.tun, isFalse);
    expect(game.tun, isFalse);
    expect(
        seen.any((s) => s.detail.contains('best-country: target NL')),
        isTrue);
    expect(
        seen.any((s) => s.detail.contains('direct/IR excluded')), isTrue);
    // Measured ping is cached for the next connect.
    expect(cache.best(
        deliverable: const {'GB', 'FR', 'DE', 'NL'},
        score: Orchestrator.countryScore)?.country, 'NL');
  });

  test('3.0.50: GameDNS IR proof never wins the Auto race', () async {
    final game = Fake('GameDNS', 'IR', ping: 880, deliverable: const {});
    final pow = Fake('TIP PoW', 'NL',
        ping: 738,
        startDelay: const Duration(milliseconds: 30),
        deliverable: const {'NL', 'DE', 'US'});
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([game, pow], onStep: seen.add).connect();
    expect(r.connected, isTrue);
    expect(r.engine, 'TIP PoW');
    expect(game.tun, isFalse);
    expect(seen.any((s) => s.detail.contains('not a VPN winner')), isTrue);
  });

  test('3.0.41: NL post-TUN degradation switches to proven Geph',
      () async {
    final pow = Fake('TIP PoW', 'NL',
        ping: 739, tunPing: 1420, probePings: [739, 739],
        startDelay: const Duration(milliseconds: 60));
    final geph = Fake('Geph', 'NL',
        ping: 779, tunPing: 779, probePings: [779, 779],
        startDelay: const Duration(milliseconds: 10));
    final r = await Orchestrator([pow, geph]).connect(lock: 'NL');
    expect(r.connected, isTrue);
    expect(r.engine, 'Geph');
    expect(r.pingMs, 779);
    expect(pow.stopped, isTrue);
  });

  test('3.0.41: close-race re-probe stops a lucky sample winning',
      () async {
    final pow = Fake('TIP PoW', 'NL',
        ping: 739, tunPing: 739, probePings: [739, 1500],
        startDelay: const Duration(milliseconds: 60));
    final geph = Fake('Geph', 'NL',
        ping: 779, tunPing: 779, probePings: [779, 779],
        startDelay: const Duration(milliseconds: 10));
    final r = await Orchestrator([pow, geph]).connect(lock: 'NL');
    expect(r.connected, isTrue);
    expect(r.engine, 'Geph');
    expect(pow.tun, isFalse);
  });

  CountryPingCache bestCache(Map<String, int> pings,
      {Map<String, double> speeds = const {}}) {
    final c = CountryPingCache();
    pings.forEach((country, ping) => c.record(
        country: country,
        engine: 'TIP PoW',
        pingMs: ping,
        speedMbps: speeds[country]));
    return c;
  }

  const poolPings = {
    'GB': 628, 'FR': 729, 'DE': 843, 'NL': 1060,
    'US': 900, 'PL': 950, 'LT': 980, 'CA': 1000,
  };
  const powDeliverable = {'US', 'DE', 'NL', 'GB', 'FR', 'CA', 'JP', 'SG'};

  test('3.0.43: BEST bad post-TUN ping switches country once', () async {
    // Device 2026-12-23 19:08: GB cached 628, real 1989, Telegram dead.
    final cache = bestCache(poolPings);
    final pow = Fake('TIP PoW', 'GB',
        ping: 1059,
        deliverable: powDeliverable,
        exitFollowsLock: true,
        tunPings: const {'GB': 1989, 'FR': 700},
        speeds: const {'GB': 20, 'FR': 20});
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([pow], countryPings: cache, onStep: seen.add)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.exitCountry, 'FR');
    expect(r.pingMs, 700);
    expect(seen.any((s) => s.detail.contains('switching once')), isTrue);
    // Degraded GB recorded latest, so it cannot win next time.
    expect(
        cache.best(
            deliverable: const {'GB'},
            score: Orchestrator.countryScore)?.pingMs,
        1989);
  });

  test('3.0.44: BEST slow speed switches to clearly better measured country',
      () async {
    final cache = bestCache(poolPings, speeds: const {'FR': 25});
    final pow = Fake('TIP PoW', 'GB',
        ping: 600,
        deliverable: powDeliverable,
        exitFollowsLock: true,
        tunPings: const {'GB': 600, 'FR': 700},
        speeds: const {'GB': 1.0, 'FR': 25});
    final r = await Orchestrator([pow], countryPings: cache)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.exitCountry, 'FR');
    expect(r.speedMbps, 25);
  });

  test('3.0.43: BEST switches at most once, second country is final',
      () async {
    final cache = bestCache(poolPings);
    final pow = Fake('TIP PoW', 'GB',
        ping: 900,
        deliverable: powDeliverable,
        exitFollowsLock: true,
        tunPings: const {'GB': 1989, 'FR': 1900},
        speeds: const {'GB': 20, 'FR': 20});
    final r = await Orchestrator([pow], countryPings: cache)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.exitCountry, 'FR');
    expect(r.pingMs, 1900);
  });

  test('3.0.50: manual lock never switches, speed sample taken',
      () async {
    final tracker = <String>[];
    final pow = Fake('TIP PoW', 'GB',
        ping: 1059, tunPing: 1989, speed: 1, tracker: tracker);
    final r = await Orchestrator([pow])
        .connect(lock: 'GB', manualEngine: 'TIP PoW');
    expect(r.connected, isTrue);
    expect(r.exitCountry, 'GB');
    expect(r.pingMs, 1989);
    expect(tracker.any((t) => t.startsWith('speed:')), isTrue);
  });

  test('3.0.43: plain Auto no-lock never switches or probes speed',
      () async {
    final tracker = <String>[];
    final pow = Fake('TIP PoW', 'GB',
        ping: 1059, tunPing: 1989, speed: 1, tracker: tracker);
    final r = await Orchestrator([pow]).connect();
    expect(r.connected, isTrue);
    expect(r.pingMs, 1989);
    expect(tracker.any((t) => t.startsWith('speed:')), isFalse);
  });

  test('3.0.44: BEST explores US after Europe is measured', () async {
    // All measured countries mediocre (>800ms): distant US
    // exploration still runs (3.0.45 good-cache law).
    final cache = bestCache({'NL': 1060, 'DE': 843, 'PL': 950, 'GB': 828, 'FR': 829, 'LT': 980});
    final pow = Fake('TIP PoW', 'US',
        ping: 800,
        deliverable: powDeliverable,
        exitFollowsLock: true,
        tunPings: const {'US': 817},
        speeds: const {'US': 30});
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([pow], countryPings: cache, onStep: seen.add)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.exitCountry, 'US');
    expect(seen.any((s) => s.detail.contains('target US')), isTrue);
  });

  test('3.0.44: BEST explores PL via Geph early, PoW honestly skipped', () async {
    final cache = bestCache({'NL': 1060, 'DE': 843});
    final pow = Fake('TIP PoW', 'GB',
        ping: 600, deliverable: powDeliverable, exitFollowsLock: true);
    final geph = Fake('Geph', 'PL',
        ping: 700,
        exitFollowsLock: true,
        tunPings: const {'PL': 750},
        speeds: const {'PL': 15});
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([pow, geph],
            countryPings: cache, onStep: seen.add)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.engine, 'Geph');
    expect(r.exitCountry, 'PL');
    expect(
        seen.any((s) =>
            s.engine == 'TIP PoW' && s.detail.contains('cannot deliver PL')),
        isTrue);
  });

  test('3.0.43: failed speed probe never rejects a healthy BEST winner',
      () async {
    final cache = bestCache(poolPings);
    final pow = Fake('TIP PoW', 'GB',
        ping: 600,
        deliverable: powDeliverable,
        exitFollowsLock: true,
        tunPings: const {'GB': 650},
        speedThrows: true);
    final r = await Orchestrator([pow], countryPings: cache)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.exitCountry, 'GB');
    expect(r.speedMbps, isNull);
  });

  test('3.0.44: usable slow BEST winner is kept, not torn down', () async {
    // Device 2026-12-25: GB 623ms/2.0Mbps was killed by the hard
    // 3Mbps gate and the re-race landed on worse FR. Only
    // unexplored countries remain here, so no clear alternative.
    expect(
        Orchestrator.bestShouldSwitch(
            pingMs: 623,
            speedMbps: 2.0,
            currentScore: 1557,
            alternativeScore: null),
        isFalse);
    expect(
        Orchestrator.bestShouldSwitch(
            pingMs: 623,
            speedMbps: 2.0,
            currentScore: 1557,
            alternativeScore: 700),
        isTrue);
    expect(
        Orchestrator.bestShouldSwitch(
            pingMs: 1989,
            speedMbps: 20,
            currentScore: 1989,
            alternativeScore: null),
        isTrue);
    expect(
        Orchestrator.bestShouldSwitch(
            pingMs: 600,
            speedMbps: 0.5,
            currentScore: 2000,
            alternativeScore: null),
        isTrue);
    expect(
        Orchestrator.bestShouldSwitch(
            pingMs: 600,
            speedMbps: null,
            currentScore: 600,
            alternativeScore: 100),
        isFalse);
  });

  test('3.0.44: BEST keeps GB at 2Mbps when alternative not clearly better',
      () async {
    final cache = bestCache(poolPings);
    final pow = Fake('TIP PoW', 'GB',
        ping: 600,
        deliverable: powDeliverable,
        exitFollowsLock: true,
        tunPings: const {'GB': 623, 'FR': 781},
        speeds: const {'GB': 2.0, 'FR': 2.4});
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([pow], countryPings: cache, onStep: seen.add)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.exitCountry, 'GB');
    expect(r.speedMbps, 2.0);
    expect(seen.any((s) => s.detail.contains('keeping usable GB')), isTrue);
    expect(seen.any((s) => s.detail.contains('switching once')), isFalse);
  });

  test('3.0.44: Geph preflight skips GB before scan in BEST', () async {
    final cache = bestCache(poolPings);
    final tracker = <String>[];
    final pow = Fake('TIP PoW', 'GB',
        ping: 600,
        deliverable: powDeliverable,
        exitFollowsLock: true,
        tunPings: const {'GB': 623},
        speeds: const {'GB': 20});
    final geph = Fake('Geph', 'GB',
        ping: 500, exitFollowsLock: true, tracker: tracker);
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([pow, geph],
            countryPings: cache, onStep: seen.add)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.engine, 'TIP PoW');
    expect(geph.lastLock, isNull);
    expect(tracker.any((t) => t.contains('Geph')), isFalse);
    expect(
        seen.any((s) =>
            s.engine == 'Geph' && s.detail.contains('geph preflight')),
        isTrue);
  });

  test('3.0.45: Geph 660ms beats PoW 991ms and slow Tor (device CA log)',
      () async {
    // Device 2026-12-26 CA race: Geph proved 660ms (re-probe
    // 842ms), Tor 2384ms, PoW 991ms; old Geph factor 1.6 scored
    // Geph 1056 and PoW won. Clearly better ping must win now.
    expect(Orchestrator.qualityScore('Geph', 660),
        lessThan(Orchestrator.qualityScore('TIP PoW', 991)));
    expect(Orchestrator.qualityScore('Geph', 842),
        lessThan(Orchestrator.qualityScore('TIP PoW', 991)));
    // Close ping still prefers the faster class (stable law).
    expect(Orchestrator.qualityScore('TIP PoW', 950),
        lessThan(Orchestrator.qualityScore('Geph', 900)));
    final geph = Fake('Geph', 'CA',
        ping: 842,
        probePings: [660],
        exitFollowsLock: true,
        startDelay: const Duration(milliseconds: 10));
    final tor = Fake('Tor+WebTunnel', 'CA',
        ping: 2384,
        exitFollowsLock: true,
        startDelay: const Duration(milliseconds: 60));
    final pow = Fake('TIP PoW', 'CA',
        ping: 991,
        exitFollowsLock: true,
        startDelay: const Duration(milliseconds: 120));
    final r = await Orchestrator([geph, tor, pow]).connect(lock: 'CA');
    expect(r.connected, isTrue);
    expect(r.engine, 'Geph');
    expect(r.exitCountry, 'CA');
    expect(pow.tun, isFalse);
    expect(tor.tun, isFalse);
  });

  test('3.0.45: quality window shortens for acceptable Geph only', () {
    final o = Orchestrator(const []);
    // Ready Geph at the device log's 660ms: 4s, not 8s.
    expect(o.windowFor('Geph', 660, fasterClassPending: true),
        const Duration(seconds: 4));
    // Slow Geph still leaves PoW the full mid window.
    expect(o.windowFor('Geph', 1500, fasterClassPending: true),
        const Duration(seconds: 8));
    // Tor law unchanged: fast Tor 12s, slow Tor 8s, so a healthy
    // PoW is never cancelled by a first Tor proof.
    expect(o.windowFor('Tor+WebTunnel', 300, fasterClassPending: true),
        const Duration(seconds: 12));
    expect(o.windowFor('Tor+WebTunnel', 2384, fasterClassPending: true),
        const Duration(seconds: 8));
    expect(o.windowFor('Geph', 660, fasterClassPending: false),
        Duration.zero);
  });

  test('3.0.46: BEST complete failure tries next country once (NL log)',
      () async {
    // Device 2026-12-26: BEST targeted cached NL, every engine
    // died in traffic, no second country was tried and the
    // excellent cache locked onto dead NL.
    final cache = CountryPingCache();
    cache.record(country: 'NL', engine: 'Geph', pingMs: 305, speedMbps: 3.4);
    final geph = Fake('Geph', 'NL',
        ping: 500, exitFollowsLock: true, probeFailures: 99,
        startDelay: const Duration(milliseconds: 5));
    final pow = Fake('TIP PoW', 'NL',
        ping: 600, exitFollowsLock: true,
        startDelay: const Duration(milliseconds: 5));
    // PoW proves only on the second country: fail NL probe via
    // a one-shot failure, then succeed.
    pow.probeFailures = 1;
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([geph, pow],
            countryPings: cache, onStep: seen.add)
        .connect(lock: 'BEST');
    expect(r.connected, isTrue);
    expect(r.exitCountry, isNot('NL'));
    expect(
        seen.any((s) => s.detail.contains('race failed completely')),
        isTrue);
    // NL demoted in cache so it cannot lock BEST again.
    final nl = cache.best(
        deliverable: {'NL'}, score: Orchestrator.countryScore);
    expect(nl!.pingMs, greaterThan(1200));
  });

  test('3.0.46: Geph alternate exit retry after probe failure', () async {
    final geph = Fake('Geph', 'NL',
        ping: 500, exitFollowsLock: true, probeFailures: 1,
        retrySelected: 'LT|Siauliai',
        startDelay: const Duration(milliseconds: 5));
    final r = await Orchestrator([geph]).connect(lock: 'NL');
    expect(r.connected, isTrue);
    expect(geph.startedSelected, contains('LT|Siauliai'));
  });

  test('3.0.46: Auto race sets 12s probe and race mode, manual does not',
      () async {
    final a = Fake('Geph', 'NL', ping: 300, exitFollowsLock: true);
    await Orchestrator([a]).connect(lock: 'NL');
    expect(a.raceMode, isTrue);
    expect(a.probeTrafficTimeout, const Duration(seconds: 12));
    final m = Fake('Geph', 'NL', ping: 300, exitFollowsLock: true);
    await Orchestrator([m]).connect(lock: 'NL', manualEngine: 'Geph');
    expect(m.raceMode, isFalse);
    expect(m.probeTrafficTimeout, isNull);
  });

  test('3.0.50: slow PoW proof opens window, fast Xray wins (US log)',
      () async {
    final o = Orchestrator(const []);
    expect(o.windowFor('TIP PoW', 1231, fasterClassPending: true),
        const Duration(seconds: 4));
    expect(o.windowFor('TIP PoW', 570, fasterClassPending: true),
        Duration.zero);
    final pow = Fake('TIP PoW', 'US',
        ping: 1231, exitFollowsLock: true,
        startDelay: const Duration(milliseconds: 5));
    final xray = Fake('Xray', 'US',
        ping: 210, exitFollowsLock: true,
        startDelay: const Duration(milliseconds: 60));
    final r = await Orchestrator([pow, xray]).connect(lock: 'US');
    expect(r.connected, isTrue);
    expect(r.engine, 'Xray');
    expect(r.pingMs, 210);
  });

  test('3.0.50: speed sample under country lock and manual (US log)',
      () async {
    final pow = Fake('TIP PoW', 'US',
        ping: 1115, speed: 3.6, exitFollowsLock: true);
    final seen = <ConnectionStep>[];
    final r = await Orchestrator([pow], onStep: seen.add)
        .connect(lock: 'US');
    expect(r.connected, isTrue);
    expect(r.speedMbps, 3.6);
    expect(seen.any((s) => s.detail.contains('speed US 3.6Mbps')), isTrue);
    final manual = Fake('TIP PoW', 'US',
        ping: 1115, speed: 3.6, exitFollowsLock: true);
    final seen2 = <ConnectionStep>[];
    final r2 = await Orchestrator([manual], onStep: seen2.add)
        .connect(lock: 'US', manualEngine: 'TIP PoW');
    expect(r2.connected, isTrue);
    expect(r2.speedMbps, 3.6);
    expect(seen2.any((s) => s.detail.contains('speed US 3.6Mbps')), isTrue);
  });
}
