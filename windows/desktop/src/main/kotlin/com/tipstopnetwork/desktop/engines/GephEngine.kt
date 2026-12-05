package com.tipstopnetwork.desktop.engines

import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import com.tipstopnetwork.desktop.store.Secrets

/**
 * Engine 7 — Geph. Desktop port of the Android engine (engine/geph):
 * geph5-client.exe is launched with ONLY `--config <file>`; everything
 * else is the same newline-delimited JSON-RPC 2.0 control protocol.
 * Difference vs Android: Windows has no Unix-socket path in the app's
 * private dir guarantee, so the config uses `control_listen` on a
 * loopback TCP port (the Android app leaves it null because it is
 * unauthenticated — on a single-user PC loopback is the accepted
 * equivalent, and the port is chosen per-run and never exposed off-host).
 * Broker routes + broker keys are copied verbatim from the Android app
 * (upstream geph5-app default-config.yaml @ geph5-client-v0.5.5).
 */
object GephConfig {
    fun exitConstraint(country: String?): JsonElement = when {
        country.isNullOrBlank() -> JsonPrimitive("auto")
        else -> buildJsonObject { put("country", country.uppercase()) }
    }

    private fun fronted(front: String, host: String): JsonObject = buildJsonObject {
        putJsonObject("fronted") { put("front", front); put("host", host) }
    }

    fun broker(): JsonObject = buildJsonObject {
        putJsonObject("priority_race") {
            put("1500", buildJsonObject {
                putJsonObject("aws_lambda") {
                    put("function_name", "geph-lambda-bouncer")
                    put("region", "us-east-1")
                    put("obfs_key", "855MJGAMB58MCPJBB97NADJ36D64WM2T:C4TN2M1H68VNMRVCCH57GDV2C5VN6V3RB8QMWP235D0P4RT2ACV7GVTRCHX3EC37")
                }
            })
            put("1000", fronted("https://gcore.com/", "broker-gcore.geph.io"))
            put("0", fronted("https://fonts.bunny.net/", "geph-broker-d5ff98b7.b-cdn.net"))
            put("500", fronted("https://www.cdn77.com/", "1826209743.rsc.cdn77.org"))
        }
    }

    fun brokerKeys(): JsonObject = buildJsonObject {
        put("master", "88c1d2d4197bed815b01a22cadfc6c35aa246dddb553682037a118aebfaa3954")
        put("mizaru_free", "0558216cbab7a9c46f298f4c26e171add9af87d0694988b8a8fe52ee932aa754")
        put("mizaru_plus", "cf6f58868c6d9459b3a63bc2bd86165631b3e916bad7f62b578cd9614e0bcb3b")
        put("mizaru_bw", "3082010a0282010100d0ae53a794ea37bf2e100cb3a872177ec6c11e8375fdcbf92960ce0293465674eb1426a1841b7622a58979a5ff3f8aa2301a621545e9b90bb39d1a6bfda19d6ca1aae74a3192ddfd2b9558eb652c3c2c22f42bdde272852fb67d93cae5846213512c474bf799844aee019bf718f6fa64223be06364459fc8dec66796b141d450d730c4fffe1cac7df8f05591560afa44bcf274f6c0e2303b39c21ab09d19b459ee594512b8341f3d407c026e2509f42c6d89f82f6a3a36fd5c05ad423cd99ad39089403eb9122ea60ef6648afff65438e8e26ce41fa55b9b18741965c77a627bae947bd38fc345e9adab42d6c458f6e194e4232cfd3f04924d5a5e932fe769610203010001")
    }

    fun build(
        secret: String?,
        exitCountry: String?,
        dryRun: Boolean,
        socks5: String?,
        controlListen: String,
        cacheFile: File,
    ): JsonObject = buildJsonObject {
        if (socks5 != null) put("socks5_listen", socks5) else put("socks5_listen", JsonPrimitive(null as String?))
        put("http_proxy_listen", JsonPrimitive(null as String?))
        put("pac_listen", JsonPrimitive(null as String?))
        put("control_listen", controlListen)
        put("control_listen_unix", JsonPrimitive(null as String?))
        put("exit_constraint", exitConstraint(exitCountry))
        put("allow_direct", !dryRun)
        put("cache", cacheFile.absolutePath.replace('\\', '/'))
        put("broker", broker())
        putJsonObject("tunneled_broker") { put("direct", "https://broker.geph.io") }
        put("broker_keys", brokerKeys())
        putJsonArray("port_forward") {}
        put("spoof_dns", false)
        put("passthrough_china", false)
        put("allow_lan", true)
        put("dry_run", dryRun)
        putJsonObject("credentials") { put("secret", secret ?: "") }
        putJsonObject("sess_metadata") {
            putJsonObject("filter") { put("nsfw", false); put("ads", false) }
        }
        put("task_limit", JsonPrimitive(null as String?))
    }
}

