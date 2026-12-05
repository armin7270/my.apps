package com.tipstopnetwork.desktop.core

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Optional system-wide TUN frontend, modelled on UAC-SNI-Spoofer-Windows
 * 1.1.3's sing-box TUN mode (upstream sing-box 1.13.14, SHA-256 pinned in
 * CI — see the Track A report):
 *
 *   all apps → sing-box TUN (auto_route) → SOCKS → the active engine
 *
 * Instead of the Windows system proxy (which only proxy-aware apps honor),
 * a Wintun interface captures TCP + UDP for the whole machine. Design
 * points copied from the reference implementation:
 *  - DNS is hijacked into the tunnel and resolved through the proxy
 *    (tcp 1.1.1.1 with detour=proxy), strategy ipv4_only.
 *  - ICMP goes DIRECT, so `ping` keeps showing real latency — ICMP cannot
 *    travel over SOCKS anyway (their FAQ calls this out explicitly).
 *  - The engine core processes themselves are routed direct by process
 *    name, so the tunnel can never loop through itself; the user's
 *    app-bypass processes get the same direct treatment.
 *  - Private/LAN destinations stay direct.
 *  - Iranian destinations need no rule here: they exit via the engine's
 *    SOCKS, and the engine layer (Xray routing) already sends them direct.
 *
 * TUN requires administrator rights (Wintun + route changes). Unlike the
 * reference app — which runs the whole UI elevated — we only check and
 * fail with a clear bilingual message; run the app as administrator to
 * use TUN mode. sing-box runs as a normal child process of the app, so
 * quitting the app removes the interface and routes with it.
 */
object TunFrontend {
    private val json = Json { prettyPrint = true }

    @Volatile
    private var proc: CoreProcess? = null

    val isRunning: Boolean get() = proc?.isAlive == true

    /** Engine/helper binaries whose own traffic must never be re-captured. */
    private val protectedProcesses = listOf(
        "sing-box.exe", "xray.exe", "uac-psiphon.exe", "psiphon-tunnel-core.exe",
        "geph5-client.exe", "foxybox.exe", "ciadpi.exe", "tor.exe", "lyrebird.exe",
    )

    /** True when the current process token is elevated (Windows only). */
    fun isAdmin(): Boolean = runCatching {
        // `net session` succeeds (exit 0) only for administrators.
        val p = ProcessBuilder("net.exe", "session")
            .redirectErrorStream(true)
            .start()
        p.inputStream.readBytes()
        p.waitFor() == 0
    }.getOrDefault(false)

