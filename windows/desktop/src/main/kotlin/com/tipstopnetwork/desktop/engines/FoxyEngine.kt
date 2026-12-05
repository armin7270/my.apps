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
import com.tipstopnetwork.desktop.core.ProxyVerifier
import com.tipstopnetwork.desktop.core.SocksHealth
import com.tipstopnetwork.desktop.model.DesktopEngine
import com.tipstopnetwork.desktop.store.AppStore
import com.tipstopnetwork.desktop.store.Secrets
import com.tipstopnetwork.desktop.xray.WgConfParser
import com.tipstopnetwork.desktop.xray.XrayConfigBuilder

/**
 * sing-box (Vauth fork, MASQUE) config for the Foxy FPN path — the same
 * shape the Android app generates in FoxyBoxConfig: one `mixed` inbound,
 * one `http`-type outbound carrying the Guardian proxy pass as a Bearer
 * header, uTLS firefox fingerprint. The fork implements MASQUE/CONNECT-UDP
 * inside that http outbound.
 */
object FoxyBoxConfig {
    fun build(candidate: FoxyServerList.Candidate, proxyPass: String, listenPort: Int, version: Int): JsonObject = buildJsonObject {
        putJsonObject("log") { put("level", "warn"); put("timestamp", false) }
        putJsonObject("dns") {
            putJsonArray("servers") { add(buildJsonObject { put("type", "local"); put("tag", "local") }) }
            put("final", "local")
        }
        putJsonArray("inbounds") {
            add(buildJsonObject {
                put("type", "mixed"); put("tag", "mixed-in")
                put("listen", "127.0.0.1"); put("listen_port", listenPort)
            })
        }
        putJsonArray("outbounds") {
            add(buildJsonObject {
                put("type", "http"); put("tag", "proxy-out")
                put("server", candidate.host); put("server_port", candidate.port)
                put("version", version)
                put("disable_version_fallback", true)
                put("dynamic_bearer_token", false)
                putJsonObject("headers") { put("Proxy-Authorization", "Bearer $proxyPass") }
                putJsonObject("tls") {
                    put("enabled", true)
                    put("server_name", candidate.host)
                    if (version != 3) putJsonObject("utls") { put("enabled", true); put("fingerprint", "firefox") }
                }
                if (version == 2) {
                    put("max_concurrent_streams", 100)
                    put("stream_receive_window", "16 MB")
                    put("connection_receive_window", "32 MB")
                    put("idle_timeout", "30s")
                    put("keep_alive_period", "15s")
                }
            })
            add(buildJsonObject { put("type", "direct"); put("tag", "direct-out") })
        }
        putJsonObject("route") {
            putJsonArray("rules") {
                add(buildJsonObject { put("ip_is_private", true); put("outbound", "direct-out") })
            }
            put("final", "proxy-out")
            put("default_domain_resolver", "local")
        }
    }
}

/**
 * Engine 5 — Foxy / Firefox VPN. Two paths, like Android:
 *  (A) Firefox IP Protection (free with a Firefox account): FxA token →
 *      Guardian proxy pass → foxybox.exe (sing-box MASQUE fork).
 *  (B) Mozilla VPN subscription: Guardian token → registered WG device →
 *      stored Mozilla tunnel → Xray WireGuard outbound.
 */
class FoxyEngineController : EngineController(DesktopEngine.FOXY_FIREFOX) {
    override suspend fun connect(): EngineSession {
        val st = AppStore.state
        return if (st.foxyUseMasque) connectMasque() else connectMozilla()
    }