/** Newline JSON-RPC 2.0 over the loopback TCP control port — same wire format as Android's socket version. */
class GephControl(private val port: Int) {
    private val json = Json { ignoreUnknownKeys = true }

    fun call(method: String, params: JsonArray = JsonArray(emptyList()), timeoutMs: Int = 15_000): JsonElement? {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            s.soTimeout = timeoutMs
            val req = buildJsonObject {
                put("jsonrpc", "2.0"); put("method", method); put("params", params); put("id", 1)
            }
            s.getOutputStream().write((req.toString() + "\n").toByteArray(Charsets.UTF_8))
            s.getOutputStream().flush()
            val line = s.getInputStream().bufferedReader(Charsets.UTF_8).readLine()
                ?: throw IllegalStateException("Geph engine closed the control connection")
            val answer = json.parseToJsonElement(line).jsonObject
            answer["error"]?.let { err ->
                val msg = (err as? JsonObject)?.get("message")?.jsonPrimitive?.content ?: err.toString()
                throw IllegalStateException(msg)
            }
            return answer["result"]?.takeIf { it !is JsonPrimitive || it.contentOrNullCompat() != null }
        }
    }

    private fun JsonPrimitive.contentOrNullCompat(): String? = if (isString) content else content

    fun reachable(): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) }; true
    }.getOrDefault(false)

    fun unwrapOk(v: JsonElement?): JsonElement? {
        if (v is JsonObject && v.size == 1 && v.containsKey("Ok")) return v["Ok"]
        if (v is JsonObject && v.size == 1 && v.containsKey("Err")) {
            throw IllegalStateException(v["Err"].toString())
        }
        return v
    }

    fun brokerRpc(method: String, params: JsonArray, timeoutMs: Int = 25_000): JsonElement? =
        unwrapOk(call("broker_rpc", buildJsonArray { add(JsonPrimitive(method)); add(params) }, timeoutMs))

    fun startRegistration(): Int {
        val v = unwrapOk(call("start_registration", timeoutMs = 30_000))
        return (v as? JsonPrimitive)?.content?.toIntOrNull()
            ?: throw IllegalStateException("No registration index from engine")
    }

    fun pollRegistration(index: Int): Pair<Double, String?> {
        val v = unwrapOk(call("poll_registration", buildJsonArray { add(JsonPrimitive(index)) }, 10_000))
        val o = v as? JsonObject ?: return 0.0 to null
        val secret = o["secret"]?.let { if (it is JsonPrimitive && it.isString) it.content else null }?.takeIf { it.isNotBlank() }
        val progress = o["progress"]?.let { (it as? JsonPrimitive)?.content?.toDoubleOrNull() } ?: 0.0
        return progress to secret
    }

    fun netStatus(): JsonObject? = unwrapOk(call("net_status", timeoutMs = 20_000)) as? JsonObject

    fun stop() { runCatching { call("stop", timeoutMs = 2_000) } }
}

/** A short-lived dry-run geph5-client used for account work + exit list (same pattern as Android's query engine). */
class GephQueryEngine private constructor(val control: GephControl, private val proc: CoreProcess) {
    fun close() { control.stop(); proc.stop() }

