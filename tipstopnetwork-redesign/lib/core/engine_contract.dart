/// Unified engine contract for TipsTopNetwork.
///
/// Every engine — TIP PoW, Tor+WebTunnel, Geph — implements
/// exactly this contract. No engine may bypass a phase:
/// scan -> start -> real traffic -> exit-country proof -> TUN -> connected,
/// or rejected with the real reason. "Connected" is only reachable after a
/// real request passed through the tunnel and, under a country lock, after
/// the final exit country was proven (unknown/T1 is never accepted).
library;

enum StepState { queued, testing, done, skipped, rejected }

enum StepPhase { scan, start, traffic, exit, tun, connected }

class ConnectionStep {
  const ConnectionStep(this.engine, this.phase, this.state,
      {this.detail = '', this.pingMs});
  final String engine;
  final StepPhase phase;
  final StepState state;
  final String detail;
  final int? pingMs;
}

class ScanResult {
  const ScanResult(
      {required this.checked,
      required this.total,
      required this.accepted,
      this.selected,
      this.detail = ''});

  /// Clamped construction for native payloads: checked/accepted can
  /// never exceed total (device 3.0.19 showed 96/48 — a duplicate SNI
  /// pass was counted twice natively; Dart must never display that).
  factory ScanResult.clamped(
      {required int checked,
      required int total,
      required int accepted,
      String? selected,
      String detail = ''}) {
    final safeTotal = total < 0 ? 0 : total;
    int clampCount(int v) => v < 0 ? 0 : (v > safeTotal ? safeTotal : v);
    return ScanResult(
        checked: clampCount(checked),
        total: safeTotal,
        accepted: clampCount(accepted),
        selected: selected,
        detail: detail);
  }
  final int checked;
  final int total;
  final int accepted;
  final String? selected;

  /// Honest scan fact for accepted==0 (e.g. Geph Free has no US exit;
  /// available countries listed). Never a fake candidate.
  final String detail;
  int get safeChecked =>
      checked < 0 ? 0 : (checked > total ? total : checked);
  int get safeAccepted =>
      accepted < 0 ? 0 : (accepted > total ? total : accepted);
}

class ExitProof {
  const ExitProof({this.ip, this.country});
  final String? ip;

  /// ISO country code. Null or 'T1' means unverifiable and must never
  /// satisfy a country lock.
  final String? country;
  bool get verifiable => country != null && country != 'T1';
}

class EngineResult {
  const EngineResult(
      {required this.engine,
      required this.connected,
      this.reason = '',
      this.error,
      this.exitIp,
      this.exitCountry,
      this.pingMs,
      this.speedMbps,
      this.switchCountry,
      this.steps = const []});
  final String engine;
  final bool connected;

  /// Short readable reason (never raw EngineException text).
  final String reason;

  /// Raw failure object, kept so the UI can map it to short FA/EN
  /// text; the raw detail itself stays in the steps/log.
  final Object? error;
  final String? exitIp;
  final String? exitCountry;

  /// Measured real-traffic ping (probeTraffic) that proved this
  /// engine; the Auto race winner is the lowest proven ping.
  final int? pingMs;

  /// Real in-tunnel download speed (Mbps) measured through the
  /// winner's own SOCKS in Best-ping mode; null when not measured.
  final double? speedMbps;

  /// Internal Best-ping signal: this country proved too slow
  /// (post-TUN ping/speed) and the orchestrator must retry once
  /// with the next pool country, excluding this one. Never a
  /// user-facing connected result.
  final String? switchCountry;
  final List<ConnectionStep> steps;
}

/// Native engines stay behind this interface (platform channels / FFI on
/// Android, helper processes on Windows). Flutter is the shell and the
/// coordinating brain only.
abstract class EngineAdapter {
  String get name;

  /// Countries this engine can honestly deliver; null = any/unknown.
  /// An engine that cannot deliver the locked country is rejected up
  /// front, visibly, before it starts.
  Set<String>? get deliverableCountries => null;

  /// True when the exit country is decided by the network (e.g. WARP):
  /// a country lock can then only be honoured from a remembered proof on
  /// the same network, never by serially starting and hoping.
  bool get networkDecidedExit => false;

