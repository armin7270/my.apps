import 'dart:async';

import 'adapters.dart';
import 'country_ping_cache.dart';
import 'engine_contract.dart';
import 'native_bridge.dart';

/// Remembered healthy connection, keyed by network fingerprint + lock.
/// Used for instant reconnect and to pre-reject a network-decided engine
/// whose exit on this network is already known not to match the lock.
class ConnectionMemory {
  final Map<String, Map<String, String?>> _entries = {};

  String _key(String networkFp, String? lock) => '$networkFp|${lock ?? ''}';

  Map<String, String?>? lookup(String networkFp, String? lock) =>
      _entries[_key(networkFp, lock)];

  void store(String networkFp, String? lock,
      {required String engine, String? exitCountry, String? exitIp}) {
    _entries[_key(networkFp, lock)] = {
      'engine': engine,
      'exitCountry': exitCountry,
      'exitIp': exitIp,
    };
  }
}

class Orchestrator {
  Orchestrator(this.adapters,
      {ConnectionMemory? memory,
      this.maxExitRetries = 2,
      this.onStep,
      this.fastPingMs = 800,
      this.raceWindow = const Duration(seconds: 12),
      this.raceWindowMid = const Duration(seconds: 8),
      CountryPingCache? countryPings})
      : memory = memory ?? ConnectionMemory(),
        countryPings = countryPings ?? CountryPingCache();

  final List<EngineAdapter> adapters;
  final ConnectionMemory memory;
  final CountryPingCache countryPings;
  final int maxExitRetries;
  final void Function(ConnectionStep step)? onStep;

  /// Auto race quality law (device 2026-12-20 22:36, DE lock, no
  /// Kill Switch): Tor proved in ~14s with a fast ping and won
  /// instantly (window 0s), cancelling a healthy PoW that manual
  /// test showed at ping=621ms with far better throughput. First
  /// to prove is NOT best: Tor throughput is inherently a fraction
  /// of PoW/Geph whatever its ping says. So the winner is the
  /// lowest QUALITY SCORE (ping x throughput-class factor: PoW 1,
  /// Geph 1.15, Tor 4) among engines proven inside a bounded
  /// window, and a Tor/Geph first proof always opens that window
  /// while a faster-class engine is still racing — even on a fast
  /// Tor ping. A fast PoW proof (ping <= [fastPingMs]) still wins
  /// at once: no pointless waiting. The window never extends, and
  /// it closes early when the faster engines fail, so the user is
  /// never held for a dead racer. TUN is deferred until the
  /// winner is chosen; no loser ever raises the TUN.
  ///
  /// Window size (3.0.38 device log): Tor was proven with a
  /// 1406ms ping and then held for the old 40s window while PoW
  /// raced; the user cancelled by hand. 12s (8s mid) still gives
  /// a healthy PoW — outer leg ~3.5s + Psiphon ~4s on that log —
  /// a real chance to prove, without parking a ready Tor.
  final int fastPingMs;
  final Duration raceWindow;
  final Duration raceWindowMid;

  static double classFactor(String engine) {
    final e = engine.toLowerCase();
    if (e.contains('tor')) return 4.0;
    if (e.contains('gamedns')) return 3.0; // DNS-only, no exit change
    // 3.0.45: Geph is a single tunnel and measured 3.7Mbps on
    // device, in the same band as PoW's 3.3Mbps; the old 1.6
    // factor made Geph 660ms (score 1056) lose to PoW 991ms
    // (device CA 2026-12-26). 1.15 keeps a small class edge for
    // PoW on close pings, but a clearly better proven ping wins.
    if (e.contains('geph')) return 1.15;
    return 1.0; // Xray/PoW/Direct/Clean IP: full-throughput class
  }

  static double qualityScore(String engine, int? pingMs) =>
      (pingMs ?? 1 << 30) * classFactor(engine);

  /// Best-ping country selection score: ping x throughput class x
  /// real-speed factor. A fast measured download improves the
  /// score, a slow one worsens it hard, unknown speed is neutral
  /// (factor 1.0, like ~8Mbps). Ping alone picked GB at a cached
  /// 628ms while real speed was unusable (device 2026-12-23).
  static double countryScore(CountryPing e) {
    final mbps = e.speedMbps;
    final speedFactor =
        mbps == null ? 1.0 : (10 / (mbps + 2)).clamp(0.6, 3.5).toDouble();
    return qualityScore(e.engine, e.pingMs) * speedFactor;
  }

  /// Best-ping switch thresholds (3.0.44): only a truly unusable
  /// winner is torn down for one country switch — post-TUN ping
  /// above [bestMaxPingMs] (Telegram dead at 1989ms), dead
  /// throughput below [bestDeadMbps], or speed below
  /// [bestMinMbps] when a cached alternative is expected to be
  /// clearly better. Device 2026-12-25: GB proved usable at
  /// 623ms/2.0Mbps, the old hard 3Mbps gate killed it and the
  /// full re-race landed on worse FR 781ms/2.4Mbps after 50s.
  /// A usable-but-slow winner is now kept, recorded degraded,
  /// and exploration/scoring picks a better country next connect.
  static const bestMaxPingMs = 1200;
  static const bestMinMbps = 3.0;
  static const bestDeadMbps = 1.0;

  /// Pure BEST switch decision, unit-tested. [alternativeScore]
  /// is the best cached ping+speed score of another pool country
  /// (null = only unexplored countries remain, no clear winner).
  static bool bestShouldSwitch({
    required int? pingMs,
    required double? speedMbps,
    required double currentScore,
    required double? alternativeScore,
  }) {
    if ((pingMs ?? 0) > bestMaxPingMs) return true;
    if (speedMbps == null) return false;
    if (speedMbps < bestDeadMbps) return true;
    if (speedMbps >= bestMinMbps) return false;
    // Usable but slow: switch only for a clearly better expected
    // alternative, never for an unexplored guess.
    return alternativeScore != null &&
        alternativeScore <= currentScore * 0.6;
  }

