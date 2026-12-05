package com.tipstopnetwork.desktop.engines

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.tipstopnetwork.desktop.core.CorePaths
import com.tipstopnetwork.desktop.core.CoreProcess
import com.tipstopnetwork.desktop.core.ProcessRunner
import com.tipstopnetwork.desktop.core.ProxyVerifier
import com.tipstopnetwork.desktop.core.SocksHealth
import com.tipstopnetwork.desktop.model.DesktopEngine
import com.tipstopnetwork.desktop.store.AppStore

/**
 * Engine 2 — Tor + WebTunnel. Uses the Tor Expert Bundle binaries
 * (tor.exe + lyrebird.exe, which implements webtunnel/obfs4/snowflake),
 * exactly the desktop counterpart of the Android app's bundled Tor.
 * The system proxy points at Tor's SOCKS port. Tor's SOCKS listener opens
 * long before bootstrap completes, so "connected" is only declared after
 * bootstrap reaches 100% AND a real request has passed through Tor
 * (see awaitBootstrapAndVerify).
 */
class TorEngineController : EngineController(DesktopEngine.TOR_WEBTUNNEL) {
    override suspend fun connect(): EngineSession {
        val st = AppStore.state
        CorePaths.extractBundle("tor/")
        val torExe = CorePaths.extractCore("tor/tor.exe")
        val lyrebird = runCatching { CorePaths.extractCore("tor/lyrebird.exe") }.getOrNull()
        runCatching { CorePaths.extractCore("tor/geoip") }
        runCatching { CorePaths.extractCore("tor/geoip6") }

        val dataDir = File(CorePaths.dataDir, "tor-data").apply { mkdirs() }
        val torrc = File(CorePaths.runDir, "torrc")
        val bridges = st.torBridges.lines().map { it.trim() }.filter { it.isNotEmpty() }
            .map { rewriteIpv6Placeholder(it) }
        val useBridges = st.torUseBridges && bridges.isNotEmpty()
        // Android TorFragmentProxy: fragment the PT's first TLS record so the
        // WebTunnel ClientHello crosses DPI in 5-byte pieces (mode auto).
        val fragmentProxy = if (useBridges) TorFragmentProxy.start() else null
        torrc.writeText(buildString {
            appendLine("SocksPort 127.0.0.1:$socksPort IsolateDestAddr")
            appendLine("DataDirectory ${dataDir.absolutePath.replace('\\', '/')}")
            appendLine("RunAsDaemon 0")
            appendLine("ClientOnly 1")
            appendLine("AvoidDiskWrites 0")
            appendLine("GeoIPFile ${File(CorePaths.coresDir, "tor/geoip").absolutePath.replace('\\', '/')}")
            appendLine("GeoIPv6File ${File(CorePaths.coresDir, "tor/geoip6").absolutePath.replace('\\', '/')}")
            appendLine("Log notice file ${File(CorePaths.logsDir, "tor-internal.log").absolutePath.replace('\\', '/')}")
            // Also log to stdout: CoreProcess captures it, and the bootstrap
            // percentage is parsed from it to drive the CONNECTING stage.
            appendLine("Log notice stdout")
            appendLine("SafeLogging 1")
            appendLine("DormantCanceledByStartup 1")
            appendLine("DormantClientTimeout 20 minutes")
            appendLine("LearnCircuitBuildTimeout 1")
            appendLine("CircuitBuildTimeout 30")
            appendLine("KeepalivePeriod 60")
            appendLine("ConfluxEnabled 1")
            appendLine("ReducedConnectionPadding 1")
            appendLine("FetchDirInfoEarly 1")
            appendLine("FetchDirInfoExtraEarly 1")
            appendLine("FetchUselessDescriptors 0")
            appendLine("DownloadExtraInfo 0")
            appendLine("ClientUseIPv6 0")
            if (useBridges) {
                appendLine("UseBridges 1")
                appendLine("UpdateBridgesFromAuthority 0")
                appendLine("AssumeReachable 1")
                if (lyrebird != null) {
                    appendLine("ClientTransportPlugin webtunnel,obfs4,snowflake,meek_lite exec ${lyrebird.absolutePath.replace('\\', '/')}")
                }
                if (fragmentProxy != null) {
                    appendLine("Socks5Proxy 127.0.0.1:${fragmentProxy.port}")
                }
                bridges.forEach { appendLine("Bridge $it") }
            }
        })
        val proc = ProcessRunner.start(
            tag = "tor",
            exe = torExe,
            args = listOf("-f", torrc.absolutePath),
            workDir = File(CorePaths.coresDir, "tor"),
        )
        try {
            val ok = SocksHealth.awaitSocks(socksPort, timeoutMs = 30_000, proc = proc)
            if (!ok) {
                val tail = proc.tail.takeLast(1200)
                fail(
                    "Tor did not start listening on port $socksPort." +
                        " / تور روی پورت $socksPort شروع به کار نکرد." +
                        if (tail.isNotBlank()) "\nTor log tail:\n$tail" else ""
                )
            }
            awaitBootstrapAndVerify(proc, useBridges)
        } catch (e: Exception) {
            // A failed Tor connect must leave nothing running behind it.
            proc.stop()
            fragmentProxy?.stop()
            throw e
        }
        return EngineSession(engine, socksPort, listOf(proc), onStop = { fragmentProxy?.stop() })
    }

