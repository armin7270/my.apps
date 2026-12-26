import 'dart:async';

import 'engine_contract.dart';
import 'native_bridge.dart';

/// All engines behind the unified [EngineAdapter] contract, talking to the
/// native side only through [NativeBridge].
///
/// Shared rules enforced here for every engine:
///  - scan is always a real native scan (visible clean IP/config scan);
///  - exit proof is requested with this engine's own id and
///    `proofPath: own` — never through another engine's SOCKS;
///  - stop() is idempotent and concurrency-safe: repeated/racing calls
///    collapse into one native stop, and stop after stop is a no-op;
///  - missing native side surfaces as EngineException(nativeUnavailable)
///    in the steps, never as a fake step.
abstract class NativeEngineAdapter extends EngineAdapter {
  NativeEngineAdapter(this.bridge);

  final NativeBridge bridge;

  /// Stable id the native side knows this engine by.
  String get engineId;

  String? _lock;
  String? get lock => _lock;

  bool _active = false;
  Future<void>? _stopping;

  /// Cooperative cancel for the in-flight connect (user tapped Cancel
  /// while connecting, device 2026-12-19: long start budgets of
  /// 90-180s trapped the UI with no way out). Bound by the
  /// orchestrator per connect; every phase call carries it, so
  /// cancelling completes the Dart future at once AND fires the
  /// native stop that sets the handler's cancel flag — the Psiphon
  /// retry loop then exits instead of burning its whole budget.
  /// stop() itself never carries the token: cleanup must always run.
  CancelToken? cancelToken;

  /// Last cleanup failure, kept for inspection. stop() itself never
  /// throws: the orchestrator fires it unawaited for race losers, and an
  /// engine that never started (e.g. native side missing) must not turn
  /// cleanup into a crash or a fake step.
  Object? lastStopError;

  /// Extra native params per phase; subclasses override.
  Map<String, dynamic> scanParams(String? lock) => {'lock': lock};
  Map<String, dynamic> startParams(ScanResult scan) =>
      {'lock': _lock, 'selected': scan.selected};
  Map<String, dynamic> proveParams(int attempt) => {'lock': _lock};

  /// Hook to enrich/replace the parsed scan result (e.g. Direct picks the
  /// fastest accepted peer itself).
  ScanResult refineScan(Map<String, dynamic> raw, ScanResult parsed) => parsed;

  /// Throw EngineException(invalidConfig) when unconfigured; checked
  /// before any native call so the step shows the real reason.
  void validateConfig() {}

  /// Per-engine start deadline; null = bridge default. The same value
  /// is sent to native as `timeoutMs`, so both sides agree.
  Duration? get startTimeout => null;

  /// Per-engine scan deadline (Geph first-run account proof of work
  /// lives in scan and needs minutes, not the 60s default).
  Duration? get scanTimeout => null;

  @override
  Future<ScanResult> scan({String? lock}) async {
    validateConfig();
    _lock = lock;
    _active = true;
    _stopping = null;
    _proveAttempts = 0;
    final raw = await bridge.scanRaw(engineId,
        params: scanParams(lock),
        timeout: scanTimeout,
        cancelToken: cancelToken);
    return refineScan(raw, bridge.parseScan(raw, engineId));
  }

  @override
  Future<void> start(ScanResult scan) async {
    validateConfig();
    _active = true;
    _stopping = null;
    await bridge.start(engineId,
        params: startParams(scan),
        timeout: startTimeout,
        cancelToken: cancelToken);
  }

  @override
  Future<int> probeTraffic() => bridge.probeTraffic(engineId,
      cancelToken: cancelToken, timeout: probeTrafficTimeout);

  int _proveAttempts = 0;

  @override
  Future<ExitProof> proveExit() {
    final attempt = _proveAttempts++;
    return bridge.proveExit(engineId,
        params: proveParams(attempt), cancelToken: cancelToken);
  }

  @override
  Future<void> startTun() =>
      bridge.startTun(engineId, cancelToken: cancelToken);

  @override
  Future<int> probeThroughTun() =>
      bridge.probeThroughTun(engineId, cancelToken: cancelToken);

  @override
  Future<double?> probeSpeed() =>
      bridge.probeSpeed(engineId, cancelToken: cancelToken);

  @override
  Future<void> stop() {
    if (!_active) return Future.value();
    // Collapse concurrent stops (race losers + failure cleanup) into one.
    final existing = _stopping;
    if (existing != null) return existing;
    final stopping = _doStop();
    _stopping = stopping;
    return stopping;
  }

  Future<void> _doStop() async {
    try {
      await bridge.stop(engineId);
      lastStopError = null;
    } catch (e) {
      lastStopError = e;
    } finally {
      _active = false;
      _proveAttempts = 0;
      _stopping = null;
    }
  }
}

