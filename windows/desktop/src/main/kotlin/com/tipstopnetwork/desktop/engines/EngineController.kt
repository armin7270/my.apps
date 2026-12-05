package com.tipstopnetwork.desktop.engines

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import com.tipstopnetwork.desktop.core.CorePaths
import com.tipstopnetwork.desktop.core.CoreProcess
import com.tipstopnetwork.desktop.core.ProcessRunner
import com.tipstopnetwork.desktop.core.SocksHealth
import com.tipstopnetwork.desktop.model.DesktopEngine
import com.tipstopnetwork.desktop.store.AppStore

/** A live engine connection: one or more core processes + the local SOCKS port they serve. */
class EngineSession(
    val engine: DesktopEngine,
    val socksPort: Int,
    val processes: List<CoreProcess>,
    private val onStop: () -> Unit = {},
) {
    @Volatile var startedAtMs: Long = System.currentTimeMillis()

    fun stop() {
        runCatching { onStop() }
        processes.forEach { runCatching { it.stop() } }
    }

    val anyAlive: Boolean get() = processes.any { it.isAlive }
    fun logTail(): String = processes.lastOrNull()?.tail.orEmpty()
}

abstract class EngineController(val engine: DesktopEngine) {
    /** The single local SOCKS port every engine serves (system proxy target). */
    protected val socksPort: Int get() = AppStore.state.socksPort

    /** Start the engine; returns when its SOCKS port answers. Throws with a user-readable message on failure. */
    abstract suspend fun connect(): EngineSession

    protected fun fail(msg: String): Nothing = throw EngineException(msg)

    class EngineException(message: String) : Exception(message)
}

/** Shared helper for the four Xray-powered engines (Xray, WireGuard, UAC PoW, UAC Direct, Foxy-Mozilla WG). */
object XrayRunner {
    private val json = Json { prettyPrint = true }

    suspend fun run(engine: DesktopEngine, tag: String, config: JsonObject, socksPort: Int, timeoutMs: Long = 30_000): EngineSession {
        val exe = CorePaths.extractCore("xray.exe")
        // geoip.dat / geosite.dat must sit next to xray.exe (Xray asset lookup).
        runCatching { CorePaths.extractCore("geoip.dat") }
        runCatching { CorePaths.extractCore("geosite.dat") }
        val cfgFile = File(CorePaths.runDir, "$tag.json")
        cfgFile.writeText(json.encodeToString(JsonObject.serializer(), config))
        val proc = ProcessRunner.start(
            tag = tag,
            exe = exe,
            args = listOf("run", "-config", cfgFile.absolutePath),
            workDir = CorePaths.coresDir,
        )
        val ok = SocksHealth.awaitSocks(socksPort, timeoutMs, proc)
        if (!ok) {
            val tail = proc.tail.takeLast(1200)
            proc.stop()
            throw EngineController.EngineException(
                "xray.exe did not open SOCKS port $socksPort." +
                    if (tail.isNotBlank()) "\nCore log tail:\n$tail" else ""
            )
        }
        return EngineSession(
            engine = engine,
            socksPort = socksPort,
            processes = listOf(proc),
            onStop = { runCatching { cfgFile.delete() } },
        )
    }

    /** Pre-resolve a hostname to an IP (Android does this for WG endpoints to avoid a DNS deadlock). */
    suspend fun resolveHost(host: String): String = withContext(Dispatchers.IO) {
        runCatching { java.net.InetAddress.getByName(host).hostAddress }.getOrDefault(host)
    }
}
