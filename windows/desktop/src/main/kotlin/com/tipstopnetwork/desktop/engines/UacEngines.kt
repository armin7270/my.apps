package com.tipstopnetwork.desktop.engines

import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import com.tipstopnetwork.desktop.core.CorePaths
import com.tipstopnetwork.desktop.core.ProcessRunner
import com.tipstopnetwork.desktop.core.CoreProcess
import com.tipstopnetwork.desktop.core.ProxyVerifier
import com.tipstopnetwork.desktop.core.SocksHealth
import com.tipstopnetwork.desktop.model.DesktopEngine
import com.tipstopnetwork.desktop.store.AppStore
import com.tipstopnetwork.desktop.xray.WgConfParser
import com.tipstopnetwork.desktop.xray.XrayConfigBuilder

// ───────────────────────────── UAC Direct ─────────────────────────────

/**
 * Engine 4 — UAC Direct, desktop port of engine/direct/DirectXrayConfig.
 *
 * Serverless DPI bypass: freedom outbounds dial the ORIGINAL destination
 * (end-to-end TLS preserved via routeOnly sniffing) and the ClientHello is
 * fragmented by Xray finalmask. The adaptive set of fragment variants is
 * load-balanced by a burstObservatory-driven leastLoad balancer, exactly
 * like Android. The ByeDPI local masks (ciadpi.exe --oob / --tlsrec) join
 * when the binary is bundled (CI fetches it best-effort); without it the
 * engine still runs on the Xray masks alone.
 */
