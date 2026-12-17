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

  @override
  Future<ScanResult> scan({String? lock}) async {
    validateConfig();
    _lock = lock;
    _active = true;
    _stopping = null;
    _proveAttempts = 0;
    final raw = await bridge.scanRaw(engineId, params: scanParams(lock));
    return refineScan(raw, bridge.parseScan(raw, engineId));
  }

  @override
  Future<void> start(ScanResult scan) async {
    validateConfig();
    _active = true;
    _stopping = null;
    await bridge.start(engineId,
        params: startParams(scan), timeout: startTimeout);
  }

  @override
  Future<int> probeTraffic() => bridge.probeTraffic(engineId);

  int _proveAttempts = 0;

  @override
  Future<ExitProof> proveExit() {
    final attempt = _proveAttempts++;
    return bridge.proveExit(engineId, params: proveParams(attempt));
  }

  @override
  Future<void> startTun() => bridge.startTun(engineId);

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
    );
  }
}

/// Xray over subscription/panel configs. Scan = visible clean-config scan
/// native-side; the selected config is handed back on start.
class XrayAdapter extends NativeEngineAdapter {
  XrayAdapter(super.bridge, {this.configLinks = const []});

  /// Raw vless/trojan/ss links (see subscriptions.dart for parsing).
  final List<String> configLinks;

  @override
  String get name => 'Xray';
  @override
  String get engineId => 'xray';

  @override
  Map<String, dynamic> scanParams(String? lock) =>
      {'lock': lock, 'configs': configLinks};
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

/// Geph. Exit country is chosen by exit-server selection native-side, so
/// no fixed deliverable list is claimed; the lock is passed through and
/// the exit is still proven through Geph's own path before TUN.
class GephAdapter extends NativeEngineAdapter {
  GephAdapter(super.bridge);

  @override
  String get name => 'Geph';
  @override
  String get engineId => 'geph';
}

/// TIP Panel: the user enters their own free panel Worker/Pages address
/// and configs load from it. Unconfigured = honest invalidConfig step.
class PanelAdapter extends NativeEngineAdapter {
  PanelAdapter(super.bridge, {this.panelUrl});

  final String? panelUrl;

  @override
  String get name => 'TIP Panel';
  @override
  String get engineId => 'tip_panel';

  @override
  void validateConfig() {
    final url = panelUrl?.trim() ?? '';
    if (url.isEmpty || Uri.tryParse(url)?.hasScheme != true) {
      throw const EngineException(EngineErrorCode.invalidConfig,
          'panel URL not configured (enter your own panel address)');
    }
  }

  @override
  Map<String, dynamic> scanParams(String? lock) =>
      {'lock': lock, 'panelUrl': panelUrl};
}

/// TIP SSH. Only a credential *reference* crosses to native — raw
/// passwords/keys never live in Dart or in step details.
class SshAdapter extends NativeEngineAdapter {
  SshAdapter(super.bridge,
      {this.host, this.port = 22, this.username, this.credentialRef});

  final String? host;
  final int port;
  final String? username;
  final String? credentialRef;

  @override
  String get name => 'TIP SSH';
  @override
  String get engineId => 'tip_ssh';

  @override
  void validateConfig() {
    if ((host?.trim() ?? '').isEmpty || (username?.trim() ?? '').isEmpty) {
      throw const EngineException(EngineErrorCode.invalidConfig,
          'SSH host/username not configured');
    }
  }

  @override
  Map<String, dynamic> scanParams(String? lock) => {
        'lock': lock,
        'host': host,
        'port': port,
        'username': username,
        'credentialRef': credentialRef,
      };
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

/// The full real adapter set wired into main.dart. Panel/SSH start
/// unconfigured and report that honestly until the user fills them in.
List<EngineAdapter> buildAdapters({
  NativeBridge? bridge,
  String? verifiedDirectPeer,
  List<String> cachedDirectPeers = const [],
  List<String> torBridges = const [],
  String? panelUrl,
  String? sshHost,
  String? sshUsername,
  String? sshCredentialRef,
}) {
  final b = bridge ?? NativeBridge();
  return [
    PowAdapter(b),
    DirectAdapter(b,
        verifiedPeer: verifiedDirectPeer, cachedPeers: cachedDirectPeers),
    XrayAdapter(b),
    GephAdapter(b),
    TorAdapter(b, bridges: torBridges),
    PanelAdapter(b, panelUrl: panelUrl),
    SshAdapter(b,
        host: sshHost, username: sshUsername, credentialRef: sshCredentialRef),
    CleanIpAdapter(b),
    GameDnsAdapter(b),
  ];
}