    private suspend fun connectMasque(): EngineSession {
        val st = AppStore.state
        var access = Secrets.decrypt(st.foxyFxaAccessEnc)
        val refresh = Secrets.decrypt(st.foxyFxaRefreshEnc)
        if (access.isBlank() && refresh.isBlank()) {
            fail("Not signed in. Open the “Firefox VPN” page and sign in with your Firefox account first.")
        }
        if (access.isBlank() && refresh.isNotBlank()) {
            val t = runCatching { FxaClient.refresh(refresh) }
                .getOrElse { fail("Firefox session expired and refresh failed (${it.message}). Sign in again on the Firefox VPN page.") }
            access = t.accessToken
            AppStore.update { it.copy(foxyFxaAccessEnc = Secrets.encrypt(t.accessToken), foxyFxaRefreshEnc = Secrets.encrypt(t.refreshToken)) }
        }
        var pass = runCatching { GuardianClient.tokenWithActivation(access) }.getOrNull()
        if (pass == null && refresh.isNotBlank()) {
            val t = runCatching { FxaClient.refresh(refresh) }.getOrElse {
                fail("Guardian rejected the session and refresh failed (${it.message}). Sign in again on the Firefox VPN page.")
            }
            access = t.accessToken
            AppStore.update { it.copy(foxyFxaAccessEnc = Secrets.encrypt(t.accessToken), foxyFxaRefreshEnc = Secrets.encrypt(t.refreshToken)) }
            pass = runCatching { GuardianClient.tokenWithActivation(access) }
                .getOrElse { fail("Guardian would not issue a proxy pass: ${it.message}") }
        }
        val proxyPass = pass ?: fail("Guardian would not issue a proxy pass.")
        val candidates = runCatching { FoxyServerList.fetch() }
            .getOrElse { fail("Could not load the Firefox server list: ${it.message}") }
        if (candidates.isEmpty()) fail("Firefox server list is empty right now — try again in a few minutes.")
        val wanted = AppStore.state.foxyExitCountry
        val candidate = candidates.firstOrNull { it.countryCode.equals(wanted, true) }
            ?: candidates.firstOrNull { it.countryCode.equals("REC", true) }
            ?: candidates.first()

        val exe = CorePaths.extractCore("foxybox.exe")
        val workDir = File(CorePaths.dataDir, "foxy").apply { mkdirs() }
        var lastError: String? = null
        // Android tries HTTP/2, then 1.1, then 3 — the fork does no fallback itself.
        // A version only counts if real traffic passes through it: foxybox
        // opens its mixed inbound even when the MASQUE uplink is dead.
        for (version in listOf(2, 1, 3)) {
            val cfg = FoxyBoxConfig.build(candidate, proxyPass, socksPort, version)
            val cfgFile = File(CorePaths.runDir, "foxybox.json")
            cfgFile.writeText(cfg.toString())
            val proc = ProcessRunner.start("foxybox", exe, listOf("run", "-c", cfgFile.absolutePath, "-D", workDir.absolutePath, "--disable-color"), workDir)
            val ok = SocksHealth.awaitSocks(socksPort, timeoutMs = 10_000, proc = proc)
            if (ok) {
                stage("Firefox VPN: MASQUE (HTTP/$version) is up — verifying real traffic…")
                val verified = ProxyVerifier.awaitVerified(
                    socksPort, timeoutMs = 12_000, proc = proc, attemptTimeoutMs = 6_000,
                )
                if (verified) {
                    return EngineSession(engine, socksPort, listOf(proc), onStop = { runCatching { cfgFile.delete() } })
                }
                lastError = "HTTP/$version started but no traffic passed through the MASQUE tunnel.\n" + proc.tail.takeLast(600)
            } else {
                lastError = proc.tail.takeLast(600)
            }
            proc.stop()
        }
        fail(
            "Firefox VPN: the MASQUE proxy did not carry traffic on any HTTP version (2/1/3) — the Guardian pass may have expired or the server is unreachable/blocked. " +
                "Sign in again on the Firefox VPN page or try a different exit country. " +
                "/ پروکسی MASQUE روی هیچ نسخه‌ای ترافیک عبور نداد — احتمالاً نشست منقضی شده یا سرور در دسترس نیست؛ دوباره وارد شوید یا کشور خروجی دیگری انتخاب کنید." +
                if (!lastError.isNullOrBlank()) "\nCore log tail:\n$lastError" else ""
        )
    }

    private suspend fun connectMozilla(): EngineSession {
        val st = AppStore.state
        val tunnel = st.wgTunnels.firstOrNull { it.id == st.mozDeviceWgId }
            ?: st.wgTunnels.firstOrNull { it.source == "mozilla" }
            ?: fail("No Mozilla VPN device yet. Open the “Firefox VPN” page, sign in with your Mozilla VPN subscription, pick a server and register this PC.")
        val wg = runCatching { WgConfParser.parse(tunnel.conf) }
            .getOrElse { fail("Stored Mozilla VPN tunnel is invalid: ${it.message}") }
        val config = XrayConfigBuilder.buildForWireGuard(wg, XrayConfigBuilder.Options(socksPort = socksPort))
        return XrayRunner.run(engine, "foxy_mozilla", config, socksPort, onStage = { stage(it) })
    }
}
