import 'dart:async';

import 'package:flutter/services.dart';

import 'engine_contract.dart';

/// Machine-readable category of an [EngineException]. The UI/orchestrator
/// shows [EngineException.message] verbatim in the step list, so messages
/// must stay honest and specific — never a fake/generic success.
enum EngineErrorCode {
  /// No native implementation answered on the channel (MissingPluginException).
  /// On a build without the native side this is the expected, honest error.
  nativeUnavailable,

  /// Native side returned a PlatformException; see nativeCode for its code.
  nativeError,

  /// The phase did not finish inside its timeout.
  timeout,

  /// Cancelled by the caller via [CancelToken].
  cancelled,

  /// Native side answered, but the payload did not match the contract.
  badResponse,

  /// Adapter is not configured (e.g. panel URL / SSH host missing).
  invalidConfig,
}

class EngineException implements Exception {
  const EngineException(this.code, this.message, {this.nativeCode});

  final EngineErrorCode code;
  final String message;

  /// Original PlatformException.code when [code] is nativeError.
  final String? nativeCode;

  @override
  String toString() => nativeCode == null
      ? 'EngineException(${code.name}): $message'
      : 'EngineException(${code.name}/$nativeCode): $message';
}

/// Short, readable FA/EN text for a failed engine — what the user sees
/// on the home screen. The raw [EngineException] text stays in the
/// step detail / Activity log, never on home (Armin, 3.0.9).
String friendlyEngineError(Object error, {required bool fa}) {
  if (error is EngineException) {
    return _friendlyForCode(error.code, error.nativeCode, fa: fa);
  }
  return fa
      ? 'موتور وصل نشد؛ جزئیات در تب فعالیت'
      : 'Engine could not connect; details in Activity';
}

String _friendlyForCode(EngineErrorCode code, String? nativeCode,
    {required bool fa}) {
  if (nativeCode == 'NOT_IMPLEMENTED' ||
      code == EngineErrorCode.nativeUnavailable) {
    return fa
        ? 'این موتور هنوز در این نسخه فعال نیست'
        : 'This engine is not available in this build yet';
  }
  return switch (code) {
    EngineErrorCode.timeout =>
      fa ? 'مهلت اتصال تمام شد؛ دوباره تلاش کن' : 'Connection timed out; try again',
    EngineErrorCode.invalidConfig =>
      fa ? 'این موتور تنظیم نشده است' : 'This engine is not configured',
    EngineErrorCode.cancelled => fa ? 'اتصال لغو شد' : 'Connection cancelled',
    EngineErrorCode.badResponse => fa
        ? 'پاسخ موتور درست نبود؛ دوباره تلاش کن'
        : 'Invalid engine response; try again',
    _ => fa
        ? 'موتور وصل نشد؛ جزئیات در تب فعالیت'
        : 'Engine could not connect; details in Activity',
  };
}

/// Friendly text for a raw step detail that carries an EngineException
/// string, or null when the detail is not an engine error. Lets the
/// home live-steps strip stay readable while Activity/log keep raw.
String? friendlyEngineErrorDetail(String detail, {required bool fa}) {
  if (!detail.contains('EngineException')) return null;
  if (detail.contains('NOT_IMPLEMENTED')) {
    return _friendlyForCode(EngineErrorCode.nativeError, 'NOT_IMPLEMENTED',
        fa: fa);
  }
  for (final code in EngineErrorCode.values) {
    if (detail.contains('EngineException(${code.name}')) {
      return _friendlyForCode(code, null, fa: fa);
    }
  }
  return friendlyEngineError(detail, fa: fa);
}

/// Cooperative cancellation for a bridge call. Cancelling cannot recall a
/// platform-channel message already delivered, so the bridge also fires a
/// best-effort native `stop` for that engine and completes the Dart future
/// with [EngineErrorCode.cancelled] immediately.
class CancelToken {
  final Completer<void> _completer = Completer<void>();
  bool _cancelled = false;

  bool get isCancelled => _cancelled;
  Future<void> get whenCancelled => _completer.future;