object DirectConfig {
    private fun fragment(packets: String, lengths: List<String>, delays: List<String>, maxSplit: String): JsonObject =
        buildJsonObject {
            put("type", "fragment")
            putJsonObject("settings") {
                put("packets", packets)
                putJsonArray("lengths") { lengths.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("delays") { delays.forEach { add(JsonPrimitive(it)) } }
                put("maxSplit", maxSplit)
            }
        }

    private fun freedom(tag: String, masks: List<JsonObject> = emptyList(), dialerProxy: String? = null, happyEyeballs: Boolean = false): JsonObject =
        buildJsonObject {
            put("tag", tag); put("protocol", "freedom")
            putJsonObject("settings") { put("domainStrategy", "AsIs") }
            if (masks.isNotEmpty() || dialerProxy != null || happyEyeballs) {
                putJsonObject("streamSettings") {
                    if (masks.isNotEmpty()) {
                        putJsonObject("finalmask") {
                            putJsonArray("tcp") { masks.forEach { add(it) } }
                        }
                    }
                    if (dialerProxy != null || happyEyeballs) {
                        putJsonObject("sockopt") {
                            if (dialerProxy != null) put("dialerProxy", dialerProxy)
                            if (happyEyeballs) {
                                put("domainStrategy", "ForceIPv4")
                                putJsonObject("happyEyeballs") {
                                    put("tryDelayMs", 300); put("prioritizeIPv6", false)
                                    put("interleave", 4); put("maxConcurrentTry", 20)
                                }
                            }
                        }
                    }
                }
            }
        }

    fun build(socksPort: Int, byedpiPorts: Map<String, Int>): JsonObject = buildJsonObject {
        putJsonObject("log") { put("loglevel", "warning") }
        putJsonObject("dns") {
            putJsonArray("servers") {
                add(buildJsonObject {
                    put("address", "localhost")
                    putJsonArray("domains") { XrayConfigBuilder.IRAN_DOMAINS.forEach { add(JsonPrimitive(it)) } }
                    put("skipFallback", true)
                })
                add(buildJsonObject {
                    put("address", "https://1.1.1.1/dns-query")
                    put("queryStrategy", "UseIPv4"); put("skipFallback", false)
                })
            }
            put("queryStrategy", "UseIPv4"); put("serveStale", true); put("tag", "dns-query")
        }
        putJsonArray("inbounds") {
            add(buildJsonObject {
                put("tag", "socks-in"); put("listen", "127.0.0.1"); put("port", socksPort); put("protocol", "socks")
                putJsonObject("settings") { put("auth", "noauth"); put("udp", true); put("ip", "127.0.0.1"); put("userLevel", 8) }
                putJsonObject("sniffing") {
                    put("enabled", true)
                    putJsonArray("destOverride") { add(JsonPrimitive("tls")); add(JsonPrimitive("http")); add(JsonPrimitive("quic")) }
                    put("routeOnly", true)
                }
            })
        }
        putJsonArray("outbounds") {
            add(freedom("direct-plain", happyEyeballs = true))
            add(freedom("direct-udp"))
            // Fixed two-stage fragment (Android variant A).
            add(freedom("direct-tls", listOf(
                fragment("tlshello", listOf("6", "98", "1"), listOf("0"), "0"),
                fragment("1-1", listOf("114", "1"), listOf("1"), "11"),
            )))
            // Adaptive ClientHello variants (Android defaults).
            add(freedom("direct-hello-record-small", listOf(fragment("tlshello", listOf("6", "98", "48-96"), listOf("0"), "7"))))
            add(freedom("direct-hello-record-medium", listOf(fragment("tlshello", listOf("48-128"), listOf("0"), "6"))))
            add(freedom("direct-hello-tcp-small", listOf(fragment("1-1", listOf("32-64"), listOf("1-2"), "6"))))
            add(freedom("direct-hello-tcp-medium", listOf(fragment("1-1", listOf("80-160"), listOf("1-2"), "5"))))
            add(freedom("direct-tcp-frag", listOf(fragment("1-1", listOf("1"), listOf("1"), "201"))))
            // ByeDPI local masks (only when ciadpi.exe is bundled).
            for ((name, port) in byedpiPorts) {
                add(buildJsonObject {
                    put("tag", "direct-local-$name"); put("protocol", "socks")
                    putJsonObject("settings") {
                        putJsonArray("servers") {
                            add(buildJsonObject { put("address", "127.0.0.1"); put("port", port) })
                        }
                    }
                })
                add(freedom("direct-hello-$name", dialerProxy = "direct-local-$name"))
            }
            add(XrayConfigBuilder.dnsOutbound())
            add(XrayConfigBuilder.blockOutbound())
        }
        putJsonObject("burstObservatory") {
            putJsonArray("subjectSelector") { add(JsonPrimitive("direct-plain")); add(JsonPrimitive("direct-hello-")) }
            putJsonObject("pingConfig") {
                put("destination", "https://www.youtube.com/generate_204")
                put("interval", "10s"); put("sampling", 2); put("timeout", "5s")
            }
        }
        putJsonObject("routing") {
            put("domainStrategy", "IPOnDemand")
            putJsonArray("balancers") {
                add(buildJsonObject {
                    put("tag", "direct-clienthello")
                    putJsonArray("selector") { add(JsonPrimitive("direct-plain")); add(JsonPrimitive("direct-hello-")) }
                    putJsonObject("strategy") {
                        put("type", "leastLoad")
                        putJsonObject("settings") { put("expected", 1); put("tolerance", 0.2) }
                    }
                    put("fallbackTag", if (byedpiPorts.containsKey("record-sni")) "direct-hello-record-sni" else "direct-hello-record-small")
                })
            }
            putJsonArray("rules") {
                fun rule(build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject {
                    put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("socks-in")) }
                    build()
                }
                add(rule { put("network", "tcp,udp"); put("port", "53"); put("outboundTag", "dns-out") })
                add(rule {
                    putJsonArray("ip") { add(JsonPrimitive("geoip:private")) }
                    put("outboundTag", "direct-plain")
                })
                add(rule {
                    putJsonArray("domain") { XrayConfigBuilder.IRAN_DOMAINS.forEach { add(JsonPrimitive(it)) } }
                    put("outboundTag", "direct-plain")
                })
                add(rule {
                    putJsonArray("ip") { add(JsonPrimitive("geoip:ir")) }
                    put("outboundTag", "direct-plain")
                })
                add(rule {
                    putJsonArray("protocol") { add(JsonPrimitive("quic")) }
                    put("outboundTag", "block")
                })
                add(rule { put("network", "udp"); put("port", "443"); put("outboundTag", "block") })
                add(rule {
                    putJsonArray("protocol") { add(JsonPrimitive("tls")) }
                    put("balancerTag", "direct-clienthello")
                })
                add(rule { put("network", "tcp"); put("port", "443"); put("balancerTag", "direct-clienthello") })
                add(rule { put("network", "tcp"); put("outboundTag", "direct-tcp-frag") })
                add(rule { put("network", "udp"); put("outboundTag", "direct-udp") })
            }
        }
    }
}

