package com.tipstopnetwork.desktop.engines

import java.io.File
import com.tipstopnetwork.desktop.core.CorePaths
import com.tipstopnetwork.desktop.core.ProcessRunner
import com.tipstopnetwork.desktop.core.SocksHealth
import com.tipstopnetwork.desktop.model.DesktopEngine
import com.tipstopnetwork.desktop.store.AppStore

/**
 * Engine 2 — Tor + WebTunnel. Uses the Tor Expert Bundle binaries
 * (tor.exe + lyrebird.exe, which implements webtunnel/obfs4/snowflake),
 * exactly the desktop counterpart of the Android app's bundled Tor.
 * The system proxy points at Tor's SOCKS port; bootstrap can take a while,
 * so the health check budget is generous.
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
        val ok = SocksHealth.awaitSocks(socksPort, timeoutMs = 90_000, proc = proc)
        if (!ok) {
            val tail = proc.tail.takeLast(1200)
            proc.stop()
            fail("Tor did not become ready on port $socksPort (bootstrap can be slow; with bridges, check the bridge lines)." +
                if (tail.isNotBlank()) "\nTor log tail:\n$tail" else "")
        }
        return EngineSession(engine, socksPort, listOf(proc), onStop = { fragmentProxy?.stop() })
    }

    companion object {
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