  /// Bounded wait for a better engine after the first proof.
  Duration windowFor(String engine, int? pingMs,
      {required bool fasterClassPending}) {
    if (!fasterClassPending) return Duration.zero;
    final factor = classFactor(engine);
    if (factor >= 4.0) {
      // Slow Tor (ping >2s, device US 2780ms) gets only the mid
      // window; even a fast Tor is capped at raceWindow (12s).
      return (pingMs != null && pingMs > 2000)
          ? raceWindowMid
          : raceWindow;
    }
    if (factor > 1.0) {
      // Geph first: PoW may beat it, but a Geph already proven
      // with an acceptable ping is not parked for the full mid
      // window (device CA 2026-12-26: Geph ready at 660ms sat
      // 8s while Tor proved 2384ms and PoW 991ms). 4s still
      // gives a healthy PoW its chance; a slow Geph keeps 8s.
      return (pingMs != null && pingMs <= 800)
          ? const Duration(seconds: 4)
          : raceWindowMid;
    }
    // PoW/Xray first (3.0.48, US log 2026-12-30): a slow proof
    // (PoW 1231ms) used to win instantly under the old 2500ms
    // fast threshold while a same-class Xray could prove far
    // lower. Above fastPingMs a bounded 4s window lets a
    // challenger prove; a fast proof still wins at once.
    if (pingMs != null && pingMs <= fastPingMs) return Duration.zero;
    return const Duration(seconds: 4);
  }

  Duration windowForPing(int? pingMs) =>
      windowFor('Tor+WebTunnel', pingMs, fasterClassPending: true);

  void _emit(List<ConnectionStep> steps, ConnectionStep step) {
    steps.add(step);
    onStep?.call(step);
  }