  void cancel() {
    if (_cancelled) return;
    _cancelled = true;
    _completer.complete();
  }

  void throwIfCancelled() {
    if (_cancelled) {
      throw const EngineException(
          EngineErrorCode.cancelled, 'cancelled by caller');
    }
  }
}

/// Per-phase timeouts. A phase that overruns is a real rejection with the
/// timeout as the reason; it is never silently retried behind the steps UI.
class PhaseTimeouts {
  const PhaseTimeouts({
    this.scan = const Duration(seconds: 60),
    this.start = const Duration(seconds: 45),
    // 35s, not 20s: on Iranian networks a healthy tunnel's first real
    // request can take well over 20s while the core warms up (Direct
    // probe timed out at exactly 20s on device, 2026-12-17 23:58).
    this.probeTraffic = const Duration(seconds: 35),
    this.proveExit = const Duration(seconds: 35),
    this.startTun = const Duration(seconds: 30),
    this.probeThroughTun = const Duration(seconds: 35),
    // Native caps the download itself at ~8s and answers inside
    // this budget, so the handler watchdog never tears a healthy
    // connection down over a slow speed sample.
    this.probeSpeed = const Duration(seconds: 12),
    this.stop = const Duration(seconds: 10),
  });

  final Duration scan;
  final Duration start;
  final Duration probeTraffic;
  final Duration proveExit;
  final Duration startTun;
  final Duration probeThroughTun;
  final Duration probeSpeed;
  final Duration stop;

  Duration forMethod(String method) => switch (method) {
        'scan' => scan,
        'start' => start,
        'probeTraffic' => probeTraffic,
        'proveExit' => proveExit,
        'startTun' => startTun,
        'probeThroughTun' => probeThroughTun,
        'probeSpeed' => probeSpeed,
        'stop' => stop,
        _ => const Duration(seconds: 30),
      };
}

/// Raw invoker signature, injectable so tests can drive the bridge (error
/// mapping, timeout, cancellation) without a platform channel.
typedef NativeInvoker = Future<dynamic> Function(
    String method, Map<String, dynamic> args);

/// Single platform channel to the native engine side.
///
/// Wire contract — every call carries `engine` (stable native id, e.g.
/// `tip_pow`), a `params` map and `timeoutMs` (the Dart-side phase
/// deadline, so the native deadline is exactly the same):
///   scan         -> {checked:int, total:int, accepted:int,
///                    selected:String?, acceptedPeers:[{peer,pingMs}]?}
///   start        -> null/ack; params include the scan's `selected`
///   probeTraffic -> int pingMs, or {pingMs:int}
///   proveExit    -> {ip:String?, country:String?, engine:String?}
///                   MUST be measured through this engine's own path only.
///   startTun     -> null/ack
///   stop         -> null/ack; native side must also be idempotent
class NativeBridge {
  NativeBridge({
    MethodChannel channel = const MethodChannel(channelName),
    NativeInvoker? invoker,
    this.timeouts = const PhaseTimeouts(),
  })  : _channel = channel,
        _invoker = invoker ??
            ((method, args) => channel.invokeMethod<dynamic>(method, args));

  static const String channelName = 'tipstopnetwork/engine';

  final MethodChannel _channel;
  final NativeInvoker _invoker;
  final PhaseTimeouts timeouts;

  /// Live native progress (e.g. Tor bootstrap %): native calls
  /// `engineProgress` {engine, detail} on the same channel while a
  /// phase runs. Detail is a real measured fact, never fake progress.
  void Function(String engine, String detail)? onProgress;

  /// Tile/widget/boot launch action delivered while the app is
  /// already running (MainActivity onNewIntent).
  void Function(String action)? onLaunchAction;