class UacDirectEngineController : EngineController(DesktopEngine.UAC_DIRECT) {
    override suspend fun connect(): EngineSession {
        val extraProcs = mutableListOf<CoreProcess>()
        val maskPorts = mutableMapOf<String, Int>()
        // ByeDPI masks are an enhancement, never a blocker (same as Android,
        // where a mask that fails to start is simply left out).
        val ciadpi = runCatching { CorePaths.extractCore("ciadpi.exe") }.getOrNull()
        if (ciadpi != null) {
            for ((name, args) in listOf(
                "oob" to listOf("--oob", "0"),
                "record-sni" to listOf("--tlsrec", "2+s"),
            )) {
                runCatching {
                    val port = GephQueryEngine.freePort()
                    val proc = ProcessRunner.start(
                        "ciadpi-$name", ciadpi,
                        listOf("--ip", "127.0.0.1", "--port", port.toString(), "--no-udp", "--no-domain") + args,
                        CorePaths.coresDir,
                    )
                    if (SocksHealth.awaitSocks(port, timeoutMs = 4_000, proc = proc)) {
                        maskPorts[name] = port
                        extraProcs += proc
                    } else proc.stop()
                }
            }
        }
        val config = DirectConfig.build(socksPort, maskPorts)
        val session = try {
            XrayRunner.run(engine, "uac_direct", config, socksPort, onStage = { stage(it) })
        } catch (e: Exception) {
            // Never leak the ByeDPI mask processes behind a failed connect.
            extraProcs.forEach { runCatching { it.stop() } }
            throw e
        }
        return EngineSession(engine, socksPort, extraProcs + session.processes, onStop = { session.processes.forEach { runCatching { it.stop() } } })
    }
}

// ───────────────────────────── UAC PoW ─────────────────────────────

/**
 * Engine 3 — UAC PoW. Android's PoW is NOT an Xray strategy: it is the
 * proprietary Aether core (WARP MASQUE/WireGuard/gool) chained with
 * Psiphon. The desktop reproduces the architecture from public equivalents:
 *
 *  - exit "warp" (default): the WARP hop exactly — Cloudflare registration
 *    (WarpClient, same POST as Android) → WireGuard via Xray. Fully working.
 *  - exit "chain": WARP hop on 127.0.0.1:1820 (Android's CHAIN_SOCKS_PORT)
 *    + Psiphon with Android's exact config JSON (UpstreamProxyURL →
 *    the WARP SOCKS), Psiphon SOCKS on the app port (Android uses 1819
 *    for its own UI port; here the app port keeps one system-proxy target).
 *  - exit "psiphon": Psiphon direct with SplitTunnelRegions [IR].
 *
 * The Psiphon inner hop follows UAC-SNI-Spoofer-Windows 1.1.3 (the
 * original author's own desktop port): a small Go helper built from
 * Psiphon-Labs/psiphon-tunnel-core (pinned by CI — see the report),
 * invoked exactly like the reference app invokes its uac-psiphon.exe:
 *   uac-psiphon.exe -config <json> -serverList <entries> [-meekOnly]
 * The server entries are the same embedded entries file the Android app
 * ships (assets/server_entries.txt, staged by CI as
 * pow_server_entries.txt) — without them Psiphon has no servers to dial,
 * because the config deliberately carries no RemoteServerListURL.
 * -meekOnly (direct mode) makes the helper keep only cloudflare/fastly
 * fronted entries, mirroring the mobile meek-front filter. A manually
 * dropped `psiphon-tunnel-core.exe` is accepted as a fallback binary,
 * but it only understands -config, so the entries flags are skipped
 * for it. When no helper is bundled the engine says so instead of
 * pretending to connect.
 */
class UacPowEngineController : EngineController(DesktopEngine.UAC_POW) {
    override suspend fun connect(): EngineSession {
        val mode = AppStore.state.powExitMode
        return when (mode) {
            "chain", "psiphon" -> connectPsiphon(chained = mode == "chain")
            else -> connectWarp(socksPort)
        }
    }

    private suspend fun warpTunnel() = AppStore.state.wgTunnels.firstOrNull { it.source == "warp" }
        ?: WarpClient.register().also { t ->
            AppStore.update { it.copy(wgTunnels = it.wgTunnels + t) }
        }

