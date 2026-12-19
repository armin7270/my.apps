import 'dart:async';

import 'engine_contract.dart';
import 'native_bridge.dart';
import 'peer_scan.dart';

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
  /// while connecting, device 2026-12-19: Front/Conduit budgets of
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
  Future<int> probeTraffic() =>
      bridge.probeTraffic(engineId, cancelToken: cancelToken);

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

/// TIP Direct (WARP peer). Exit country is decided by the network, so a
/// lock can only be honoured from remembered proof on the same network —
/// the orchestrator pre-rejects instead of serially starting and hoping.
/// Scan = Windows 2.8.5 design: verified/cache peers first, then the
/// 48-candidate 162.159.198.0/24 pool; fastest accepted wins, no forced_peer.
class DirectAdapter extends NativeEngineAdapter {
  DirectAdapter(super.bridge, {this.verifiedPeer, this.cachedPeers = const []});

  final String? verifiedPeer;
  final List<String> cachedPeers;

  @override
  String get name => 'TIP Direct';
  @override
  String get engineId => 'tip_direct';
  @override
  bool get networkDecidedExit => true;

  /// WARP exit from Iran is IR (proven on device: 104.28.x IR in every
  /// log). Under a foreign country lock Direct can never honestly
  /// deliver, so it is rejected up front like GameDNS instead of
  /// occupying the shared outer core while PoW tries to bootstrap
  /// (Armin's hard rule + 2026-12-17 23:58 US-lock log).
  @override
  Set<String>? get deliverableCountries => const {'IR'};

  @override
  String? get resourceGroup => 'warp-outer';

  @override
  Map<String, dynamic> scanParams(String? lock) {
    final candidates =
        peerCandidates(verifiedPeer: verifiedPeer, cachedPeers: cachedPeers);
    return {
      'lock': lock,
      'candidates': [for (final c in candidates) c.peer],
    };
  }

  @override
  ScanResult refineScan(Map<String, dynamic> raw, ScanResult parsed) {
    final fastest = selectFastest(parseAcceptedPeers(raw['acceptedPeers']));
    if (fastest == null) return parsed;
    return ScanResult(
      checked: parsed.checked,
      total: parsed.total,
      accepted: parsed.accepted,
      selected: fastest.peer,
      detail: parsed.detail,
    );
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
  /// a generous 150s (Dart and native, via timeoutMs) instead of the
  /// default 45s, which rejected healthy-but-slow starts.
  static const powStartTimeout = Duration(seconds: 150);

  @override
  Duration? get startTimeout => powStartTimeout;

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
        if (lock != null) 'exitNodes': '{$lock}',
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

/// Clean IP: visible scan for a clean Cloudflare IP, then connect through
/// it. Exit is network-decided like Direct (WARP-family path).
class CleanIpAdapter extends NativeEngineAdapter {
  CleanIpAdapter(super.bridge, {this.candidates = const []});

  /// Candidate IPs/ranges to scan; empty = native default ranges.
  final List<String> candidates;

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
  Map<String, dynamic> scanParams(String? lock) =>
      {'lock': lock, 'candidates': candidates};
}

/// GameDNS: DNS-level routing only. It does not change the exit IP or
/// country, so it honestly delivers NO locked country — under any lock it
/// is skipped up front; without a lock its exit proof is the real,
/// unchanged exit measured through its own path.
class GameDnsAdapter extends NativeEngineAdapter {
  GameDnsAdapter(super.bridge, {this.dnsServers = const []});

  final List<String> dnsServers;

  @override
  String get name => 'GameDNS';
  @override
  String get engineId => 'game_dns';
  @override
  Set<String>? get deliverableCountries => const {};

  @override
  Map<String, dynamic> scanParams(String? lock) =>
      {'lock': lock, 'dnsServers': dnsServers};
}

/// TIP Front (PROTOTYPE, manual-only): Psiphon direct, no WARP,
/// official FRONTED-MEEK-OSSH / FRONTED-MEEK-HTTP-OSSH only. Not the
/// custom Akamai/Fastly CDN model. Same egress regions as PoW.
class FrontAdapter extends NativeEngineAdapter {
  FrontAdapter(super.bridge,
      {this.countries = const {'US', 'DE', 'NL', 'GB', 'FR', 'CA', 'JP', 'SG'}});

  final Set<String> countries;

  @override
  Duration? get startTimeout => const Duration(seconds: 120);

  @override
  String get name => 'TIP Front';
  @override
  String get engineId => 'tip_front';
  @override
  bool get autoEligible => false;
  @override
  Set<String>? get deliverableCountries => countries;
  @override
  String? get resourceGroup => 'psiphon-prototype';
}

/// TIP Conduit (PROTOTYPE, manual-only): inproxy CLIENT side of
/// Psiphon Conduit (Conduit itself is the volunteer proxy). Only
/// INPROXY-WEBRTC-* protocols, no WARP. Broker matching is not
/// guaranteed with this config; failure is honest, never fake.
class ConduitAdapter extends NativeEngineAdapter {
  ConduitAdapter(super.bridge,
      {this.countries = const {'US', 'DE', 'NL', 'GB', 'FR', 'CA', 'JP', 'SG'}});

  final Set<String> countries;

  /// Broker matching + WebRTC negotiation can be slow.
  @override
  Duration? get startTimeout => const Duration(seconds: 150);

  @override
  String get name => 'TIP Conduit';
  @override
  String get engineId => 'tip_conduit';
  @override
  bool get autoEligible => false;
  @override
  Set<String>? get deliverableCountries => countries;
  @override
  String? get resourceGroup => 'psiphon-prototype';
}

/// TIP Front CDN (PROTOTYPE, manual-only): Akamai/Fastly-style
/// CDN-fronting (FRONTED-MEEK-CDN-* only), no WARP. Needs the custom
/// GPL-3.0 Psiphon core built in CI; the stock pinned core has no
/// CDN protocol at all. Edge IP/SNI come from the core's built-in
/// live scan — nothing public is hardcoded (public pairs burn).
class FrontCdnAdapter extends NativeEngineAdapter {
  FrontCdnAdapter(super.bridge,
      {this.countries = const {'US', 'DE', 'NL', 'GB', 'FR', 'CA', 'JP', 'SG'}});

  final Set<String> countries;

  /// Built-in edge scan over a large candidate corpus can be slow.
  @override
  Duration? get startTimeout => const Duration(seconds: 210);

  @override
  String get name => 'TIP Front CDN';
  @override
  String get engineId => 'tip_front_cdn';
  @override
  bool get autoEligible => false;
  @override
  Set<String>? get deliverableCountries => countries;
  @override
  String? get resourceGroup => 'psiphon-prototype';
}

/// The full real adapter set wired into main.dart. Only this app's
/// own free engines live here (Armin, 2026-12-18): Xray, TIP Panel,
/// TIP SSH and subscriptions are config/user-server engines and
/// belong to TipClient only — do not bring them back without an
/// explicit order.
List<EngineAdapter> buildAdapters({NativeBridge? bridge}) {
  final b = bridge ?? NativeBridge();
  return [
    PowAdapter(b),
    DirectAdapter(b),
    GephAdapter(b),
    TorAdapter(b),
    CleanIpAdapter(b),
    GameDnsAdapter(b),
    // Prototypes last; autoEligible=false keeps them out of Auto.
    FrontAdapter(b),
    ConduitAdapter(b),
    FrontCdnAdapter(b),
  ];
}