    companion object {
        suspend fun start(secret: String?): GephQueryEngine {
            val exe = CorePaths.extractCore("geph5-client.exe")
            val ctlPort = freePort()
            val workDir = File(CorePaths.dataDir, "geph").apply { mkdirs() }
            val cacheFile = File(workDir, "cache/query-db")
            cacheFile.parentFile.mkdirs()
            val cfg = GephConfig.build(secret, null, dryRun = true, socks5 = null,
                controlListen = "127.0.0.1:$ctlPort", cacheFile = cacheFile)
            val cfgFile = File(CorePaths.runDir, "geph-query.json")
            cfgFile.writeText(cfg.toString())
            val proc = ProcessRunner.start("geph-query", exe, listOf("--config", cfgFile.absolutePath), workDir,
                env = mapOf("RUST_LOG" to "geph=info,geph5_client=info", "NO_COLOR" to "1"))
            val ctl = GephControl(ctlPort)
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                if (!proc.isAlive) throw IllegalStateException("geph5-client exited during startup.\n${proc.tail.takeLast(800)}")
                if (withContext(Dispatchers.IO) { ctl.reachable() }) return GephQueryEngine(ctl, proc)
                delay(300)
            }
            proc.stop()
            throw IllegalStateException("Geph control port did not open in time.")
        }

        fun freePort(): Int = java.net.ServerSocket(0).use { it.localPort }
    }
}

class GephEngineController : EngineController(DesktopEngine.GEPH) {
    override suspend fun connect(): EngineSession {
        val st = AppStore.state
        val secret = Secrets.decrypt(st.gephSecretEnc)
        if (secret.isBlank()) {
            fail("No Geph account yet. Open the “Geph” page and create a free anonymous account (about a minute) or paste your existing account code.")
        }
        val exe = CorePaths.extractCore("geph5-client.exe")
        val ctlPort = GephQueryEngine.freePort()
        val workDir = File(CorePaths.dataDir, "geph").apply { mkdirs() }
        val tag = MessageDigest.getInstance("SHA-256")
            .digest("""{"secret":"$secret"}""".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(32)
        val cacheFile = File(workDir, "cache/db-$tag")
        cacheFile.parentFile.mkdirs()
        val cfg = GephConfig.build(
            secret = secret,
            exitCountry = st.gephExit.ifBlank { null },
            dryRun = false,
            socks5 = "127.0.0.1:$socksPort",
            controlListen = "127.0.0.1:$ctlPort",
            cacheFile = cacheFile,
        )
        val cfgFile = File(CorePaths.runDir, "geph.json")
        cfgFile.writeText(cfg.toString())
        val proc = ProcessRunner.start("geph", exe, listOf("--config", cfgFile.absolutePath), workDir,
            env = mapOf("RUST_LOG" to "geph=info,geph5_client=info", "NO_COLOR" to "1"))
        val ok = SocksHealth.awaitSocks(socksPort, timeoutMs = 75_000, proc = proc)
        if (!ok) {
            val tail = proc.tail.takeLast(1200)
            runCatching { GephControl(ctlPort).stop() }
            proc.stop()
            fail("Geph did not connect within 75 s." + if (tail.isNotBlank()) "\nCore log tail:\n$tail" else "")
        }
        // geph5-client opens its SOCKS listener before the exit tunnel is
        // actually usable — verify a real request passes through it.
        stage("Geph: tunnel is up — verifying real traffic through Geph…")
        val verified = ProxyVerifier.awaitVerified(socksPort, timeoutMs = 30_000, proc = proc)
        if (!verified) {
            val tail = proc.tail.takeLast(1200)
            runCatching { GephControl(ctlPort).stop() }
            proc.stop()
            fail(
                "Geph is running, but no traffic passes through its tunnel — the verification request through the proxy failed, " +
                    "so the exit node is likely unreachable or blocked. Try again or pick a different exit country on the Geph page. " +
                    "/ گف اجراست اما ترافیکی از تونل آن عبور نمی‌کند — احتمالاً نود خروجی در دسترس نیست یا مسدود شده است؛ دوباره تلاش کنید یا کشور خروجی دیگری انتخاب کنید." +
                    if (tail.isNotBlank()) "\nCore log tail:\n$tail" else ""
            )
        }
        return EngineSession(engine, socksPort, listOf(proc), onStop = {
            runCatching { GephControl(ctlPort).stop() }
            runCatching { cfgFile.delete() }
        })
    }
}

/** Normalize a user-typed Geph account code (Android GephAccount.normalizeSecret semantics). */
fun normalizeGephSecret(raw: String): String? {
    val digits = raw.map { ch ->
        when (ch) {
            in '0'..'9' -> ch
            in '٠'..'٩' -> '0' + (ch - '٠')
            in '۰'..'۹' -> '0' + (ch - '۰')
            else -> null
        }
    }.filterNotNull().joinToString("")
    return digits.takeIf { it.length in 16..40 }
}