  /// Start receiving [onProgress] events. Safe to call once at startup.
  void attachProgressHandler() {
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'launchAction') {
        onLaunchAction?.call(call.arguments?.toString() ?? '');
      }
      if (call.method == 'engineProgress' && call.arguments is Map) {
        final args = call.arguments as Map;
        onProgress?.call(
          args['engine']?.toString() ?? '',
          args['detail']?.toString() ?? '',
        );
      }
      return null;
    });
  }

  /// Map a PlatformException to an EngineException, preserving its code.
  /// Pure and static so it is unit-testable without a channel.
  static EngineException mapPlatformException(PlatformException e) {
    return EngineException(
      EngineErrorCode.nativeError,
      e.message ?? 'native error (${e.code})',
      nativeCode: e.code,
    );
  }

  static EngineException mapMissingPlugin(MissingPluginException e) {
    return EngineException(
      EngineErrorCode.nativeUnavailable,
      'native engine side not available on this build '
      '(${e.message ?? channelName})',
    );
  }

  /// Generic call with timeout + cancellation + error mapping.
  Future<dynamic> call(
    String method, {
    required String engine,
    Map<String, dynamic> params = const {},
    Duration? timeout,
    CancelToken? cancelToken,
  }) async {
    cancelToken?.throwIfCancelled();
    final limit = timeout ?? timeouts.forMethod(method);
    final args = <String, dynamic>{
      'engine': engine,
      'params': params,
      'timeoutMs': limit.inMilliseconds,
    };

    Future<dynamic> guarded() async {
      try {
        return await _invoker(method, args);
      } on PlatformException catch (e) {
        throw mapPlatformException(e);
      } on MissingPluginException catch (e) {
        throw mapMissingPlugin(e);
      }
    }

    final race = <Future<dynamic>>[
      guarded().timeout(limit, onTimeout: () {
        throw EngineException(EngineErrorCode.timeout,
            '$method for $engine timed out after ${limit.inSeconds}s');
      }),
    ];
    if (cancelToken != null) {
      race.add(cancelToken.whenCancelled.then<dynamic>((_) {
        // Best effort: tell native to tear this engine down. Fire and
        // forget — the caller already gets the cancelled error, and stop()
        // on the adapter remains the authoritative cleanup.
        if (method != 'stop') {
          unawaited(_invoker('stop', {'engine': engine, 'params': const {}})
              .catchError((Object _) => null));
        }
        throw const EngineException(
            EngineErrorCode.cancelled, 'cancelled by caller');
      }));
    }
    return Future.any(race);
  }

  Map<String, dynamic> _asMap(dynamic raw, String method, String engine) {
    if (raw is Map) {
      return raw.map((k, v) => MapEntry(k.toString(), v));
    }
    throw EngineException(EngineErrorCode.badResponse,
        '$method for $engine returned ${raw.runtimeType}, expected a map');
  }

  int _asInt(dynamic v, String field, String method, String engine) {
    if (v is int) return v;
    if (v is num) return v.toInt();
    throw EngineException(EngineErrorCode.badResponse,
        '$method for $engine: field "$field" is ${v.runtimeType}, expected int');
  }

  /// Raw scan payload (adapters may need acceptedPeers etc.).
  Future<Map<String, dynamic>> scanRaw(
    String engine, {
    Map<String, dynamic> params = const {},
    CancelToken? cancelToken,
    Duration? timeout,
  }) async {
    final raw = await call('scan',
        engine: engine,
        params: params,
        cancelToken: cancelToken,
        timeout: timeout);
    return _asMap(raw, 'scan', engine);
  }

  ScanResult parseScan(Map<String, dynamic> raw, String engine) {
    return ScanResult.clamped(
      checked: _asInt(raw['checked'], 'checked', 'scan', engine),
      total: _asInt(raw['total'], 'total', 'scan', engine),
      accepted: _asInt(raw['accepted'], 'accepted', 'scan', engine),
      selected: raw['selected']?.toString(),
      detail: raw['detail']?.toString() ?? '',
    );
  }

  Future<ScanResult> scan(
    String engine, {
    Map<String, dynamic> params = const {},
    CancelToken? cancelToken,
  }) async =>
      parseScan(await scanRaw(engine, params: params, cancelToken: cancelToken),
          engine);

  Future<void> start(
    String engine, {
    Map<String, dynamic> params = const {},
    Duration? timeout,
    CancelToken? cancelToken,
  }) async {
    await call('start',
        engine: engine,
        params: params,
        timeout: timeout,
        cancelToken: cancelToken);
  }

  /// Real traffic through the tunnel; returns measured ping in ms.
  Future<int> probeTraffic(
    String engine, {
    Map<String, dynamic> params = const {},
    CancelToken? cancelToken,
    Duration? timeout,
  }) async {
    final raw = await call('probeTraffic',
        engine: engine,
        params: params,
        cancelToken: cancelToken,
        timeout: timeout);
    if (raw is num) return raw.toInt();
    final map = _asMap(raw, 'probeTraffic', engine);
    return _asInt(map['pingMs'], 'pingMs', 'probeTraffic', engine);
  }

  /// Exit proof through THIS engine's own path. If the native side echoes
  /// an `engine` field it must match — a proof measured through another
  /// engine's SOCKS (the 2026-12-16 bug) is rejected as a bad response.
  Future<ExitProof> proveExit(
    String engine, {
    Map<String, dynamic> params = const {},
    CancelToken? cancelToken,
  }) async {
    final raw = await call('proveExit',
        engine: engine,
        params: {'proofPath': 'own', ...params},
        cancelToken: cancelToken);
    final map = _asMap(raw, 'proveExit', engine);
    final echoed = map['engine']?.toString();
    if (echoed != null && echoed != engine) {
      throw EngineException(EngineErrorCode.badResponse,
          'proveExit for $engine was answered by $echoed; '
          'exit proof must use the engine\'s own path');
    }
    return ExitProof(
      ip: map['ip']?.toString(),
      country: map['country']?.toString().toUpperCase(),
    );
  }

  Future<void> startTun(
    String engine, {
    Map<String, dynamic> params = const {},
    CancelToken? cancelToken,
  }) async {
    await call('startTun',
        engine: engine, params: params, cancelToken: cancelToken);
  }

  /// Post-TUN domain proof through the engine's own SOCKS; returns
  /// measured ping in ms. Runs after startTun, before connected.
  Future<int> probeThroughTun(
    String engine, {
    Map<String, dynamic> params = const {},
    CancelToken? cancelToken,
  }) async {
    final raw = await call('probeThroughTun',
        engine: engine, params: params, cancelToken: cancelToken);
    if (raw is num) return raw.toInt();
    final map = _asMap(raw, 'probeThroughTun', engine);
    return _asInt(map['pingMs'], 'pingMs', 'probeThroughTun', engine);
  }

  /// Real download speed (Mbps) through the engine's own SOCKS.
  /// Null when the native engine cannot measure it; failures throw
  /// and the caller treats speed as unknown, never as a rejection.
  Future<double?> probeSpeed(
    String engine, {
    Map<String, dynamic> params = const {},
    CancelToken? cancelToken,
  }) async {
    final raw = await call('probeSpeed',
        engine: engine, params: params, cancelToken: cancelToken);
    if (raw is num) return raw.toDouble();
    final map = _asMap(raw, 'probeSpeed', engine);
    final mbps = map['mbps'];
    return mbps is num ? mbps.toDouble() : null;
  }

  /// Android VPN consent (VpnService.prepare). True on Windows / when
  /// already granted; honest false on denial or missing native side.
  Future<bool> requestVpnConsent() async {
    try {
      final r = await _invoker('requestVpnConsent', <String, dynamic>{});
      return r == true;
    } on MissingPluginException {
      return false;
    } on PlatformException {
      return false;
    }
  }

  /// Persistent native connection state (survives Activity recreation /
  /// returning to the app). Null when the native side cannot answer.
  Future<Map<String, dynamic>?> connectionStatus() async {
    try {
      final raw = await _invoker('connectionStatus', <String, dynamic>{});
      if (raw is Map) {
        return raw.map((k, v) => MapEntry(k.toString(), v));
      }
      return null;
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  Future<void> stop(
    String engine, {
    Map<String, dynamic> params = const {},
  }) async {
    await call('stop', engine: engine, params: params);
  }
}