/// TIP PoW (Psiphon). [deliverableCountries] is the configured region list:
/// it is also passed to native as `allowedCountries`, so the engine can
/// only ever exit in a listed country — deliverable by construction, and
/// a lock outside the list is rejected up front, visibly. Keep this list
/// in sync with the native Psiphon region configuration.
class PowAdapter extends NativeEngineAdapter {
  PowAdapter(super.bridge,
      {this.countries = const {'US', 'DE', 'NL', 'GB', 'FR', 'CA', 'JP', 'SG'}});

  final Set<String> countries;

  /// Psiphon behind WARP can take a long time to bootstrap; give start
  /// a generous 210s (Dart and native, via timeoutMs): up to 90s for
  /// the Direct/WARP outer leg routes, then the Psiphon strategy
  /// ladder. The old budget starved the last outer route to ~5s on
  /// device (2026-12-19 23:50) and rejected healthy-but-slow starts.
  static const powStartTimeout = Duration(seconds: 210);

  // Race mode (3.0.46): outer leg capped ~45s + Psiphon chance,
  // total 80s, inside the 66s-class Auto budget; manual keeps
  // the generous 210s historical budget.
  @override
  Duration? get startTimeout =>
      raceMode ? const Duration(seconds: 80) : powStartTimeout;

  @override
  String get name => 'TIP PoW';
  @override
  String get engineId => 'tip_pow';
  @override
  Set<String>? get deliverableCountries => countries;
  @override
  String? get resourceGroup => 'warp-outer';

  @override
  Map<String, dynamic> scanParams(String? lock) =>
      {'lock': lock, 'allowedCountries': countries.toList()};
  @override
  Map<String, dynamic> startParams(ScanResult scan) => {
        ...super.startParams(scan),
        'allowedCountries': countries.toList(),
      };
}

/// Tor + WebTunnel. Bridges are deduped by address (last fingerprint wins)
/// before native ever sees them, the lock becomes ExitNodes, and every
/// proveExit retry asks native for a NEW circuit instead of re-measuring
/// the same unverifiable exit.
class TorAdapter extends NativeEngineAdapter {
  TorAdapter(super.bridge, {this.bridges = const []});

  final List<String> bridges;

  List<String> get dedupedBridges => dedupeBridges(bridges);

  /// Bootstrap over WebTunnel bridges is slow (~43s observed in the
  /// original app, plus a fragment-fallback retry of the same batch):
  /// give start 240s (Dart and native, via timeoutMs) instead of the
  /// default 45s, which would reject healthy-but-slow bootstraps.
  static const torStartTimeout = Duration(seconds: 240);

  @override
  Duration? get startTimeout => torStartTimeout;

  /// Fresh Tor circuit (NEWNYM) on every wrong-country/unverifiable
  /// proof, for every lock (Armin 2026-12-21 04:20).
  @override
  bool get exitRetryOnMismatch => true;
  @override
  int get exitProofAttempts => 6;

  @override
  String get name => 'Tor+WebTunnel';
  @override
  String get engineId => 'tor_webtunnel';

  @override
  Map<String, dynamic> scanParams(String? lock) =>
      {'lock': lock, 'bridges': dedupedBridges};
  @override
  Map<String, dynamic> startParams(ScanResult scan) => {
        ...super.startParams(scan),
        'bridges': dedupedBridges,
        // Tor country codes are lowercase in its GeoIP data; {HK}
        // uppercase was silently unrecognised and the exit came out
        // US under an HK lock (device 2026-12-21 04:16).
        if (lock != null) 'exitNodes': '{${lock!.toLowerCase()}}',
        // UAC video/log lessons: automatic fragment fallback (retry
        // without fragment proxy when PT rejects outgoing proxy),
        // warm healthy-bridge memory, domestic direct/socks split.
        'fragmentFallback': true,
        'warmBridgeMemory': true,
        'domesticDirect': true,
        'domesticSocksSplit': true,
      };
  @override
  Map<String, dynamic> proveParams(int attempt) => {
        'lock': lock,
        'circuitAttempt': attempt,
        // First proof measures the current circuit; retries must build a
        // new one (orchestrator retries unverifiable/T1 exits).
        'newCircuit': attempt > 0,
      };
}

/// Geph (official geph5-client core). Scan is the real visible exit
/// scan: free account auto-created on first use (proof of work,
/// progress in live steps), net_status exits filtered to the account
/// level, lightest allowed exit selected, locked country with no
/// allowed exit rejected before start. Exit is then proven through
/// Geph's own SOCKS before TUN. No fixed deliverable list is claimed
/// in Dart because the allowed set is account-dependent and only
/// net_status knows it.
class GephAdapter extends NativeEngineAdapter {
  GephAdapter(super.bridge);