    private suspend fun connectWarp(port: Int): EngineSession {
        val tunnel = runCatching { warpTunnel() }
            .getOrElse { fail("WARP registration failed: ${it.message}") }
        val wg = runCatching { WgConfParser.parse(tunnel.conf) }
            .getOrElse { fail("Stored WARP tunnel is invalid: ${it.message}") }
        val config = XrayConfigBuilder.buildForWireGuard(wg, XrayConfigBuilder.Options(socksPort = port))
        return XrayRunner.run(engine, "uac_pow_warp", config, port, onStage = { stage(it) })
    }

    private suspend fun connectPsiphon(chained: Boolean): EngineSession {
        // Prefer the CI-built helper (1.1.3 approach); accept a manually
        // dropped psiphon-tunnel-core.exe as a fallback (see class docs).
        val helperName = listOf("uac-psiphon.exe", "psiphon-tunnel-core.exe")
            .firstOrNull { name -> runCatching { CorePaths.extractCore(name) }.isSuccess }
            ?: fail(
                "The Psiphon core is not bundled in this build. Reinstall TipsTopNetwork (the CI build bundles " +
                    "uac-psiphon.exe, built from the pinned Psiphon tunnel-core), or place uac-psiphon.exe / " +
                    "psiphon-tunnel-core.exe in the app cores folder (${CorePaths.coresDir.absolutePath}), " +
                    "or use the WARP exit mode, which is fully working."
            )
        val psiphonExe = CorePaths.extractCore(helperName)
        val isUacHelper = helperName == "uac-psiphon.exe"
        // Embedded server entries (identical to the Android app's asset).
        // The stock fallback binary embeds its own entries, so a missing
        // file is only fatal for the uac helper.
        val entriesFile = runCatching { CorePaths.extractCore("pow_server_entries.txt") }.getOrNull()
        if (isUacHelper && entriesFile == null) {
            fail(
                "The Psiphon server entries (pow_server_entries.txt) are not bundled in this build, " +
                    "so Psiphon has no servers to connect to. Reinstall TipsTopNetwork from the latest CI build."
            )
        }
        val procs = mutableListOf<CoreProcess>()
        if (chained) {
            val warpSession = connectWarp(CHAIN_SOCKS_PORT)
            procs += warpSession.processes
        }
        val dataDir = File(CorePaths.dataDir, "psiphon").apply { mkdirs() }
        val cfgFile = File(CorePaths.runDir, "psiphon.json")
        cfgFile.writeText(PowPsiphonConfig.build(socksPort, dataDir, upstream = chained))
        val args = mutableListOf("-config", cfgFile.absolutePath)
        if (isUacHelper) {
            args += listOf("-serverList", entriesFile!!.absolutePath)
            // Direct mode: keep only cloudflare/fastly-fronted entries —
            // the same filter the helper applies for the mobile meek mode.
            if (!chained) args += "-meekOnly"
        }
        val proc = ProcessRunner.start("psiphon", psiphonExe, args, dataDir)
        procs += proc
        val ok = SocksHealth.awaitSocks(socksPort, timeoutMs = 120_000, proc = proc)
        if (!ok) {
            procs.forEach { runCatching { it.stop() } }
            fail("Psiphon did not establish a tunnel in time.\nCore log tail:\n${proc.tail.takeLast(1000)}")
        }
        // Psiphon's SOCKS listener opens before its tunnel is usable —
        // verify real traffic before calling this a connection.
        stage("UAC PoW: Psiphon is up — verifying real traffic through the tunnel…")
        val verified = ProxyVerifier.awaitVerified(socksPort, timeoutMs = 30_000, proc = proc)
        if (!verified) {
            procs.forEach { runCatching { it.stop() } }
            fail(
                "UAC PoW: Psiphon is running, but no traffic passes through its tunnel — the verification request through the proxy failed. " +
                    "/ سایفون اجراست اما ترافیکی از تونل آن عبور نمی‌کند." +
                    "\nCore log tail:\n${proc.tail.takeLast(1000)}"
            )
        }
        return EngineSession(engine, socksPort, procs, onStop = { runCatching { cfgFile.delete() } })
    }

    companion object {
        const val CHAIN_SOCKS_PORT = 1820 // Android PowCoreConfig.CHAIN_SOCKS_PORT
    }
}

/** Psiphon config JSON — Android PowPsiphonProtocols.buildConfig constants; strategy keys per UAC-SNI-Spoofer-Windows 1.1.3. */
object PowPsiphonConfig {
    private const val REMOTE_SERVER_LIST_SIGNATURE_PUBLIC_KEY =
        "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="