    /**
     * Tor opens its SOCKS listener almost immediately — long before it can
     * carry any traffic. (The old code declared CONNECTED at exactly that
     * point, which is how the app could show "Connected via Tor" with a
     * dead tunnel.) Now the connect only completes after:
     *   1. tor's own notices report "Bootstrapped 100%", with the live
     *      percentage surfaced as the CONNECTING stage, and
     *   2. a real request through the SOCKS port succeeds — for Tor the
     *      fallback endpoint also proves the traffic exits via Tor.
     * A bootstrap whose percentage stops moving for [BOOTSTRAP_STALL_MS]
     * fails fast with a "bridge likely unreachable/blocked" message
     * instead of hanging until the overall budget expires.
     */
    private suspend fun awaitBootstrapAndVerify(proc: CoreProcess, useBridges: Boolean) {
        val deadline = System.currentTimeMillis() + BOOTSTRAP_BUDGET_MS
        val checker = ProxyVerifier.Checker(socksPort, attemptTimeoutMs = 8_000)
        var maxPct = 0
        var lastPct = -1
        var lastProgressAt = System.currentTimeMillis()
        stage(
            if (useBridges) "Tor bootstrap 0% — connecting to WebTunnel bridge…"
            else "Tor bootstrap 0% — connecting to the Tor network…"
        )
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) {
                fail("Tor exited while connecting.\nTor log tail:\n${proc.tail.takeLast(1200)}")
            }
            val now = System.currentTimeMillis()
            val pct = parseBootstrapPercent(proc.tail)
            if (pct != null && pct > maxPct) {
                maxPct = pct
                lastProgressAt = now
            }
            if (pct != null && pct != lastPct) {
                lastPct = pct
                if (pct < 100) {
                    stage(
                        if (useBridges) "Tor bootstrap $pct% — connecting to WebTunnel bridge…"
                        else "Tor bootstrap $pct% — connecting to the Tor network…"
                    )
                }
            }
            if (maxPct >= 100) {
                stage("Tor bootstrap 100% — verifying real traffic through Tor…")
                val ok = withContext(Dispatchers.IO) { checker.checkAny(ProxyVerifier.TOR) }
                if (ok) return
            } else if (now - lastProgressAt >= BOOTSTRAP_STALL_MS) {
                fail(
                    "Tor bootstrap stalled at $maxPct% — the " +
                        (if (useBridges) "WebTunnel bridge" else "Tor network") +
                        " is likely unreachable or blocked. Check your internet connection" +
                        (if (useBridges) ", verify the bridge lines on the Tor page," else "") +
                        " then retry or switch engine. " +
                        "/ بوت‌استرپ تور روی $maxPct٪ متوقف شد — احتمالاً " +
                        (if (useBridges) "پل WebTunnel" else "شبکه تور") +
                        " در دسترس نیست یا مسدود شده است؛ اتصال اینترنت را بررسی کنید و دوباره تلاش کنید یا موتور دیگری انتخاب کنید."
                )
            }
            delay(800)
        }
        fail(
            "Tor reached $maxPct% bootstrap but traffic through it could not be verified in time — the network is likely blocking Tor. Retry or switch engine. " +
                "/ تور به $maxPct٪ رسید اما عبور ترافیک از آن در مهلت مقرر تأیید نشد — احتمالاً شبکه تور را مسدود کرده است؛ دوباره تلاش کنید یا موتور دیگری انتخاب کنید." +
                "\nTor log tail:\n${proc.tail.takeLast(1200)}"
        )
    }

    private fun parseBootstrapPercent(tail: String): Int? =
        BOOTSTRAP_REGEX.findAll(tail).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    companion object {
        /** Total budget for bootstrap + through-Tor verification. */
        private const val BOOTSTRAP_BUDGET_MS = 150_000L

        /** No bootstrap progress for this long (below 100%) = stalled. */
        private const val BOOTSTRAP_STALL_MS = 45_000L

        private val BOOTSTRAP_REGEX = Regex("""Bootstrapped (\d+)%""")

        /**
         * Android WebTunnelBridge.ipv4PlaceholderLine: bundled bridges carry
         * an RFC-3849 IPv6 placeholder address; Tor prefers IPv6 and fails on
         * IPv4-only networks, so the placeholder is rewritten to a
         * hash-derived TEST-NET-1 (192.0.2.0/24) address — WebTunnel actually
         * dials the url= host over HTTPS anyway.
         */
        fun rewriteIpv6Placeholder(line: String): String {
            val m = Regex("""^(webtunnel)\s+\[[0-9a-fA-F:]+\]:(\d+)\s+(.*)$""").find(line) ?: return line
            val hash = (line.hashCode() and 0x7fffffff) % 254 + 1
            return "${m.groupValues[1]} 192.0.2.$hash:${m.groupValues[2]} ${m.groupValues[3]}"
        }
    }
}

