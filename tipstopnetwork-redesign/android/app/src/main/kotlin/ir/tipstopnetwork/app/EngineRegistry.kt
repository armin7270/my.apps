package ir.tipstopnetwork.app

/**
 * Registry of native engine cores behind the unified contract.
 *
 * Contract (identical on Android and Windows, see docs/NATIVE-BRIDGE.md):
 *   scan -> start -> probeTraffic -> proveExit -> startTun -> connected
 * "Connected" is decided by the Dart orchestrator only after every phase
 * succeeded; a native engine NEVER reports connected by itself.
 *
 * Error/cancel/cleanup contract for every implementation:
 *  - Failures are thrown as [EngineException] with a stable machine code
 *    and the REAL reason as the message. Never fake success, never return
 *    a placeholder IP/country/ping.
 *  - [NativeEngine.stop] is idempotent and must release every resource
 *    (sockets, processes, TUN fd, temp files) even after a failed start,
 *    a timeout, or a cancellation. Calling stop twice is a no-op success.
 *  - Cancellation: the handler sets the per-request cancel flag and calls
 *    stop(); long phases (scan/start/probe) must poll the flag / respond
 *    to thread interruption and abort promptly with code CANCELLED.
 *  - proveExit must measure through THIS engine's own path only (its own
 *    SOCKS/route), never through another engine's proxy — that was the
 *    2026-12-16 Xray-SOCKS exit-IP bug. Unknown/'T1' country is returned
 *    as-is; the orchestrator decides it never satisfies a country lock.
 *
 * WHERE THE CURRENT CORES PLUG IN:
 *  - TIP Direct (MASQUE/WARP core, AGPLv3, no "Aether" name in UI):
 *    WIRED as "tip_direct" (DirectEngine + DirectNative JNI bridge +
 *    hev-socks5-tunnel TUN forwarding). Its exit is network-decided;
 *    scan runs visibly (48-candidate 198.x pre-scan) and the selected
 *    peer is direct_preferred_peer only — forced_peer must NOT come
 *    back. The .so files are packaged by CI into jniLibs; absent, start
 *    fails honestly with START_FAILED (see docs/NATIVE-BRIDGE.md).
 *  - Xray: register as "xray" (Panel/SSH configs also ride Xray cores
 *    but register under their own names "panel"/"ssh" so scan, exit
 *    proof and rejection reasons stay attributable per engine).
 *  - TIP PoW (Psiphon core): register as "pow".
 *  - Tor + WebTunnel: register as "tor". Bridges MUST be deduplicated
 *    by address keeping the last fingerprint before torrc is written
 *    (dedupeBridges in engine_contract.dart; same rule natively), and
 *    proveExit retries must request a NEW circuit between attempts.
 *  - Geph: register as "geph".
 * Until a core is registered here, every phase call for it returns an
 * honest NOT_IMPLEMENTED error from the channel handler.
 */
interface NativeEngine {
    /** Stable engine id, e.g. "direct", "xray", "pow", "tor". */
    val name: String

    /**
     * Visible clean IP/config scan. Mandatory for every engine, every
     * network, every operator. Returns checked/total/accepted/selected.
     * accepted == 0 is a normal result, not an exception.
     */
    fun scan(lock: String?, timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?>

    /** Start the core using the scan's selected candidate. */
    fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean)

    /** Real request through THIS tunnel. Returns measured ping in ms. */
    fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int

    /**
     * Exit IP/country through this engine's own path only.
     * Returns mapOf("ip" to String?, "country" to String?).
     */
    fun proveExit(timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?>

    /** Attach the TUN (TipsVpnService) to this engine's route. */
    fun startTun(mtu: Int, dns: List<String>, timeoutMs: Long, cancelled: () -> Boolean)

    /**
     * Post-TUN proof, run AFTER startTun and BEFORE "connected" is
     * declared: a domain CONNECT through this engine's SOCKS — the
     * same resolution+connect path apps take via hev mapdns. The
     * pre-TUN IP-literal probe never exercises DNS/domain CONNECT,
     * so it passed while no app opened (Auto, 2026-12-18). Default
     * falls back to probeTraffic; SOCKS engines override with the
     * domain variant. Returns measured ping ms.
     */
    fun probeThroughTun(timeoutMs: Long, cancelled: () -> Boolean): Int =
        probeTraffic(timeoutMs, cancelled)

    /**
     * Real download speed (Mbps) through THIS engine's own SOCKS,
     * bounded ~2MB / ~8s, for Best-ping country scoring after TUN.
     * Null = not measurable on this engine. Implementations must
     * answer inside the budget: a watchdog timeout stops the
     * engine, which must never happen over a speed sample.
     */
    fun probeSpeed(timeoutMs: Long, cancelled: () -> Boolean): Double? = null

    /** Idempotent cleanup; safe after any failure/cancel, safe twice. */
    fun stop()
}

/** Failure with a stable machine-readable [code] and the real reason. */
class EngineException(val code: String, message: String) : Exception(message)

/**
 * Live engine progress (Tor bootstrap %, bridge scan facts) pushed to
 * Dart as `engineProgress` on the engine channel. Set by MainActivity;
 * engines emit real measured facts only, never fake progress.
 */
object EngineProgress {
    @Volatile var sink: ((String, String) -> Unit)? = null
    fun emit(engine: String, detail: String) {
        runCatching { sink?.invoke(engine, detail) }
    }
}

object EngineRegistry {
    private val engines = mutableMapOf<String, NativeEngine>()

    /**
     * Registration point for real cores, called from MainActivity init.
     * Direct is registered there today; the rest join as they are wired:
     *   EngineRegistry.register(DirectEngine(context))   // MASQUE/WARP (done)
         *   EngineRegistry.register(PowEngine(context))      // Psiphon
     *   EngineRegistry.register(TorEngine(context))      // Tor+WebTunnel
     */
    fun register(engine: NativeEngine) {
        engines[engine.name] = engine
    }

    fun get(name: String): NativeEngine? = engines[name]

    fun registeredNames(): Set<String> = engines.keys.toSet()

    /** Stop every engine (notification Disconnect). Idempotent per engine. */
    fun stopAll() {
        for (engine in engines.values) runCatching { engine.stop() }
    }
}
