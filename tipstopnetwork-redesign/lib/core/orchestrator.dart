import 'dart:async';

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
      {ConnectionMemory? memory, this.maxExitRetries = 2, this.onStep})
      : memory = memory ?? ConnectionMemory();

  final List<EngineAdapter> adapters;
  final ConnectionMemory memory;
  final int maxExitRetries;
  final void Function(ConnectionStep step)? onStep;

  void _emit(List<ConnectionStep> steps, ConnectionStep step) {
    steps.add(step);
    onStep?.call(step);
  }

  Future<EngineResult> _runEngine(
      EngineAdapter a, String? lock, String networkFp,
      {required bool auto}) async {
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
            detail: '${scan.checked}/${scan.total} accepted=${scan.accepted}');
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
              '${scan.checked}/${scan.total} accepted=${scan.accepted} selected=${scan.selected} elapsedMs=${phaseWatch.elapsedMilliseconds}');
      if (scan.accepted == 0) {
        st(StepPhase.start, StepState.rejected, detail: 'no clean candidate');
        return EngineResult(
            engine: a.name,
            connected: false,
            reason: 'scan found nothing',
            steps: steps);
      }
      phase = StepPhase.start;
      phaseWatch.reset();
      st(StepPhase.start, StepState.testing);
      await a.start(scan);
      st(StepPhase.start, StepState.done,
          detail: 'elapsedMs=${phaseWatch.elapsedMilliseconds}');
      phase = StepPhase.traffic;
      st(StepPhase.traffic, StepState.testing);
      final ping = await a.probeTraffic();
      st(StepPhase.traffic, StepState.done,
          detail: 'real traffic verified', pingMs: ping);

      phase = StepPhase.exit;
      st(StepPhase.exit, StepState.testing);
      var proof = const ExitProof();
      for (var attempt = 0; attempt <= maxExitRetries; attempt++) {
        proof = await a.proveExit();
        if (proof.verifiable) break;
        st(StepPhase.exit, StepState.testing,
            detail:
                'exit country unverifiable (attempt ${attempt + 1}), new circuit');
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
      phase = StepPhase.tun;
      st(StepPhase.tun, StepState.testing);
      await a.startTun();
      st(StepPhase.tun, StepState.done);
      st(StepPhase.connected, StepState.done, detail: 'via ${a.name}');
      memory.store(networkFp, lock,
          engine: a.name, exitCountry: proof.country, exitIp: proof.ip);
      return EngineResult(
          engine: a.name,
          connected: true,
          reason: 'connected',
          exitIp: proof.ip,
          exitCountry: proof.country,
          steps: steps);
    } catch (e) {
      // Auto must not confront the user with a wall of errors for engines
      // that simply are not wired/configured yet: quiet skip with a short
      // reason in the log. Manual selection keeps the full honest error.
      final quiet = auto &&
          e is EngineException &&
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
  /// e.g. TIP Direct + TIP PoW on the same WARP outer core) are the one
  /// exception: inside a group they run one at a time, because starting
  /// both together starves the shared core (2026-12-17 23:58 log).
  /// Group order: remembered first; under a foreign lock the lock-capable
  /// member first (the other is pre-rejected anyway); otherwise the
  /// direct/fast member first. Different groups still race in parallel.
  Future<EngineResult> connect(
      {String? lock, String networkFp = 'default', String? manualEngine}) async {
    final pool = adapters
        .where((a) => manualEngine == null || a.name == manualEngine)
        .toList();
    final remembered = memory.lookup(networkFp, lock)?['engine'];
    int rank(EngineAdapter a) {
      if (a.name == remembered) return 0;
      final deliverable = a.deliverableCountries;
      final canDeliver =
          lock == null || deliverable == null || deliverable.contains(lock);
      if (!canDeliver) return 3;
      // Foreign lock: only lock-capable engines matter, try them first.
      // No/IR lock: the plain outer engine (Direct) is the fast path.
      if (lock != null && lock != 'IR') return a.networkDecidedExit ? 2 : 1;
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
    if (lock != null) {
      pool.removeWhere((a) {
        final deliverable = a.deliverableCountries;
        if (deliverable == null || deliverable.contains(lock)) return false;
        onStep?.call(ConnectionStep(a.name, StepPhase.scan, StepState.skipped,
            detail: 'cannot deliver $lock'));
        prefiltered.add(EngineResult(
            engine: a.name,
            connected: false,
            reason: 'cannot deliver $lock',
            steps: [
              ConnectionStep(a.name, StepPhase.scan, StepState.skipped,
                  detail: 'cannot deliver $lock')
            ]));
        return true;
      });
    }

    // One pending future per resource group (or per ungrouped engine).
    // A group future tries its members sequentially until one connects.
    final groups = <String, List<EngineAdapter>>{};
    for (final a in pool) {
      groups.putIfAbsent(a.resourceGroup ?? a.name, () => []).add(a);
    }
    Future<EngineResult> runGroup(List<EngineAdapter> members) async {
      final results = <EngineResult>[];
      for (final a in members) {
        final r =
            await _runEngine(a, lock, networkFp, auto: manualEngine == null);
        if (r.connected) return r;
        results.add(r);
      }
      if (results.length == 1) return results.single;
      return EngineResult(
          engine: results.map((r) => r.engine).join('+'),
          connected: false,
          reason: results.map((r) => '${r.engine}: ${r.reason}').join('; '),
          error: results.first.error,
          steps: [for (final r in results) ...r.steps]);
    }

    final failures = <EngineResult>[...prefiltered];
    final pending = <String, Future<EngineResult>>{
      for (final e in groups.entries) e.key: runGroup(e.value),
    };
    while (pending.isNotEmpty) {
      final tagged = pending.entries
          .map((e) async => (name: e.key, result: await e.value));
      final first = await Future.any(tagged);
      pending.remove(first.name);
      if (first.result.connected) {
        for (final a in pool.where((a) => a.name != first.result.engine)) {
          unawaited(a.stop());
        }
        return first.result;
      }
      failures.add(first.result);
    }
    return EngineResult(
        engine: 'auto',
        connected: false,
        reason: failures.map((f) => '${f.engine}: ${f.reason}').join('; '),
        error: failures.isEmpty ? null : failures.first.error,
        steps: [for (final f in failures) ...f.steps]);
  }
}