  String? _alternateExit;
  bool _retryUsed = false;

  @override
  ScanResult refineScan(Map<String, dynamic> raw, ScanResult parsed) {
    _alternateExit = raw['alternateExit']?.toString();
    _retryUsed = false;
    return parsed;
  }

  /// UAC-style second chance (3.0.46): the lightest exit can be
  /// session-up but traffic-dead (device NL load=0.74, probe
  /// timeout). Retry once on the next exit from the same scan
  /// instead of surrendering Geph's whole race share.
  @override
  ScanResult? retryScanAfterProbeFailure() {
    final alt = _alternateExit;
    if (_retryUsed || alt == null || alt.isEmpty) return null;
    _retryUsed = true;
    return ScanResult(
        checked: 1, total: 1, accepted: 1, selected: alt,
        detail: 'geph alternate exit retry');
  }

  @override
  String get name => 'Geph';
  @override
  String get engineId => 'geph';

  /// First-run free-account proof of work (~1min) + net_status.
  @override
  Duration? get scanTimeout => const Duration(seconds: 240);

  /// Broker/bridge session establishment can be slow on filtered
  /// networks; same generous budget class as Tor.
  @override
  Duration? get startTimeout => const Duration(seconds: 150);
}

/// TIP Direct (MASQUE/WARP): selectable engine again (Armin,
/// 2026-12-20 22:47 — clean-version decision revoked). Exit is
/// network-decided (IR from Iran), so a foreign lock rejects it
/// up front instead of occupying the shared outer core.
class DirectAdapter extends NativeEngineAdapter {
  DirectAdapter(super.bridge);
  @override
  String get name => 'TIP Direct';
  @override
  String get engineId => 'tip_direct';
  @override
  bool get networkDecidedExit => true;
  @override
  Set<String>? get deliverableCountries => const {'IR'};
  @override
  String? get resourceGroup => 'warp-outer';
  @override
  Duration? get startTimeout =>
      raceMode ? const Duration(seconds: 45) : const Duration(seconds: 120);
}

/// Clean IP: wide clean-edge scan, then the shared WARP core
/// through the selected clean peer. Network-decided exit.
class CleanIpAdapter extends NativeEngineAdapter {
  CleanIpAdapter(super.bridge);
  @override
  String get name => 'Clean IP';
  @override
  String get engineId => 'clean_ip';
  @override
  bool get networkDecidedExit => true;
  @override
  Set<String>? get deliverableCountries => const {'IR'};
  @override
  String? get resourceGroup => 'warp-outer';
  @override
  Duration? get startTimeout =>
      raceMode ? const Duration(seconds: 45) : const Duration(seconds: 120);
}

/// GameDNS: DNS-level routing only; exit country does not change,
/// so it delivers no locked country and is skipped under a lock.
class GameDnsAdapter extends NativeEngineAdapter {
  GameDnsAdapter(super.bridge);
  @override
  String get name => 'GameDNS';
  @override
  String get engineId => 'game_dns';
  @override
  Set<String>? get deliverableCountries => const {};
}

/// Xray: user profiles (vless/vmess/trojan/ss) or subscription,
/// saved in Settings. Without a profile its scan honestly
/// returns accepted=0 and Auto skips it; with one it races on
/// real TCP-probed latency and proves exit through its own SOCKS.
class XrayAdapter extends NativeEngineAdapter {
  XrayAdapter(super.bridge, {this.hasProfile = true});

  /// False when no profile/subscription is saved: Xray must not
  /// enter the Auto race at all (device 2026-12-23 log: scanned
  /// and skipped every Auto connect). Manual Xray still runs and
  /// reports the honest no-profile reason.
  final bool hasProfile;
  @override
  bool get autoEligible => hasProfile;
  @override
  String get name => 'Xray';
  @override
  String get engineId => 'xray';
  @override
  Duration? get scanTimeout => const Duration(seconds: 90);
  @override
  Duration? get startTimeout => const Duration(seconds: 60);
}

/// The full real adapter set wired into main.dart. Full engine
/// set restored by Armin's explicit order (2026-12-20 22:47):
/// Xray, TIP PoW, TIP Direct, Tor+WebTunnel, Geph, Clean IP and
/// GameDNS. The earlier clean-version removal is revoked.
List<EngineAdapter> buildAdapters(
    {NativeBridge? bridge, bool xrayHasProfile = true}) {
  final b = bridge ?? NativeBridge();
  return [
    XrayAdapter(b, hasProfile: xrayHasProfile),
    PowAdapter(b),
    DirectAdapter(b),
    TorAdapter(b),
    GephAdapter(b),
    CleanIpAdapter(b),
    GameDnsAdapter(b),
  ];
}
