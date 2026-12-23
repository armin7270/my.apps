package ir.tipstopnetwork.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MethodChannel 'tipstopnetwork/engine' dispatcher.
 *
 * Methods: scan / start / probeTraffic / proveExit / startTun / stop.
 * Full wire contract: docs/NATIVE-BRIDGE.md.
 *
 * Honesty rules enforced here:
 *  - An engine that is not registered in [EngineRegistry] (core not wired
 *    yet) fails every phase with code NOT_IMPLEMENTED and a real reason.
 *    It never returns a fabricated scan/ping/exit/TUN success.
 *  - The single exception is stop(): cleanup is idempotent by contract,
 *    so stopping a never-started/unregistered engine is a truthful
 *    no-op success ({stopped: true, wasRunning: false}).
 *  - Timeouts and cancellation abort the phase, call engine.stop() for
 *    cleanup, and surface TIMEOUT / CANCELLED — never a late success.
 *
 * Threading: phases run on a background executor (scan/start/probe block);
 * results are posted back on the main thread as MethodChannel requires.
 */
class EngineChannelHandler(
    private val context: Context,
) : MethodChannel.MethodCallHandler {

    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "tipstopnetwork-engine").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    /** requestId -> cancel flag, for in-flight phase calls. */
    private val inFlight = ConcurrentHashMap<String, AtomicBoolean>()

    /** Engines currently started (for truthful wasRunning on stop). */
    private val running = ConcurrentHashMap.newKeySet<String>()

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "scan", "start", "probeTraffic", "proveExit", "startTun",
            "probeThroughTun", "probeSpeed" ->
                runPhase(call, result)
            "stop" -> stopEngine(call, result)
            "connectionStatus" -> result.success(ConnectionState.snapshot(context))
            // Theme mode (Settings only): null = no saved choice, and
            // the Dart side then defaults to light, never to system.
            "getThemeMode" -> result.success(
                context.getSharedPreferences("tipstopnetwork_ui", Context.MODE_PRIVATE)
                    .getString("theme_mode", null))
            "setThemeMode" -> {
                val mode = call.argument<String>("mode")
                if (mode in setOf("system", "light", "dark", "black")) {
                    context.getSharedPreferences("tipstopnetwork_ui", Context.MODE_PRIVATE)
                        .edit().putString("theme_mode", mode).apply()
                    result.success(true)
                } else {
                    result.error("INVALID_ARGUMENT", "unknown theme mode", null)
                }
            }
            // UI language: null = no saved choice, Dart defaults
            // to Persian. Saved choice survives restarts (3.0.26).
            "getLanguage" -> result.success(
                context.getSharedPreferences("tipstopnetwork_ui", Context.MODE_PRIVATE)
                    .getString("language", null))
            "setLanguage" -> {
                val lang = call.argument<String>("lang")
                if (lang in setOf("fa", "en")) {
                    context.getSharedPreferences("tipstopnetwork_ui", Context.MODE_PRIVATE)
                        .edit().putString("language", lang).apply()
                    result.success(true)
                } else {
                    result.error("INVALID_ARGUMENT", "unknown language", null)
                }
            }
            else -> result.notImplemented()
        }
    }

    fun dispose() {
        executor.shutdownNow()
    }

    // ------------------------------------------------------------------

    private fun runPhase(call: MethodCall, result: MethodChannel.Result) {
        val engineName = call.argument<String>("engine")
        if (engineName.isNullOrBlank()) {
            result.error("INVALID_ARGUMENT", "missing 'engine'", null)
            return
        }
        val engine = EngineRegistry.get(engineName)
        if (engine == null) {
            // Honest failure: the core is not wired into the redesign yet.
            result.error(
                "NOT_IMPLEMENTED",
                "engine '$engineName' is not wired yet " +
                    "(registered: ${EngineRegistry.registeredNames().sorted()})",
                mapOf("engine" to engineName, "phase" to call.method),
            )
            return
        }

        val timeoutMs = (call.argument<Number>("timeoutMs")?.toLong()
            ?: DEFAULT_TIMEOUT_MS).coerceIn(1_000L, MAX_TIMEOUT_MS)
        val requestId = call.argument<String>("requestId")
            ?: "$engineName:${call.method}:${System.nanoTime()}"
        val cancelled = AtomicBoolean(false)
        inFlight[requestId] = cancelled

        // Dart sends phase params nested under "params" (NativeBridge);
        // top-level keys are engine/timeoutMs/requestId. Reading lock/
        // selected from the top level silently dropped the country
        // lock before it ever reached a native engine.
        @Suppress("UNCHECKED_CAST")
        val params = call.argument<Map<String, Any?>>("params") ?: emptyMap()
        val future: Future<Any?> = executor.submit<Any?> {
            when (call.method) {
                "scan" -> engine.scan(
                    lock = params["lock"] as? String,
                    timeoutMs = timeoutMs,
                    cancelled = cancelled::get,
                )
                "start" -> {
                    engine.start(
                        selected = params["selected"] as? String,
                        timeoutMs = timeoutMs,
                        cancelled = cancelled::get,
                    )
                    running.add(engineName)
                    mapOf("started" to true)
                }
                "probeTraffic" -> mapOf(
                    "pingMs" to engine.probeTraffic(timeoutMs, cancelled::get),
                )
                "proveExit" -> engine.proveExit(timeoutMs, cancelled::get)
                "probeThroughTun" -> mapOf(
                    "pingMs" to engine.probeThroughTun(timeoutMs, cancelled::get),
                )
                "probeSpeed" -> mapOf(
                    "mbps" to engine.probeSpeed(timeoutMs, cancelled::get),
                )
                "startTun" -> {
                    engine.startTun(
                        mtu = (params["mtu"] as? Number)?.toInt() ?: DEFAULT_MTU,
                        dns = (params["dns"] as? List<*>)?.filterIsInstance<String>()
                            ?: DEFAULT_DNS,
                        timeoutMs = timeoutMs,
                        cancelled = cancelled::get,
                    )
                    mapOf("tunStarted" to true)
                }
                else -> throw EngineException("INVALID_ARGUMENT", "unknown phase")
            }
        }

        // Watchdog on a second thread so the platform thread never blocks.
        executor.execute {
            try {
                val value = future.get(timeoutMs, TimeUnit.MILLISECONDS)
                if (cancelled.get()) {
                    cleanup(engine, engineName)
                    postError(result, "CANCELLED", "phase '${call.method}' cancelled")
                } else {
                    postSuccess(result, value)
                }
            } catch (e: TimeoutException) {
                cancelled.set(true)
                future.cancel(true)
                cleanup(engine, engineName)
                postError(
                    result, "TIMEOUT",
                    "phase '${call.method}' for '$engineName' exceeded ${timeoutMs}ms",
                )
            } catch (e: Exception) {
                val cause = e.cause ?: e
                if (cancelled.get()) {
                    cleanup(engine, engineName)
                    postError(result, "CANCELLED", "phase '${call.method}' cancelled")
                } else if (cause is EngineException) {
                    postError(result, cause.code, cause.message ?: cause.code)
                } else {
                    postError(
                        result, "INTERNAL",
                        "${cause.javaClass.simpleName}: ${cause.message}",
                    )
                }
            } finally {
                inFlight.remove(requestId)
            }
        }
    }

    private fun stopEngine(call: MethodCall, result: MethodChannel.Result) {
        val engineName = call.argument<String>("engine")
        if (engineName.isNullOrBlank()) {
            result.error("INVALID_ARGUMENT", "missing 'engine'", null)
            return
        }
        // Cancel every in-flight phase of this engine first (race losers,
        // user cancel), then idempotent cleanup. Unregistered engine:
        // nothing ever started, so a no-op success is the truth.
        inFlight.keys
            .filter { it.startsWith("$engineName:") }
            .forEach { inFlight[it]?.set(true) }
        val wasRunning = running.remove(engineName)
        val engine = EngineRegistry.get(engineName)
        if (engine == null) {
            result.success(mapOf("stopped" to true, "wasRunning" to false))
            return
        }
        executor.execute {
            try {
                engine.stop()
                postSuccess(
                    result,
                    mapOf("stopped" to true, "wasRunning" to wasRunning),
                )
            } catch (e: Exception) {
                // Cleanup failure is reported, never hidden.
                postError(
                    result, "CLEANUP_FAILED",
                    "stop '$engineName': ${e.javaClass.simpleName}: ${e.message}",
                )
            }
        }
    }

    private fun cleanup(engine: NativeEngine, engineName: String) {
        running.remove(engineName)
        try {
            engine.stop()
        } catch (_: Exception) {
            // The phase already failed with its real reason; a secondary
            // cleanup error must not mask it. stop() itself reports
            // CLEANUP_FAILED when called directly.
        }
    }

    private fun postSuccess(result: MethodChannel.Result, value: Any?) {
        mainHandler.post { result.success(value) }
    }

    private fun postError(result: MethodChannel.Result, code: String, message: String) {
        mainHandler.post { result.error(code, message, null) }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 60_000L
        const val MAX_TIMEOUT_MS = 300_000L
        const val DEFAULT_MTU = 1500
        val DEFAULT_DNS = listOf("1.1.1.1", "8.8.8.8")
    }
}