  Future<EngineResult> _runEngine(
      EngineAdapter a, String? lock, String networkFp,
      {required bool auto,
      bool deferTun = false,
      bool foreignOnly = false,
      bool Function()? isCancelled}) async {
    final steps = <ConnectionStep>[];
    void st(StepPhase phase, StepState state,
            {String detail = '', int? pingMs}) =>
        _emit(steps,
            ConnectionStep(a.name, phase, state, detail: detail, pingMs: pingMs));

    // Country-lock prefilter: reject up front, visibly, before starting.
    final deliverable = a.deliverableCountries;
    if (lock != null && deliverable != null && !deliverable.contains(lock)) {
      st(StepPhase.scan, StepState.skipped, detail: 'cannot deliver $lock');
      return EngineResult(
          engine: a.name,
          connected: false,
          reason: 'cannot deliver $lock',
          steps: steps);
    }
    if (lock != null && a.networkDecidedExit) {
      final remembered = memory.lookup(networkFp, lock);
      if (remembered?['engine'] == a.name &&
          remembered?['exitCountry'] != lock) {
        // Known on this network: exit is not the locked country. The scan
        // still runs visibly (hard rule) but the engine never starts/TUNs
        // serially while lock-capable engines wait.
        final scan = await a.scan(lock: lock);
        st(StepPhase.scan, StepState.done,
            detail: '${scan.safeChecked}/${scan.total} accepted=${scan.safeAccepted}');
        st(StepPhase.exit, StepState.rejected,
            detail: 'remembered exit ${remembered?['exitCountry']} != $lock');
        return EngineResult(
            engine: a.name,
            connected: false,
            reason: 'remembered exit mismatch',
            steps: steps);
      }
    }

    var phase = StepPhase.scan;
    final phaseWatch = Stopwatch()..start();
    try {
      st(StepPhase.scan, StepState.testing);
      final scan = await a.scan(lock: lock);
      st(StepPhase.scan, StepState.done,
          detail:
              '${scan.safeChecked}/${scan.total} accepted=${scan.safeAccepted} selected=${scan.selected} elapsedMs=${phaseWatch.elapsedMilliseconds}');
      if (scan.safeAccepted == 0) {
        // Honest scan fact wins (Geph Free: no US exit, available
        // countries listed) — never the raw 'scan found nothing'.
        final detail =
            scan.detail.isNotEmpty ? scan.detail : 'no clean candidate';
        st(StepPhase.start, StepState.skipped, detail: detail);
        return EngineResult(
            engine: a.name,
            connected: false,
            reason: detail,
            steps: steps);
      }
      if (isCancelled?.call() == true) {
        throw const EngineException(
            EngineErrorCode.cancelled, 'cancelled by caller');
      }
      phase = StepPhase.start;
      phaseWatch.reset();
      st(StepPhase.start, StepState.testing);
      await a.start(scan);
      if (isCancelled?.call() == true) {
        throw const EngineException(
            EngineErrorCode.cancelled, 'cancelled by caller');
      }
      st(StepPhase.start, StepState.done,
          detail: 'elapsedMs=${phaseWatch.elapsedMilliseconds}');
      phase = StepPhase.traffic;
      st(StepPhase.traffic, StepState.testing);
      int ping;
      try {
        ping = await a.probeTraffic();
      } catch (e) {
        // One alternate-route retry after a traffic-probe
        // failure (3.0.46, UAC second-chance law): Geph's
        // lightest exit was session-up but traffic-dead on
        // device NL 2026-12-26 and that single attempt was
        // Geph's whole race. Retry once on the next exit from
        // the same scan; a second failure is honest rejection.
        final retry = (auto && isCancelled?.call() != true)
            ? a.retryScanAfterProbeFailure()
            : null;
        if (retry == null) rethrow;
        st(StepPhase.traffic, StepState.rejected,
            detail: 'traffic probe failed ($e); retrying alternate '
                'route ${retry.selected}');
        await a.stop();
        phase = StepPhase.start;
        st(StepPhase.start, StepState.testing,
            detail: 'alternate route ${retry.selected}');
        await a.start(retry);
        st(StepPhase.start, StepState.done,
            detail: 'alternate route started');
        phase = StepPhase.traffic;
        st(StepPhase.traffic, StepState.testing);
        ping = await a.probeTraffic();
      }
      st(StepPhase.traffic, StepState.done,
          detail: 'real traffic verified', pingMs: ping);

      phase = StepPhase.exit;
      st(StepPhase.exit, StepState.testing);
      var proof = const ExitProof();
      // Fresh-circuit retries cover BOTH unverifiable proofs and
      // wrong-country proofs for engines that can rebuild their
      // route (Tor NEWNYM, every lock — device 2026-12-21 04:16 HK
      // proof came back US and was rejected on the first circuit
      // with no retry, while DE only connected because its
      // unverifiable proofs happened to retry). Bounded: after the
      // attempts the mismatch is rejected honestly below.
      final attempts = a.exitProofAttempts > maxExitRetries + 1
          ? a.exitProofAttempts
          : maxExitRetries + 1;
      for (var attempt = 0; attempt < attempts; attempt++) {
        proof = await a.proveExit();
        final mismatch =
            lock != null && proof.verifiable && proof.country != lock;
        if (proof.verifiable && !mismatch) break;
        // No lock: T1/unverifiable country needs no extra circuit
        // (2026-12-22 Tor wasted a rebuild proving nothing needed).
        // Foreign-only Auto is the exception: the exit country
        // must be proven foreign, so T1 rebuilds like a lock.
        if (lock == null && !foreignOnly && !proof.verifiable) break;
        if (mismatch && !a.exitRetryOnMismatch) break;
        if (attempt + 1 >= attempts) break;
        st(StepPhase.exit, StepState.testing,
            detail: mismatch
                ? 'exit ${proof.country} != $lock (attempt ${attempt + 1}), new circuit'
                : 'exit country unverifiable (attempt ${attempt + 1}), new circuit');
      }
      if (foreignOnly &&
          (!proof.verifiable || proof.country == 'IR')) {
        st(StepPhase.exit, StepState.rejected,
            detail: 'foreign exit not proven (${proof.country})');
        await a.stop();
        return EngineResult(
            engine: a.name,
            connected: false,
            reason: 'foreign exit not proven',
            steps: steps);
      }
      if (lock != null) {
        if (!proof.verifiable) {
          st(StepPhase.exit, StepState.rejected,
              detail: 'exit country unverifiable');
          await a.stop();
          return EngineResult(
              engine: a.name,
              connected: false,
              reason: 'exit unverifiable',
              steps: steps);
        }
        if (proof.country != lock) {
          st(StepPhase.exit, StepState.rejected,
              detail: 'exit ${proof.country} != $lock');
          memory.store(networkFp, lock,
              engine: a.name, exitCountry: proof.country, exitIp: proof.ip);
          await a.stop();
          return EngineResult(
              engine: a.name,
              connected: false,
              reason: 'exit country mismatch',
              steps: steps);
        }
      }
      st(StepPhase.exit, StepState.done, detail: '${proof.ip} ${proof.country}');
      if (isCancelled?.call() == true) {
        st(StepPhase.tun, StepState.skipped, detail: 'cancelled');
        await a.stop();
        return EngineResult(
            engine: a.name,
            connected: false,
            reason: 'cancelled',
            exitIp: proof.ip,
            exitCountry: proof.country,
            pingMs: ping,
            steps: steps);
      }
      if (deferTun) {
        // Proven (real traffic + exit country) but TUN waits for the
        // Auto race verdict: lowest proven ping wins.
        st(StepPhase.tun, StepState.queued,
            detail: 'proven ping=${ping}ms; awaiting race verdict',
            pingMs: ping);
        return EngineResult(
            engine: a.name,
            connected: true,
            reason: 'proven',
            exitIp: proof.ip,
            exitCountry: proof.country,
            pingMs: ping,
            steps: steps);
      }
      phase = StepPhase.tun;
      st(StepPhase.tun, StepState.testing);
      await a.startTun();
      // Post-TUN domain proof BEFORE connected (manual too): the
      // IP-literal probe never exercised DNS/domain CONNECT.
      final tunPing = await a.probeThroughTun();
      st(StepPhase.tun, StepState.done,
          detail: 'post-TUN domain proof ok ping=${tunPing}ms '
              '(pre-TUN ping=${ping}ms)',
          pingMs: tunPing);
      st(StepPhase.connected, StepState.done,
          detail: 'via ${a.name}', pingMs: tunPing);
      memory.store(networkFp, lock,
          engine: a.name, exitCountry: proof.country, exitIp: proof.ip);
      countryPings.record(
          country: proof.country, engine: a.name, pingMs: tunPing);
      return EngineResult(
          engine: a.name,
          connected: true,
          reason: 'connected',
          exitIp: proof.ip,
          exitCountry: proof.country,
          // Displayed ping is the post-TUN proof latency, never
          // the pre-TUN probe (3.0.38 showed 788 while the TUN
          // proof measured 954).
          pingMs: tunPing,
          steps: steps);
    } catch (e) {
      // A cancelled phase is a normal race outcome however it
      // surfaces (user tap, winner TUN up, loser stop). The
      // 3.0.38 log recorded Tor twice: 'skipped — cancelled'
      // plus 'rejected — EngineException(CANCELLED)', and the
      // rejected line then posed as diagnostic last-error.
      if (isCancelled?.call() == true ||
          (e is EngineException &&
              e.code == EngineErrorCode.cancelled)) {
        st(phase, StepState.skipped, detail: 'cancelled');
        try {
          await a.stop();
        } catch (_) {}
        return EngineResult(
            engine: a.name,
            connected: false,
            reason: 'cancelled',
            steps: steps);
      }
      // Engines that simply are not wired/configured yet are an
      // honest quiet skip in Auto AND manual
      // selection — never a scary raw error (Armin, 3.0.20 device test:
      // "the rest all errored").
      final quiet = e is EngineException &&
          (e.code == EngineErrorCode.invalidConfig ||
              e.nativeCode == 'NOT_IMPLEMENTED');
      if (quiet) {
        final reason = e.code == EngineErrorCode.invalidConfig
            ? 'not configured'
            : 'not available yet';
        st(phase, StepState.skipped, detail: reason);
        return EngineResult(
            engine: a.name, connected: false, reason: reason, steps: steps);
      }
      // Raw error stays in the step detail (Activity/log); the result
      // reason the user sees is short and readable, never the raw
      // EngineException text (Armin, 3.0.9).
      st(phase, StepState.rejected, detail: '$e');
      try {
        await a.stop();
      } catch (_) {}
      return EngineResult(
          engine: a.name,
          connected: false,
          reason: friendlyEngineError(e, fa: false),
          error: e,
          steps: steps);
    }
  }