    /**
     * Strategy keys follow UAC-SNI-Spoofer-Windows 1.1.3's psiphon_config()
     * (itself a mirror of Android's PowPsiphonProtocols strategies):
     * chained mode = strategy A (domain-fronted first, meek host names,
     * latency multiplier); direct mode = the meek-only branch (90 s
     * establish window, no alternate-DNS preference, IR split tunnel).
     */
    fun build(socksPort: Int, dataDir: File, upstream: Boolean): String = buildJsonObject {
        put("PropagationChannelId", "FFFFFFFFFFFFFFFF")
        put("SponsorId", "1111111111111111")
        put("EgressRegion", "")
        put("DataDirectory", dataDir.absolutePath.replace('\\', '/'))
        put("ClientVersion", "1")
        put("TunnelProtocol", "")
        put("RemoteServerListURL", "")
        put("LocalSocksProxyPort", socksPort)
        put("RemoteServerListSignaturePublicKey", REMOTE_SERVER_LIST_SIGNATURE_PUBLIC_KEY)
        put("ServerEntrySignaturePublicKey", "sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA=")
        put("ExchangeObfuscationKey", "DpXzloJk1Hw6aSzmKKky0xcahsEHubch81Mi6K0XMlU=")
        put("EmitBytesTransferred", true)
        put("DeviceRegion", "IR")
        put("ConnectionWorkerPoolSize", 12)
        put("EmitDiagnosticNotices", true)
        // Head start for the last server that worked (1.1.3: 1500 ms).
        put("EstablishTunnelServerAffinityGracePeriodMilliseconds", 1500)
        if (upstream) {
            put("EstablishTunnelTimeoutSeconds", 40)
            putJsonArray("DNSResolverPreferredAlternateServers") {
                add(JsonPrimitive("208.67.222.222:5353")); add(JsonPrimitive("9.9.9.9:9953")); add(JsonPrimitive("208.67.220.220:5353"))
            }
            put("DNSResolverPreferAlternateServerProbability", 1.0)
            put("DNSResolverAttemptsPerPreferredServer", 2)
            put("UpstreamProxyURL", "socks5://127.0.0.1:${UacPowEngineController.CHAIN_SOCKS_PORT}")
            // Strategy A: fronted protocols first, in this order; all of
            // them are chainable over the WARP SOCKS hop.
            putJsonArray("InitialLimitTunnelProtocols") {
                add(JsonPrimitive("FRONTED-MEEK-OSSH")); add(JsonPrimitive("FRONTED-MEEK-HTTP-OSSH")); add(JsonPrimitive("FRONTED-MEEK-QUIC-OSSH"))
            }
            put("InitialLimitTunnelProtocolsCandidateCount", 24)
            putJsonArray("LimitTunnelProtocols") {
                add(JsonPrimitive("FRONTED-MEEK-OSSH")); add(JsonPrimitive("FRONTED-MEEK-HTTP-OSSH")); add(JsonPrimitive("FRONTED-MEEK-QUIC-OSSH"))
            }
            put("NetworkLatencyMultiplier", 1.5)
            put("MeekTransformedHostName", "cdnjs.cloudflare.com")
            put("MeekSNIServerName", "cdnjs.cloudflare.com")
        } else {
            put("EstablishTunnelTimeoutSeconds", 90)
            put("DNSResolverPreferAlternateServerProbability", 0.0)
            put("DNSResolverAttemptsPerPreferredServer", 2)
            putJsonArray("SplitTunnelRegions") { add(JsonPrimitive("IR")) }
            putJsonArray("LimitTunnelProtocols") {
                add(JsonPrimitive("FRONTED-MEEK-OSSH")); add(JsonPrimitive("FRONTED-MEEK-HTTP-OSSH"))
            }
            putJsonArray("InitialLimitTunnelProtocols") {
                add(JsonPrimitive("FRONTED-MEEK-OSSH")); add(JsonPrimitive("FRONTED-MEEK-HTTP-OSSH"))
            }
            put("InitialLimitTunnelProtocolsCandidateCount", 16)
            put("MeekTransformedHostName", "cdnjs.cloudflare.com")
            put("MeekSNIServerName", "cdnjs.cloudflare.com")
        }
        put("InproxyEnabled", false)
        put("InproxyAllowClient", false)
    }.toString()
}