  /// Engines sharing one native resource (engines on the same
  /// ride the same WARP outer core) carry the same group id. In Auto
  /// they must not start concurrently: the shared core can only be
  /// raised once, and Psiphon dialling through it starves Direct's
  /// traffic probe (device log 2026-12-17 23:58, Auto + US lock:
  /// Direct probe timed out at 20s while PoW was starting). The
  /// orchestrator tries group members one at a time; other engines
  /// still race in parallel.
  String? get resourceGroup => null;

  /// False for engines that must stay manual-only until device
  /// speed/stability is proven. Auto never races them; manual
  /// selection still works. All release engines are eligible.
  bool get autoEligible => true;

  /// True while this engine races in Auto (set by the
  /// orchestrator per connect). Race mode bounds budgets the
  /// UAC way (3.0.46): outer leg capped, probe short; manual
  /// connects keep the generous historical budgets.
  bool raceMode = false;

  /// Traffic-probe deadline override for this connect; null =
  /// bridge default (35s manual). Auto sets 12s so a dead
  /// engine is declared dead fast (device NL 2026-12-26: Geph
  /// and Tor each burned the full 35s probe).
  Duration? probeTrafficTimeout;

  /// One alternate scan to retry after a traffic-probe failure
  /// (Geph: second exit), or null. Consumed once by the
  /// orchestrator; never loops.
  ScanResult? retryScanAfterProbeFailure() => null;

  /// True when a wrong-country exit proof can be fixed by asking the
  /// engine for a fresh route/circuit and proving again (Tor NEWNYM,
  /// Armin 2026-12-21 04:20: fresh circuits for EVERY country lock,
  /// not only HK/JP). Engines whose exit is fixed by construction
  /// (Psiphon region list) keep false: re-proving cannot change it.
  bool get exitRetryOnMismatch => false;

  /// Total exit proofs (first + fresh-circuit retries) before the
  /// lock is honestly rejected. Scarce-exit countries (HK ~9 Tor
  /// exits) need several circuits; the default stays small.
  int get exitProofAttempts => 3;

  /// Visible clean IP/config scan. Mandatory for every engine, every
  /// network, every operator — no exceptions.
  Future<ScanResult> scan({String? lock});

  Future<void> start(ScanResult scan);

  /// Real request through the tunnel. Returns measured ping in ms.
  /// Throws with the real reason when no traffic passes.
  Future<int> probeTraffic();

  /// Exit IP/country proven through THIS engine's own path only — never
  /// through another engine's SOCKS (the 2026-12-16 Xray-SOCKS bug).
  /// Implementations should request a new circuit/route between retries.
  Future<ExitProof> proveExit();

  Future<void> startTun();

  /// Post-TUN proof, after startTun and BEFORE "connected": a domain
  /// CONNECT through this engine's own SOCKS — the resolution+connect
  /// path apps actually take via hev mapdns. The pre-TUN probe is
  /// IP-literal and never exercises DNS, so it passed while no app
  /// opened (Auto US, 2026-12-18). Default: probeTraffic again;
  /// native adapters override with the domain variant.
  Future<int> probeThroughTun() => probeTraffic();

  /// Real download speed in Mbps through THIS engine's own SOCKS
  /// (bounded ~2MB, ~8s cap), measured after TUN in Best-ping
  /// mode only. The app bypasses its own TUN, so a direct Dart
  /// download would measure the underlay, never the tunnel.
  /// Null = not measurable on this engine; a failed probe must
  /// never reject an otherwise healthy connection by itself.
  Future<double?> probeSpeed() async => null;

  /// Idempotent cleanup; safe to call after any failure or cancellation.
  Future<void> stop();
}

/// Dedupe WebTunnel bridges by address, keeping the last fingerprint.
/// Fixes the duplicate-bridge conflict Tor logged for 192.0.2.82:443.
List<String> dedupeBridges(List<String> bridges) {
  final byAddress = <String, String>{};
  for (final bridge in bridges) {
    final parts = bridge.split(':');
    final address = parts.length >= 2 ? '${parts[0]}:${parts[1]}' : bridge;
    // Remove first so the kept (last) occurrence also takes the last
    // position; Dart maps otherwise keep the original insertion order.
    byAddress.remove(address);
    byAddress[address] = bridge;
  }
  return byAddress.values.toList();
}