  /// Race engines concurrently; the first fully-verified winner wins and
  /// the rest are stopped. There is no serial fast-path: a network-decided
  /// engine never blocks lock-capable engines while its exit is checked.
  /// The remembered healthy engine is tried first in ordering, but it is
  /// still raced and re-proven, never trusted blind.
  ///
  /// Engines sharing one native resource ([EngineAdapter.resourceGroup],
  /// e.g. two engines on the same native core) are the one
  /// exception: inside a group they run one at a time, because starting
  /// both together starves the shared core (2026-12-17 23:58 log).
  /// Group order: remembered first; under a foreign lock the lock-capable
  /// member first (the other is pre-rejected anyway); otherwise the
  /// direct/fast member first. Different groups still race in parallel.
  /// [cancelToken] is the user's Cancel tap while connecting
  /// (device 2026-12-19: long engine budgets trapped the UI —
  /// no disconnect, no engine switch). Cancelling returns a
  /// 'cancelled' result immediately, stops every pool engine, and
  /// never waits out a 90/120/180s budget or the retry loop. The
  /// token is also bound into native adapters so the in-flight
  /// phase future completes at once and native stop fires.
  Future<EngineResult> connect(
      {String? lock,
      String networkFp = 'default',
      String? manualEngine,
      CancelToken? cancelToken}) async {
    // Best-ping Auto gets ONE automatic country switch inside the
    // same connect: if the winner's real post-TUN ping/speed is
    // unusable, that country is recorded degraded first and the
    // race re-runs once targeting the next pool country. Manual
    // engines, plain Auto and explicit locks never switch.
    if (manualEngine != null || lock != 'BEST') {
      return _connectRace(
          lock: lock,
          networkFp: networkFp,
          manualEngine: manualEngine,
          cancelToken: cancelToken);
    }
    final exclude = <String>{};
    for (var attempt = 0; attempt < 2; attempt++) {
      final r = await _connectRace(
          lock: lock,
          networkFp: networkFp,
          cancelToken: cancelToken,
          excludeCountries: exclude,
          allowBestSwitch: attempt == 0);
      final bad = r.switchCountry;
      if (bad == null) return r;
      exclude.add(bad);
      if (!r.connected && r.reason != 'best-country switch') {
        // Complete race failure (3.0.46, device NL 2026-12-26):
        // every engine died in traffic and BEST had no second
        // country — the excellent cache locked onto dead NL.
        // Demote it in cache and race once more on the next
        // pool country, same one-switch budget as slow winners.
        countryPings.markFailed(country: bad, engine: r.engine);
        if (cancelToken?.isCancelled ?? false) {
          return EngineResult(
              engine: 'auto',
              connected: false,
              reason: 'cancelled',
              steps: r.steps);
        }
        onStep?.call(ConnectionStep('Auto', StepPhase.scan,
            StepState.testing,
            detail: 'best-country: $bad race failed completely; '
                'recorded degraded, trying next pool country once'));
        continue;
      }
      if (cancelToken?.isCancelled ?? false) {
        return EngineResult(
            engine: 'auto',
            connected: false,
            reason: 'cancelled',
            steps: r.steps);
      }
      onStep?.call(ConnectionStep('Auto', StepPhase.scan, StepState.testing,
          detail: 'best-country: $bad too slow '
              '(ping=${r.pingMs}ms speed='
              '${r.speedMbps?.toStringAsFixed(1) ?? 'unknown'}Mbps); '
              'switching once to the next pool country'));
    }
    // Unreachable: the second race never asks for a switch.
    return const EngineResult(
        engine: 'auto', connected: false, reason: 'best-country switch');
  }