/**
 * Minimal SOCKS5 CONNECT proxy that fragments the client's first flight
 * (the pluggable transport's TLS ClientHello) into 5-byte writes — the
 * desktop equivalent of Android's TorFragmentProxy (defaults: packet
 * tlshello, length 5, delay 0, mode auto). Everything after the first
 * flight is relayed untouched.
 */
class TorFragmentProxy private constructor(private val server: java.net.ServerSocket) {
    val port: Int get() = server.localPort
    @Volatile private var running = true

    fun stop() {
        running = false
        runCatching { server.close() }
    }

    private fun handle(client: java.net.Socket) {
        client.use { c ->
            val cin = c.getInputStream(); val cout = c.getOutputStream()
            // Greeting: VER, NMETHODS, METHODS…
            val ver = cin.read(); val nMethods = cin.read()
            if (ver != 5 || nMethods < 0) return
            val methods = ByteArray(nMethods); var off = 0
            while (off < nMethods) { val n = cin.read(methods, off, nMethods - off); if (n < 0) return; off += n }
            cout.write(byteArrayOf(0x05, 0x00)); cout.flush()
            // Request: VER CMD RSV ATYP …
            val head = ByteArray(4)
            off = 0
            while (off < 4) { val n = cin.read(head, off, 4 - off); if (n < 0) return; off += n }
            if (head[1] != 0x01.toByte()) return // CONNECT only
            val host: String
            val port: Int
            when (head[3].toInt()) {
                0x01 -> {
                    val b = ByteArray(6); off = 0
                    while (off < 6) { val n = cin.read(b, off, 6 - off); if (n < 0) return; off += n }
                    host = "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}.${b[3].toInt() and 0xFF}"
                    port = ((b[4].toInt() and 0xFF) shl 8) or (b[5].toInt() and 0xFF)
                }
                0x03 -> {
                    val len = cin.read(); if (len < 0) return
                    val b = ByteArray(len + 2); off = 0
                    while (off < len + 2) { val n = cin.read(b, off, len + 2 - off); if (n < 0) return; off += n }
                    host = String(b, 0, len, Charsets.US_ASCII)
                    port = ((b[len].toInt() and 0xFF) shl 8) or (b[len + 1].toInt() and 0xFF)
                }
                else -> return
            }
            val target = java.net.Socket()
            target.connect(java.net.InetSocketAddress(host, port), 15_000)
            target.use { t ->
                val tin = t.getInputStream(); val tout = t.getOutputStream()
                cout.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0)); cout.flush()
                val down = Thread({
                    runCatching { tin.copyTo(cout); cout.flush() }
                    runCatching { c.close() }
                }, "torfrag-down").apply { isDaemon = true }
                down.start()
                // First flight: buffer briefly, then write in 5-byte chunks.
                val first = ByteArray(16384)
                var firstLen = 0
                c.soTimeout = 300
                try {
                    while (firstLen < first.size) {
                        val n = cin.read(first, firstLen, first.size - firstLen)
                        if (n < 0) break
                        firstLen += n
                        if (cin.available() == 0) break
                    }
                } catch (e: java.net.SocketTimeoutException) {
                    // whatever arrived is the first flight
                }
                c.soTimeout = 0
                var written = 0
                while (written < firstLen) {
                    val n = minOf(5, firstLen - written)
                    tout.write(first, written, n); tout.flush()
                    written += n
                }
                runCatching { cin.copyTo(tout); tout.flush() }
            }
        }
    }

    companion object {
        fun start(): TorFragmentProxy {
            val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
            val proxy = TorFragmentProxy(server)
            Thread({
                while (proxy.running) {
                    try {
                        val client = server.accept()
                        Thread({ runCatching { proxy.handle(client) } }, "torfrag-conn").apply { isDaemon = true }.start()
                    } catch (e: Exception) {
                        if (!proxy.running) break
                    }
                }
            }, "torfrag-accept").apply { isDaemon = true }.start()
            return proxy
        }
    }
}
