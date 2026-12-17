import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/engine_contract.dart';
import 'package:tipstopnetwork/core/native_bridge.dart';
import 'package:tipstopnetwork/core/orchestrator.dart';

class Fake extends EngineAdapter {
  Fake(this.name, this.country,
      {this.networkDecided = false,
      this.proofs,
      this.group,
      this.deliverable,
      this.tracker});
  @override
  final String name;
  final String? country;
  final bool networkDecided;
  final List<ExitProof>? proofs;
  final String? group;
  final Set<String>? deliverable;
  final List<String>? tracker;
  bool tun = false;
  bool stopped = false;

  @override
  bool get networkDecidedExit => networkDecided;
  @override
  String? get resourceGroup => group;
  @override
  Set<String>? get deliverableCountries => deliverable;

  @override
  Future<ScanResult> scan({String? lock}) async =>
      const ScanResult(checked: 48, total: 48, accepted: 15, selected: 'peer');

  @override
  Future<void> start(ScanResult scan) async {
    tracker?.add('start:$name');
    await Future<void>.delayed(const Duration(milliseconds: 30));
    tracker?.add('started:$name');
  }

  @override
  Future<int> probeTraffic() async => 42;

  @override
  Future<ExitProof> proveExit() async =>
      proofs?.isNotEmpty == true ? proofs!.removeAt(0) : ExitProof(ip: '203.0.113.7', country: country);

  @override
  Future<void> startTun() async => tun = true;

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

  test('Auto quietly skips unconfigured/unwired engines', () async {
    final panel = _Unconfigured('TIP Panel');
    final direct = Fake('TIP Direct', 'IR');
    final steps = <ConnectionStep>[];
    final r = await Orchestrator([panel, direct], onStep: steps.add).connect();
    expect(r.connected, isTrue);
    final skip = steps.lastWhere((s) => s.engine == 'TIP Panel');
    expect(skip.state, StepState.skipped);
    expect(skip.detail, 'not configured');
  });

  test('live steps emit queued/testing before done', () async {
    final steps = <ConnectionStep>[];
    final r = await Orchestrator([Fake('TIP Direct', 'IR')],
            onStep: steps.add)
        .connect();
    expect(r.connected, isTrue);
    expect(steps.first.state, StepState.queued);
    expect(
        steps.any((s) =>
            s.phase == StepPhase.scan && s.state == StepState.testing),
        isTrue);
    expect(
        steps.any((s) =>
            s.phase == StepPhase.connected && s.state == StepState.done),
        isTrue);
  });

  test('manual unconfigured engine keeps honest rejection', () async {
    final r = await Orchestrator([_Unconfigured('TIP Panel')])
        .connect(manualEngine: 'TIP Panel');
    expect(r.connected, isFalse);
    // User-facing reason is short/readable, never raw EngineException;
    // the raw detail stays in the steps (Activity/log).
    expect(r.reason, 'TIP Panel: This engine is not configured');
    expect(r.reason, isNot(contains('EngineException')));
    expect(r.error, isA<EngineException>());
    expect(
        r.steps.any((s) => s.detail.contains('EngineException')), isTrue);
    expect(friendlyEngineError(r.error!, fa: true),
        'این موتور تنظیم نشده است');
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
    final direct = Fake('TIP Direct', 'IR',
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
    // Direct never started under a US lock; it was skipped up front.
    expect(tracker, ['start:TIP PoW', 'started:TIP PoW']);
    expect(
        steps.any((s) =>
            s.engine == 'TIP Direct' &&
            s.state == StepState.skipped &&
            s.detail == 'cannot deliver US'),
        isTrue);
  });

  test('same group without lock: Direct first, PoW only after failure',
      () async {
    final tracker = <String>[];
    final direct = Fake('TIP Direct', 'IR',
        networkDecided: true, group: 'warp-outer', tracker: tracker);
    final pow = Fake('TIP PoW', 'US', group: 'warp-outer', tracker: tracker);
    final r = await Orchestrator([pow, direct]).connect();
    expect(r.connected, isTrue);
    expect(r.engine, 'TIP Direct');
    expect(tracker, ['start:TIP Direct', 'started:TIP Direct']);
  });

  test('bridge dedupe keeps last fingerprint', () {
    final out = dedupeBridges([
      '192.0.2.82:443:AAA:webtunnel',
      '192.0.2.82:443:CCC:webtunnel',
    ]);
    expect(out, ['192.0.2.82:443:CCC:webtunnel']);
  });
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