  Future<EngineResult> _connectRace(
      {String? lock,
      String networkFp = 'default',
      String? manualEngine,
      CancelToken? cancelToken,
      Set<String> excludeCountries = const {},
      bool allowBestSwitch = false}) async {
    final auto = manualEngine == null;
    // Separate BEST lock = Auto with best-ping country lock
    // (Armin, 2026-12-23), excluding direct/IR exits: TIP
    // Direct, Clean IP and GameDNS never enter this race, and
    // every winner must prove a foreign exit. The pool is fast
    // Europe + US + Geph-free Europe (GB/FR/DE/NL/US/PL/LT);
    // one unmeasured/stale country is explored per connect, then
    // the best ping+speed score wins. An explicit lock
    // (including IR) is always honoured as-is.
    final bestPing = lock == 'BEST';
    final autoForeign = auto && bestPing;
    String? effectiveLock = bestPing ? null : lock;
    var bestDeliverable = const <String>{};
    if (bestPing) {
      bestDeliverable = <String>{
        for (final a in adapters) ...[
          if (a.name == 'TIP PoW') ...?a.deliverableCountries,
          if (a.name == 'Geph') ...CountryPingCache.gephFreeCountries,
        ],
      }.intersection(CountryPingCache.bestPool);
      if (bestDeliverable.isEmpty) {
        bestDeliverable = CountryPingCache.bestPool;
      }
      final target = countryPings.target(
          deliverable: bestDeliverable,
          score: countryScore,
          exclude: excludeCountries);
      effectiveLock = target?.country;
      onStep?.call(ConnectionStep('Auto', StepPhase.scan, StepState.testing,
          detail: target == null
              ? 'best-country: foreign only, no pool country deliverable'
              : 'best-country: target ${target.country}'
                  '${target.exploring ? ' (exploring, one country per connect)' : ' (best cached ping ${target.pingMs}ms speed ${target.speedMbps?.toStringAsFixed(1) ?? 'unknown'}Mbps)'}'
                  '; pool US+fast Europe; direct/IR excluded'));
    }
    final pool = adapters
        .where((a) => manualEngine == null
            ? a.autoEligible
            : a.name == manualEngine)
        .toList();
    for (final a in pool) {
      if (a is NativeEngineAdapter) a.cancelToken = cancelToken;
      // UAC budget law (3.0.46): Auto races are bounded — short
      // traffic probe, capped outer leg — while manual keeps
      // the generous historical budgets.
      a.raceMode = auto;
      a.probeTrafficTimeout =
          auto ? const Duration(seconds: 12) : null;
    }
    if (auto) {
      onStep?.call(ConnectionStep('Auto', StepPhase.scan,
          StepState.testing,
          detail: 'race profile=balanced budgetMs=66000 '
              'probeMs=12000 outerCapMs=45000'));
    }
    final remembered = memory.lookup(networkFp, effectiveLock)?['engine'];
    int rank(EngineAdapter a) {
      if (a.name == remembered) return 0;
      final deliverable = a.deliverableCountries;
      final canDeliver =
          effectiveLock == null || deliverable == null || deliverable.contains(effectiveLock);
      if (!canDeliver) return 3;
      // Foreign lock: only lock-capable engines matter, try them first.
      // No/IR lock: the plain outer engine (Direct) is the fast path.
      if (effectiveLock != null && effectiveLock != 'IR') return a.networkDecidedExit ? 2 : 1;
      return a.networkDecidedExit ? 1 : 2;
    }

    pool.sort((x, y) => rank(x).compareTo(rank(y)));

    for (final a in pool) {
      onStep?.call(ConnectionStep(a.name, StepPhase.scan, StepState.queued));
    }

    // Country-lock prefilter is decided and SHOWN up front for every
    // engine, even one that would never run because a group-mate won
    // first: under a US lock the log must visibly say Direct was
    // skipped (cannot deliver US), not silently absent.
    final prefiltered = <EngineResult>[];
    if (autoForeign) {
      // Direct/IR engines are out by name and by construction
      // (deliverable IR-only or empty), shown visibly.
      pool.removeWhere((a) {
        final d = a.deliverableCountries;
        final direct = const {'TIP Direct', 'Clean IP', 'GameDNS'}
                .contains(a.name) ||
            (d != null && (d.isEmpty || (d.length == 1 && d.contains('IR'))));
        if (!direct) return false;
        onStep?.call(ConnectionStep(a.name, StepPhase.scan, StepState.skipped,
            detail: 'direct/IR excluded from best-country Auto'));
        prefiltered.add(EngineResult(
            engine: a.name,
            connected: false,
            reason: 'direct/IR excluded',
            steps: [
              ConnectionStep(a.name, StepPhase.scan, StepState.skipped,
                  detail: 'direct/IR excluded from best-country Auto')
            ]));
        return true;
      });
    }
    if (autoForeign &&
        effectiveLock != null &&
        !CountryPingCache.gephFreeCountries.contains(effectiveLock)) {
      // Geph preflight (3.0.44): BEST targets are chosen from the
      // free-account pool, so a target outside CA/LT/NL/PL can
      // never be a Geph exit. Skip before scan so first-run
      // account proof-of-work (~26s on device 2026-12-25) is not
      // burned for a country Geph cannot deliver. Manual Geph and
      // explicit locks still scan normally (Plus accounts).
      pool.removeWhere((a) {
        if (a.name != 'Geph') return false;
        final detail = 'geph preflight: no free exit in '
            '$effectiveLock (free: CA,LT,NL,PL); '
            'account proof-of-work not started';
        onStep?.call(ConnectionStep(
            a.name, StepPhase.scan, StepState.skipped, detail: detail));
        prefiltered.add(EngineResult(
            engine: a.name,
            connected: false,
            reason: detail,
            steps: [
              ConnectionStep(a.name, StepPhase.scan, StepState.skipped,
                  detail: detail)
            ]));
        return true;
      });
    }
    if (effectiveLock != null) {
      pool.removeWhere((a) {
        final deliverable = a.deliverableCountries;
        if (deliverable == null || deliverable.contains(effectiveLock)) {
          return false;
        }
        onStep?.call(ConnectionStep(a.name, StepPhase.scan, StepState.skipped,
            detail: 'cannot deliver $effectiveLock'));
        prefiltered.add(EngineResult(
            engine: a.name,
            connected: false,
            reason: 'cannot deliver $effectiveLock',
            steps: [
              ConnectionStep(a.name, StepPhase.scan, StepState.skipped,
                  detail: 'cannot deliver $effectiveLock')
            ]));
        return true;
      });
    }

    // One pending future per resource group (or per ungrouped engine).
    // A group future tries its members sequentially until one proves.
    final groups = <String, List<EngineAdapter>>{};
    for (final a in pool) {
      groups.putIfAbsent(a.resourceGroup ?? a.name, () => []).add(a);
    }
    var raceOver = false;
    bool cancelled() => raceOver || (cancelToken?.isCancelled ?? false);
    Future<EngineResult> runGroup(List<EngineAdapter> members) async {
      final results = <EngineResult>[];
      for (final a in members) {
        if (raceOver || (cancelToken?.isCancelled ?? false)) break;
        final r = await _runEngine(a, effectiveLock, networkFp,
            auto: auto,
            deferTun: auto,
            foreignOnly: autoForeign,
            isCancelled: cancelled);
        if (r.connected) return r;
        results.add(r);
      }
      if (results.length == 1) return results.single;
      if (results.isEmpty) {
        return EngineResult(
            engine: members.map((a) => a.name).join('+'),
            connected: false,
            reason: 'cancelled');
      }
      return EngineResult(
          engine: results.map((r) => r.engine).join('+'),
          connected: false,
          reason: results.map((r) => '${r.engine}: ${r.reason}').join('; '),
          error: results.first.error,
          steps: [for (final r in results) ...r.steps]);
    }

    final raceStartedAt = DateTime.now();
    final failures = <EngineResult>[...prefiltered];
    final proven = <EngineResult>[];
    final pending = <String, Future<EngineResult>>{
      for (final e in groups.entries) e.key: runGroup(e.value),
    };
    DateTime? windowEndsAt;
    while (pending.isNotEmpty) {
      final tagged = <Future<({String name, EngineResult result})?>>[
        for (final e in pending.entries)
          e.value.then<({String name, EngineResult result})?>(
              (r) => (name: e.key, result: r)),
        // User cancel wins the race instantly; a null tag with a
        // cancelled token is the cancel verdict, not a window close.
        if (cancelToken != null)
          cancelToken.whenCancelled
              .then<({String name, EngineResult result})?>((_) => null),
      ];
      ({String name, EngineResult result})? first;
      if (windowEndsAt == null) {
        if (auto && proven.isEmpty) {
          // Overall Auto budget (UAC budget_ms=66000): no proof
          // inside the budget ends the race honestly instead of
          // parking the user in "connecting" past 90s (device
          // NL 2026-12-26). BEST then tries the next country.
          final left = const Duration(seconds: 66) -
              DateTime.now().difference(raceStartedAt);
          if (left <= Duration.zero) break;
          first = await Future.any(tagged)
              .timeout(left, onTimeout: () => null);
          if (first == null && !cancelled()) {
            onStep?.call(ConnectionStep('Auto', StepPhase.scan,
                StepState.rejected,
                detail: 'race budget 66s exhausted with no proven '
                    'engine; ending race'));
            break;
          }
        } else {
          first = await Future.any(tagged);
        }
      } else {
        final left = windowEndsAt.difference(DateTime.now());
        if (left <= Duration.zero) break;
        first = await Future.any(tagged).timeout(left, onTimeout: () => null);
        if (first == null && !cancelled()) break; // window closed
      }
      if (first == null) {
        if (cancelToken?.isCancelled ?? false) {
          raceOver = true;
          for (final a in pool) {
            onStep?.call(ConnectionStep(
                a.name, StepPhase.start, StepState.skipped,
                detail: 'cancelled by user'));
            unawaited(a.stop());
          }
          return EngineResult(
              engine: manualEngine ?? 'auto',
              connected: false,
              reason: 'cancelled',
              steps: [for (final f in failures) ...f.steps]);
        }
        break;
      }
      pending.remove(first.name);
      if (!first.result.connected) {
        failures.add(first.result);
        continue;
      }
      if (!auto) {
        // Manual: _runEngine already raised TUN. Still take the
        // bounded speed sample (3.0.48: manual US log had ping
        // only, no speed to judge the 3.6Mbps ceiling against).
        final provenFirst = first;
        final adapter =
            pool.firstWhere((a) => a.name == provenFirst.result.engine);
        double? speedMbps;
        try {
          speedMbps = await adapter
              .probeSpeed()
              .timeout(const Duration(seconds: 6));
        } catch (_) {
          speedMbps = null;
        }
        final step = ConnectionStep(provenFirst.result.engine, StepPhase.tun,
            StepState.done,
            detail: speedMbps == null
                ? 'speed probe failed (speed unknown)'
                : 'speed ${provenFirst.result.exitCountry} '
                    '${speedMbps.toStringAsFixed(1)}Mbps '
                    '(real download via ${provenFirst.result.engine} SOCKS, '
                    'ping=${provenFirst.result.pingMs}ms)',
            pingMs: provenFirst.result.pingMs);
        onStep?.call(step);
        return EngineResult(
            engine: provenFirst.result.engine,
            connected: true,
            reason: provenFirst.result.reason,
            exitIp: provenFirst.result.exitIp,
            exitCountry: provenFirst.result.exitCountry,
            pingMs: provenFirst.result.pingMs,
            speedMbps: speedMbps,
            steps: [...provenFirst.result.steps, step]);
      }
      // GameDNS never changes the exit country: an IR proof is
      // not a VPN winner (device log 2026-12-30 3.0.48 queued
      // GameDNS exit IR 880ms in the Auto race).
      if (first.result.engine == 'GameDNS' &&
          first.result.exitCountry == 'IR') {
        onStep?.call(ConnectionStep('GameDNS', StepPhase.exit,
            StepState.rejected,
            detail: 'GameDNS exit is IR; not a VPN winner, '
                'removed from the race queue'));
        failures.add(first.result);
        continue;
      }
      proven.add(first.result);
      // No pre-TUN ping enters the country cache: only the
      // winner's post-TUN ping (+ real speed in BEST) is recorded.
      // The 3.0.42 cache stored GB's 628ms pre-TUN sample and
      // targeted it while the in-TUN ping was 1989ms.
      final ping = first.result.pingMs;
      final firstEngine = first.result.engine;
      final pendingNames = [
        for (final e in groups.entries)
          if (pending.containsKey(e.key))
            for (final a in e.value) a.name,
      ];
      // Challenger = any pending engine that could beat the
      // score: faster class, or same/near class (Xray/Geph vs a
      // slow PoW proof, 3.0.48). Tor/GameDNS never challenge.
      final fasterPending = pendingNames.any((n) =>
          n != firstEngine && classFactor(n) < 3.0);
      final window = windowFor(firstEngine, ping,
          fasterClassPending: fasterPending);
      onStep?.call(ConnectionStep(first.result.engine, StepPhase.traffic,
          StepState.done,
          detail:
              'race: proven ping=${ping}ms score=${qualityScore(first.result.engine, ping).round()}${pending.isEmpty || window == Duration.zero ? '' : '; quality window ${window.inSeconds}s for a faster-class engine (pending: ${pendingNames.join(', ')})'}',
          pingMs: ping));
      if (pending.isEmpty || window == Duration.zero) break;
      // First proof opens the bounded quality window; it never
      // extends, even if another engine proves inside it. The
      // window is also capped by total race elapsed: PoW routes
      // dying one by one (TLS timeout / SOCKS probe fail, device
      // 2026-12-21 DE) must not hold a proven Tor for the full
      // window after PoW already had most of a minute to prove.
      final elapsed = DateTime.now().difference(raceStartedAt);
      final cap = const Duration(seconds: 30) - elapsed;
      final effective = cap < window ? cap : window;
      if (effective <= Duration.zero) break;
      windowEndsAt ??= DateTime.now().add(effective);
    }

    // Verdict with post-TUN proof + fallback: candidates are tried
    // in proven-ping order; a candidate only wins after startTun AND
    // the domain proof inside the TUN path pass. Backup engines —
    // proven or still racing — are NOT cancelled until a winner
    // passes that proof (Auto US 2026-12-18: PoW was declared
    // winner, Tor was cancelled, and no app opened anything).
    final byName = {for (final a in pool) a.name: a};
    EngineResult? winner;
    double? winnerSpeedMbps;
    var reprobedTop = false;
    var switchedForDegradation = false;
    EngineAdapter? degradedFallback;
    while (winner == null) {
      proven.sort((x, y) => qualityScore(x.engine, x.pingMs)
          .compareTo(qualityScore(y.engine, y.pingMs)));
      // One bounded second probe of the top two proven engines
      // when their scores are close (device NL 2026-12-23: PoW
      // proved 739ms, won over Geph 779ms, then degraded to
      // 1420ms post-TUN). A single lucky sample must not decide
      // a close race; the conservative max of the two samples
      // re-sorts. 4s cap, failure keeps the first sample, and
      // it never runs when the winner is clear — no heaviness
      // on the normal path.
      if (auto && !reprobedTop && proven.length >= 2) {
        reprobedTop = true;
        final top = proven.take(2).toList();
        final topScore = qualityScore(top[0].engine, top[0].pingMs);
        final secondScore = qualityScore(top[1].engine, top[1].pingMs);
        if (secondScore <= topScore * 2) {
          final samples = await Future.wait([
            for (final c in top)
              () async {
                try {
                  return await byName[c.engine]!
                      .probeTraffic()
                      .timeout(const Duration(seconds: 4));
                } catch (_) {
                  return null;
                }
              }(),
          ]);
          for (var i = 0; i < top.length; i++) {
            final sample = samples[i];
            if (sample == null || sample <= (top[i].pingMs ?? 0)) continue;
            final c = top[i];
            onStep?.call(ConnectionStep(
                c.engine, StepPhase.traffic, StepState.done,
                detail: 'race re-probe ping=${sample}ms '
                    '(first ${c.pingMs}ms); conservative ping used',
                pingMs: sample));
            proven[proven.indexOf(c)] = EngineResult(
                engine: c.engine,
                connected: true,
                reason: c.reason,
                exitIp: c.exitIp,
                exitCountry: c.exitCountry,
                pingMs: sample,
                steps: c.steps);
          }
          proven.sort((x, y) => qualityScore(x.engine, x.pingMs)
              .compareTo(qualityScore(y.engine, y.pingMs)));
        }
      }
      while (proven.isNotEmpty && winner == null) {
        final candidate = proven.removeAt(0);
        final adapter = byName[candidate.engine];
        if (adapter == null) continue;
        final steps = [...candidate.steps];
        void st(StepState state, {String detail = '', int? pingMs}) {
          final step = ConnectionStep(candidate.engine, StepPhase.tun, state,
              detail: detail, pingMs: pingMs ?? candidate.pingMs);
          steps.add(step);
          onStep?.call(step);
        }

        st(StepState.testing,
            detail: 'race winner pre-TUN ping=${candidate.pingMs}ms');
        if (cancelToken?.isCancelled ?? false) {
          st(StepState.skipped, detail: 'cancelled by user');
          raceOver = true;
          for (final a in pool) {
            unawaited(a.stop());
          }
          return EngineResult(
              engine: candidate.engine,
              connected: false,
              reason: 'cancelled',
              steps: steps);
        }
        int? tunPing;
        try {
          await adapter.startTun();
          // Winner TUN is up: slower-class racers (Tor bootstrap
          // to 95% in the 2026-12-23 log) can no longer win and
          // only burn battery; stop them now instead of after
          // the proof. Same/better-class backups stay for the
          // post-TUN fallback law.
          final pendingNames = <String>{
            for (final e in groups.entries)
              if (pending.containsKey(e.key))
                for (final a in e.value) a.name,
          };
          for (final a in pool.where((a) =>
              a.name != candidate.engine &&
              // Already-failed/cancelled engines logged their one
              // skipped step; never log a second cancellation.
              !failures.any((f) => f.engine == a.name) &&
              classFactor(a.name) >= 3.0 &&
              classFactor(a.name) > classFactor(candidate.engine))) {
            if (!pendingNames.contains(a.name)) {
              onStep?.call(ConnectionStep(
                  a.name, StepPhase.start, StepState.skipped,
                  detail: 'cancelled — ${candidate.engine} TUN is up'));
            }
            unawaited(a.stop());
          }
          tunPing = await adapter.probeThroughTun();
          st(StepState.done,
              detail: 'post-TUN domain proof ok ping=${tunPing}ms '
                  '(pre-TUN ping=${candidate.pingMs}ms)',
              pingMs: tunPing);
          // Post-TUN degradation switch, once only (NL log:
          // 739ms pre-TUN -> 1420ms post-TUN while proven Geph
          // sat at 779ms). If the in-TUN quality is now worse
          // than a proven backup's and the drop is real (>1.5x
          // its own pre-TUN ping), tear this TUN down and let
          // the backup win; this engine stays as a re-run
          // fallback if the backup then fails its own proof.
          if (auto &&
              !switchedForDegradation &&
              proven.isNotEmpty &&
              candidate.pingMs != null &&
              tunPing > candidate.pingMs! * 1.5 &&
              qualityScore(candidate.engine, tunPing) >
                  qualityScore(proven.first.engine, proven.first.pingMs) *
                      1.1) {
            switchedForDegradation = true;
            degradedFallback = adapter;
            st(StepState.rejected,
                detail: 'post-TUN ping degraded ${candidate.pingMs}ms'
                    '->${tunPing}ms; switching to proven backup '
                    '${proven.first.engine} ${proven.first.pingMs}ms',
                pingMs: tunPing);
            countryPings.record(
                country: candidate.exitCountry,
                engine: candidate.engine,
                pingMs: tunPing,
                clearSpeed: autoForeign);
            await adapter.stop();
            continue;
          }
        } catch (e) {
          // Winner failed inside the TUN: honest rejection, tear it
          // down, and fall back to the next proven/racing backup —
          // never declare connected, never kill the backup first.
          st(StepState.rejected, detail: 'post-TUN proof failed: $e');
          failures.add(EngineResult(
              engine: candidate.engine,
              connected: false,
              reason: friendlyEngineError(e, fa: false),
              error: e,
              steps: steps));
          await adapter.stop();
          continue;
        }
        // Connected is declared as soon as TUN + post-TUN domain
        // proof pass (3.0.44): the BEST speed sample no longer
        // holds the announcement hostage for ~5s. The probe still
        // runs right after, bounded and shorter, only to score
        // this country and decide a clearly-better switch.
        final connectedStep = ConnectionStep(
            candidate.engine, StepPhase.connected, StepState.done,
            detail: 'via ${candidate.engine} '
                'exit=${candidate.exitCountry} ping=${tunPing}ms',
            pingMs: tunPing);
        steps.add(connectedStep);
        onStep?.call(connectedStep);
        double? speedMbps;
        // 3.0.48: speed sample also under an explicit country
        // lock (US log had no speed at all), not only BEST.
        if (autoForeign || effectiveLock != null) {
          try {
            speedMbps = await adapter
                .probeSpeed()
                .timeout(const Duration(seconds: 6));
          } catch (e) {
            if ((cancelToken?.isCancelled ?? false) ||
                (e is EngineException &&
                    e.code == EngineErrorCode.cancelled)) {
              st(StepState.skipped, detail: 'cancelled by user');
              raceOver = true;
              for (final a in pool) {
                unawaited(a.stop());
              }
              return EngineResult(
                  engine: candidate.engine,
                  connected: false,
                  reason: 'cancelled',
                  steps: steps);
            }
            speedMbps = null;
            st(StepState.done,
                detail: 'speed probe failed for '
                    '${candidate.exitCountry} (speed unknown): $e',
                pingMs: tunPing);
          }
          if (speedMbps != null) {
            st(StepState.done,
                detail: 'speed ${candidate.exitCountry} '
                    '${speedMbps.toStringAsFixed(1)}Mbps '
                    '(real download via ${candidate.engine} SOCKS, '
                    'ping=${tunPing}ms)',
                pingMs: tunPing);
          }
        }
        winnerSpeedMbps = speedMbps;
        memory.store(networkFp, effectiveLock,
            engine: candidate.engine,
            exitCountry: candidate.exitCountry,
            exitIp: candidate.exitIp);
        // Latest real measurement always replaces the cache
        // entry: post-TUN ping + measured speed (BEST), so a
        // degraded country stops winning on an old good sample.
        countryPings.record(
            country: candidate.exitCountry,
            engine: candidate.engine,
            pingMs: tunPing,
            speedMbps: speedMbps,
            clearSpeed: autoForeign);
        winner = EngineResult(
            engine: candidate.engine,
            connected: true,
            reason: 'connected',
            exitIp: candidate.exitIp,
            exitCountry: candidate.exitCountry,
            // One displayed ping: the post-TUN proof latency.
            pingMs: tunPing,
            speedMbps: speedMbps,
            steps: steps);
      }
      if (winner != null) break;
      if (pending.isEmpty) {
        // Backup failed after a degradation switch: re-run the
        // degraded-but-working engine once rather than fail a
        // connect that had already proven traffic.
        final fallback = degradedFallback;
        if (fallback == null) break;
        degradedFallback = null;
        final r = await _runEngine(fallback, effectiveLock, networkFp,
            auto: auto,
            deferTun: true,
            foreignOnly: autoForeign,
            isCancelled: cancelled);
        if (!r.connected) break;
        proven.add(r);
        continue;
      }
      // No proven candidate survived the TUN proof, but backups are
      // still racing: wait for the next one instead of giving up.
      final tagged = <Future<({String name, EngineResult result})?>>[
        for (final e in pending.entries)
          e.value.then<({String name, EngineResult result})?>(
              (r) => (name: e.key, result: r)),
        if (cancelToken != null)
          cancelToken.whenCancelled
              .then<({String name, EngineResult result})?>((_) => null),
      ];
      final first = await Future.any(tagged);
      if (first == null) {
        raceOver = true;
        for (final a in pool) {
          unawaited(a.stop());
        }
        return EngineResult(
            engine: 'auto',
            connected: false,
            reason: 'cancelled',
            steps: [for (final f in failures) ...f.steps]);
      }
      pending.remove(first.name);
      if (first.result.connected) {
        proven.add(first.result);
      } else {
        failures.add(first.result);
      }
    }
    raceOver = true;
    // Losers (proven or still racing) stop; cancelled flag is already
    // set so a late phase can never raise TUN behind the winner.
    for (final a in pool.where((a) => a.name != winner?.engine)) {
      unawaited(a.stop());
    }
    if (winner != null) {
      // Best-ping quality gate (once per connect, 3.0.44): only
      // an unusable winner (ping > 1200ms, dead speed, or slow
      // speed with a clearly better cached alternative) is torn
      // down for one switch. A usable winner is kept even below
      // 3Mbps; it was already recorded degraded above, so the
      // next connect explores/scores away from it instead of
      // paying a full re-race now for a guess.
      final badCountry = winner.exitCountry;
      final alternative = badCountry == null
          ? null
          : countryPings.best(
              deliverable: bestDeliverable,
              score: countryScore,
              exclude: {...excludeCountries, badCountry});
      final tooSlow = autoForeign &&
          allowBestSwitch &&
          badCountry != null &&
          bestShouldSwitch(
            pingMs: winner.pingMs,
            speedMbps: winnerSpeedMbps,
            currentScore: countryScore(CountryPing(
                country: badCountry,
                engine: winner.engine,
                pingMs: winner.pingMs ?? 1 << 30,
                atMs: 0,
                speedMbps: winnerSpeedMbps)),
            // Unknown alternative speed is not a clear win: the
            // neutral factor made unexplored FR look better than
            // measured GB on device and the re-race was worse.
            alternativeScore: (alternative == null ||
                    alternative.speedMbps == null)
                ? null
                : countryScore(alternative),
          );
      if (tooSlow &&
          countryPings.target(
                  deliverable: bestDeliverable,
                  score: countryScore,
                  exclude: {...excludeCountries, badCountry}) !=
              null) {
        onStep?.call(ConnectionStep(
            winner.engine, StepPhase.tun, StepState.rejected,
            detail: 'best-country: $badCountry rejected '
                'ping=${winner.pingMs}ms speed='
                '${winnerSpeedMbps?.toStringAsFixed(1) ?? 'unknown'}Mbps '
                '(unusable or clearly better alternative '
                '${alternative?.country ?? 'none'}); '
                'recorded degraded, switching country once',
            pingMs: winner.pingMs));
        final adapter = byName[winner.engine];
        if (adapter != null) await adapter.stop();
        return EngineResult(
            engine: winner.engine,
            connected: false,
            reason: 'best-country switch',
            exitIp: winner.exitIp,
            exitCountry: badCountry,
            pingMs: winner.pingMs,
            speedMbps: winnerSpeedMbps,
            switchCountry: badCountry,
            steps: winner.steps);
      }
      if (autoForeign &&
          winnerSpeedMbps != null &&
          winnerSpeedMbps < bestMinMbps) {
        onStep?.call(ConnectionStep(
            winner.engine, StepPhase.connected, StepState.done,
            detail: 'best-country: keeping usable ${winner.exitCountry} '
                'ping=${winner.pingMs}ms '
                'speed=${winnerSpeedMbps.toStringAsFixed(1)}Mbps '
                '(below ${bestMinMbps}Mbps but no clearly better '
                'alternative; recorded for next-connect scoring)',
            pingMs: winner.pingMs));
      }
      return winner;
    }
    return EngineResult(
        engine: 'auto',
        connected: false,
        reason: failures.map((f) => '${f.engine}: ${f.reason}').join('; '),
        error: failures.isEmpty ? null : failures.first.error,
        // BEST complete-failure fallback signal (3.0.46): the
        // targeted country is excluded and demoted, then the
        // next pool country races once. Never on user cancel.
        switchCountry: (autoForeign &&
                allowBestSwitch &&
                effectiveLock != null &&
                !(cancelToken?.isCancelled ?? false))
            ? effectiveLock
            : null,
        steps: [for (final f in failures) ...f.steps]);
  }
}