    fun buildConfig(socksPort: Int, bypassProcesses: List<String>): String {
        val bypass = bypassProcesses
            .map { it.substringAfterLast('\\').substringAfterLast('/').trim() }
            .filter { it.isNotEmpty() && it.lowercase() !in protectedProcesses.map { p -> p.lowercase() } }
            .distinctBy { it.lowercase() }
        val cfg = buildJsonObject {
            putJsonObject("log") { put("level", "warn"); put("timestamp", true) }
            putJsonObject("dns") {
                putJsonArray("servers") {
                    add(buildJsonObject {
                        put("type", "tcp"); put("tag", "remote-dns")
                        put("server", "1.1.1.1"); put("server_port", 53); put("detour", "proxy")
                    })
                }
                put("final", "remote-dns")
                put("strategy", "ipv4_only")
            }
            putJsonArray("inbounds") {
                add(buildJsonObject {
                    put("type", "tun"); put("tag", "tun-in")
                    put("interface_name", "TipsTopNetwork")
                    putJsonArray("address") {
                        add(JsonPrimitive("172.19.0.1/30")); add(JsonPrimitive("fdfe:dcba:9876::1/126"))
                    }
                    put("mtu", 1400)
                    put("auto_route", true)
                    put("strict_route", true)
                    put("stack", "mixed")
                })
            }
            putJsonArray("outbounds") {
                add(buildJsonObject {
                    put("type", "socks"); put("tag", "proxy")
                    put("server", "127.0.0.1"); put("server_port", socksPort); put("version", "5")
                })
                add(buildJsonObject { put("type", "direct"); put("tag", "direct") })
            }
            putJsonObject("route") {
                put("auto_detect_interface", true)
                putJsonArray("rules") {
                    // DNS into the tunnel (resolved via the proxy detour).
                    add(buildJsonObject { put("port", 53); put("action", "hijack-dns") })
                    // Ping stays direct so CMD shows real latency.
                    add(buildJsonObject {
                        put("network", "icmp"); put("action", "route"); put("outbound", "direct")
                    })
                    // Engine cores dial the internet themselves — no loop.
                    add(buildJsonObject {
                        putJsonArray("process_name") { protectedProcesses.forEach { add(JsonPrimitive(it)) } }
                        put("action", "route"); put("outbound", "direct")
                    })
                    if (bypass.isNotEmpty()) {
                        add(buildJsonObject {
                            putJsonArray("process_name") { bypass.forEach { add(JsonPrimitive(it)) } }
                            put("action", "route"); put("outbound", "direct")
                        })
                    }
                    add(buildJsonObject {
                        put("ip_is_private", true); put("action", "route"); put("outbound", "direct")
                    })
                }
                put("final", "proxy")
            }
        }
        return json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), cfg)
    }

    /**
     * Start the TUN frontend in front of an already-verified engine SOCKS
     * on [socksPort]. Throws with a user-readable message on any failure;
     * the caller (ConnectionManager) treats that as a failed connect and
     * tears the engine session down, leaving no proxy/TUN state behind.
     */
    suspend fun start(socksPort: Int, bypassProcesses: List<String>) {
        stop()
        val exe = runCatching { CorePaths.extractCore("sing-box.exe") }.getOrNull()
            ?: throw IllegalStateException(
                "TUN mode needs sing-box.exe, which is not bundled in this build. Reinstall TipsTopNetwork " +
                    "from the latest CI build, or turn TUN mode off in Settings (system-proxy mode). " +
                    "/ حالت TUN به sing-box.exe نیاز دارد که در این بیلد نیست."
            )
        // sing-box.exe loads libcronet.dll from its own folder when present.
        runCatching { CorePaths.extractCore("libcronet.dll") }
        if (!isAdmin()) {
            throw IllegalStateException(
                "TUN mode needs administrator rights (virtual adapter + routes). Restart TipsTopNetwork " +
                    "as administrator, or turn TUN mode off in Settings to use the system proxy instead. " +
                    "/ حالت TUN به دسترسی مدیر نیاز دارد؛ برنامه را به‌صورت Run as administrator اجرا کنید."
            )
        }
        val cfgFile = File(CorePaths.runDir, "tun.json")
        cfgFile.writeText(buildConfig(socksPort, bypassProcesses))
        // Config validation first, like the reference app — a bad config
        // must fail here with sing-box's own words, not as a dead adapter.
        val check = withContext(Dispatchers.IO) {
            runCatching {
                val p = ProcessBuilder(exe.absolutePath, "check", "-c", cfgFile.absolutePath)
                    .directory(CorePaths.coresDir)
                    .redirectErrorStream(true)
                    .start()
                val out = p.inputStream.bufferedReader().readText()
                p.waitFor() to out
            }.getOrNull()
        }
        if (check != null && check.first != 0) {
            throw IllegalStateException("sing-box rejected the TUN config: ${check.second.takeLast(600)}")
        }
        val p = ProcessRunner.start("sing-box-tun", exe, listOf("run", "-c", cfgFile.absolutePath), CorePaths.coresDir)
        proc = p
        delay(2_500)
        if (!p.isAlive) {
            proc = null
            throw IllegalStateException(
                "sing-box TUN exited immediately. Core log tail:\n${p.tail.takeLast(800)}"
            )
        }
    }

    fun stop() {
        proc?.let { runCatching { it.stop() } }
        proc = null
    }
}
