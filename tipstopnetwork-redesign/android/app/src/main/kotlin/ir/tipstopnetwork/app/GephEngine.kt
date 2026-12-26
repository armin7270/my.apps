package ir.tipstopnetwork.app

import android.content.Context
import android.content.Intent
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Geph engine (3.0.20): the official geph5-client core, built in CI
 * from geph-official/geph5 at the pinned tag geph5-client-v0.5.5
 * (commit cf2d90fbbd933b145c6fe1e426b4c908cdb9ca35, MPL-2.0 — see
 * NOTICE.md) and packaged as libgeph.so, exec'd as a child process
 * exactly like Tor. Broker table/keys are verbatim from upstream
 * geph5-app default-config at that tag (same values the previous
 * TipsTopNetwork Geph implementation used). No fake server/config:
 *  - scan: free anonymous account is created automatically on first
 *    use (the network's own proof-of-work registration RPC, progress
 *    in the live steps, secret stored Keystore-encrypted, never
 *    logged), then net_status exits are listed visibly
 *    (country/city/load), filtered to what this account level may
 *    use, lightest allowed exit selected; a locked country with no
 *    allowed exit is rejected up front (accepted=0);
 *  - start: geph5-client with exit_constraint for the selected
 *    country/city, its own SOCKS5, conn_info must report Connected;
 *  - probe/prove: real trace through Geph's OWN SOCKS only;
 *  - TUN: hev forwarding into Geph SOCKS, own package disallowed
 *    (child process cannot protect() its sockets, same as Tor).
 * "Connected" is decided by the Dart orchestrator after traffic +
 * exit proof + TUN, never here.
 */
class GephEngine(private val context: Context) : NativeEngine {
    override val name: String = "geph"

    @Volatile private var lock: String? = null
    @Volatile private var selectedExit: String? = null // "CC|City" or "CC"
    @Volatile private var process: Process? = null
    @Volatile private var controlSocket: String? = null
    @Volatile private var socksPort = -1
    @Volatile private var running = false
    @Volatile private var runningExit: String? = null
    @Volatile private var tunOwner = false
    @Volatile private var lastExitIp: String? = null
    @Volatile private var lastExitCountry: String? = null
    @Volatile private var lastPingMs: Int? = null
    @Volatile private var traceCache: Map<String, String>? = null

    private fun progress(detail: String) = EngineProgress.emit(name, detail)
    private fun dir(): File = File(context.filesDir, "geph").apply { mkdirs() }
    private fun binary(): File =
        File(context.applicationInfo.nativeLibraryDir, "libgeph.so")

    // ------------------------------------------------------------------
    // Scan: account (auto free) + visible net_status exit scan.
    // ------------------------------------------------------------------
    @Synchronized
    override fun scan(
        lock: String?,
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ): Map<String, Any?> {
        this.lock = lock?.uppercase()?.takeIf { it.isNotBlank() }
        if (!binary().isFile) {
            throw EngineException(
                "START_FAILED",
                "libgeph.so is not packaged in this build (CI builds it " +
                    "from geph-official/geph5 geph5-client-v0.5.5)",
            )
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        // Cached account facts (2026-12-23 log): under a US lock the
        // full Geph scan ran 1.4s only to reject Free/no-US again.
        // If the last scan proved this lock unsupported, skip at once.
        val cache = context.getSharedPreferences("geph-cache", Context.MODE_PRIVATE)
        val wantedLock = this.lock
        val cachedCountries = cache.getString("allowedCountries", null)
            ?.split(",")?.filter { it.isNotBlank() }?.toSet()
        if (wantedLock != null &&
            (cache.getString("unsupportedLock", null) == wantedLock ||
                (cachedCountries != null &&
                    wantedLock !in cachedCountries))) {
            progress("Geph cached: no exit in $wantedLock for this account; skipped scan")
            return mapOf(
                "checked" to 0, "total" to 0, "accepted" to 0,
                "selected" to null,
                "detail" to "geph-no-exit lock=$wantedLock cached=true",
            )
        }
        var secret = readSecret()
        // Preflight before first-run account proof-of-work
        // (3.0.44): with no stored account the account will be
        // Free, whose exits are CA/LT/NL/PL (device-proven). A
        // lock outside that set can never be delivered, so reject
        // now instead of burning ~26s of PoW first (device
        // 2026-12-25, GB/FR BEST targets). An existing account
        // (possibly Plus) still scans normally.
        if (secret == null && wantedLock != null &&
            wantedLock !in setOf("CA", "LT", "NL", "PL")
        ) {
            progress(
                "Geph preflight: no free exit in $wantedLock " +
                    "(free: CA,LT,NL,PL); account proof-of-work not started",
            )
            return mapOf(
                "checked" to 0, "total" to 0, "accepted" to 0,
                "selected" to null,
                "detail" to "geph-no-exit lock=$wantedLock " +
                    "level=Free available=CA,LT,NL,PL preflight=true",
            )
        }
        // Query engine (dry run, dummy credential) for account work +
        // net_status; stopped before scan returns.
        val query = startProcess(
            secret = secret ?: "",
            exit = null,
            dryRun = true,
            socks = null,
            tag = "query",
        )
        try {
            val control = awaitControl(query, deadline, cancelled)
            if (secret == null) {
                progress("creating free Geph account (first time, proof of work)")
                secret = registerFree(control, deadline, cancelled)
                saveSecret(secret)
                progress("free Geph account ready")
            }
            val plus = runCatching { isPlus(control, secret) }.getOrDefault(false)
            progress("Geph account level=${if (plus) "Plus" else "Free"}; scanning exits")
            val netStatus = control.netStatus()
                ?: throw EngineException("START_FAILED", "Geph net_status gave no answer")
            val exits = parseExits(netStatus)
            if (exits.isEmpty()) {
                throw EngineException("START_FAILED", "Geph net_status listed no exits")
            }
            val allowed = exits.filter { it.allows(plus) }
            val countries = allowed.map { it.country }.distinct().sorted()
            cache.edit()
                .putString("allowedCountries", countries.joinToString(","))
                .putBoolean("plus", plus)
                .apply()
            // Visible scan facts: lightest exits first.
            allowed.sortedBy { it.load }.distinctBy { it.country to it.city }.take(6).forEach {
                progress(
                    "exit ${it.country}/${it.city.ifBlank { "-" }} " +
                        "load=${"%.2f".format(it.load)} category=${it.category}",
                )
            }
            progress(
                "exits=${exits.size} allowed=${allowed.size} " +
                    "countries=${countries.joinToString(",")}",
            )
            val wanted = this.lock
            val pool = if (wanted == null) allowed
                else allowed.filter { it.country == wanted }
            if (pool.isEmpty()) {
                if (wanted != null) {
                    context.getSharedPreferences("geph-cache", Context.MODE_PRIVATE)
                        .edit().putString("unsupportedLock", wanted).apply()
                }
                // Honest up-front rejection: locked country is not in
                // the allowed exits for this account.
                progress(
                    "Geph ${if (plus) "Plus" else "Free"} has no exit in " +
                        "${wanted ?: "any country"}; available=" +
                        countries.joinToString(",") +
                        "; rejected before start",
                )
                return mapOf(
                    "checked" to exits.size,
                    "total" to exits.size,
                    "accepted" to 0,
                    "selected" to null,
                    "detail" to "geph-no-exit lock=${wanted ?: "none"} " +
                        "level=${if (plus) "Plus" else "Free"} " +
                        "available=${countries.joinToString(",")}",
                )
            }
            // Lightest allowed exit; core category preferred over
            // streaming for the automatic choice.
            val best = pool.sortedWith(
                compareBy<GephExit> { if (it.category == "core") 0 else 1 }
                    .thenBy { it.load },
            ).first()
            selectedExit = if (best.city.isBlank()) best.country
                else "${best.country}|${best.city}"
            // Alternate exit for one traffic-probe retry (3.0.46):
            // next distinct city in the same pool, lightest first.
            val alternate = pool.sortedWith(
                compareBy<GephExit> { if (it.category == "core") 0 else 1 }
                    .thenBy { it.load },
            ).firstOrNull {
                it.country != best.country || it.city != best.city
            }
            val alternateExit = alternate?.let {
                if (it.city.isBlank()) it.country else "${it.country}|${it.city}"
            }
            progress(
                "selected exit ${best.country}/${best.city.ifBlank { "-" }} " +
                    "load=${"%.2f".format(best.load)}",
            )
            return mapOf(
                "checked" to exits.size,
                "total" to exits.size,
                "accepted" to pool.size.coerceAtMost(exits.size),
                "selected" to selectedExit,
                "alternateExit" to alternateExit,
                "detail" to "geph exits=${exits.size} allowed=${allowed.size} " +
                    "selected=${best.country}/${best.city} load=${"%.2f".format(best.load)}",
            )
        } finally {
            stopProcess(query)
        }
    }

    private fun registerFree(
        control: GephControl,
        deadline: Long,
        cancelled: () -> Boolean,
    ): String {
        val index = control.startRegistration()
        var lastPercent = -1
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "Geph account creation cancelled")
            val (fraction, secret) = control.pollRegistration(index)
            val percent = (fraction.coerceIn(0.0, 1.0) * 100).toInt()
            if (percent != lastPercent) {
                lastPercent = percent
                progress("free account proof of work $percent%")
            }
            if (secret != null) {
                val digits = secret.filter { it.isDigit() }
                if (digits.length in 16..40) return digits
                throw EngineException("START_FAILED", "Geph returned a bad account code")
            }
            Thread.sleep(1_500)
        }
        throw EngineException(
            "TIMEOUT",
            "Geph free-account proof of work did not finish in time",
        )
    }

    private fun isPlus(control: GephControl, secret: String): Boolean {
        val answer = control.brokerRpc(
            "get_user_info_by_cred",
            JSONArray().put(JSONObject().put("secret", secret)),
        ) as? JSONObject ?: return false
        val expires = if (answer.isNull("plus_expires_unix")) 0L
            else answer.optLong("plus_expires_unix", 0L)
        return expires > System.currentTimeMillis() / 1000
    }

    // ------------------------------------------------------------------
    // Start / probe / prove / TUN / stop.
    // ------------------------------------------------------------------
    @Synchronized
    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) {
        val wantedExit = selected?.takeIf { it.isNotBlank() } ?: selectedExit
        // A live session on a different exit country/city must never
        // be reused under a new lock; restart on the wanted exit.
        if (running && process?.isAlive == true && runningExit == wantedExit) return
        stopInternal()
        val secret = readSecret() ?: throw EngineException(
            "START_FAILED",
            "no Geph account yet; scan must run first (it creates the free account)",
        )
        val exit = selected?.takeIf { it.isNotBlank() } ?: selectedExit
        val deadline = System.currentTimeMillis() + timeoutMs
        socksPort = freePort()
        progress("starting Geph exit=${exit ?: "auto"}")
        val proc = startProcess(
            secret = secret,
            exit = exit,
            dryRun = false,
            socks = "127.0.0.1:$socksPort",
            tag = "tunnel",
        )
        process = proc.process
        controlSocket = proc.controlSocket
        try {
            val control = awaitControl(proc, deadline, cancelled)
            var lastState = ""
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) throw EngineException("CANCELLED", "Geph start cancelled")
                if (!proc.process.isAlive) {
                    throw EngineException(
                        "START_FAILED",
                        "Geph exited during start: ${proc.tail()}",
                    )
                }
                val info = runCatching { control.connInfo() }.getOrNull()
                if (info != null && info.state != lastState) {
                    lastState = info.state
                    progress("Geph session state=${info.state}")
                }
                if (info?.connected == true) {
                    val s = info.sessions.first()
                    progress(
                        "Geph session connected exit=${s.country}/${s.city} " +
                            "protocol=${s.protocol} load=${"%.2f".format(s.load)}",
                    )
                    break
                }
                Thread.sleep(500)
            }
            if (lastState != "Connected") {
                throw EngineException(
                    "START_FAILED",
                    "Geph did not open a session in time (state=$lastState)",
                )
            }
            if (!socksGreetingOk(socksPort)) {
                throw EngineException(
                    "START_FAILED",
                    "Geph session up but SOCKS 127.0.0.1:$socksPort does not answer",
                )
            }
            running = true
            runningExit = exit
            traceCache = null
            CrashLog.breadcrumb(context, "geph session up exit=${exit ?: "auto"}")
        } catch (e: Exception) {
            stopInternal()
            throw e
        }
    }

    override fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val started = System.currentTimeMillis()
        val trace = SocksTrace.fetch(socksPort, timeoutMs, cancelled, "START_FAILED", "Geph")
        traceCache = trace
        lastExitIp = trace["ip"]
        lastExitCountry = trace["loc"]?.ifBlank { null }
        val ping = (System.currentTimeMillis() - started).toInt()
        lastPingMs = ping
        return ping
    }

    override fun probeThroughTun(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        val trace = SocksTrace.fetch(
            socksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "Geph",
            domainConnect = true,
        )
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED", "post-TUN domain proof through Geph carried no ip=",
            )
        }
        EngineProgress.emit(name, "Geph post-TUN domain proof ok exit=${trace["loc"] ?: "unknown"}")
        return ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
    }

    override fun probeSpeed(timeoutMs: Long, cancelled: () -> Boolean): Double =
        SocksTrace.downloadSpeed(socksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "Geph")

    override fun proveExit(
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ): Map<String, Any?> {
        var trace = traceCache ?: SocksTrace.fetch(
            socksPort, timeoutMs, cancelled, "START_FAILED", "Geph",
        ).also { traceCache = it }
        val loc = trace["loc"]
        if (loc.isNullOrBlank() || loc == "T1") {
            runCatching { SocksTrace.fetchIpWho(socksPort, timeoutMs, cancelled) }
                .onSuccess { alt ->
                    if (!alt["loc"].isNullOrBlank() && alt["loc"] != "T1") {
                        trace = alt; traceCache = alt
                    }
                }
        }
        lastExitIp = trace["ip"]
        lastExitCountry = trace["loc"]?.ifBlank { null }
        progress("exit proof through Geph SOCKS loc=${trace["loc"] ?: "missing"}")
        return mapOf("ip" to trace["ip"], "country" to trace["loc"])
    }

    override fun startTun(
        mtu: Int,
        dns: List<String>,
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ) {
        if (!running || socksPort <= 0) {
            throw EngineException("TUN_FAILED", "Geph core is not running; TUN has nowhere to forward")
        }
        if (cancelled()) throw EngineException("CANCELLED", "Geph startTun cancelled")
        val service = ensureVpnService(timeoutMs, cancelled)
        service.startTun(mtu, dns, socksPort, disallowOwnPackage = true, udpBlocked = false)
        tunOwner = true
        CrashLog.breadcrumb(context, "geph tun up lock=${lock ?: "none"}")
        ConnectionState.markConnected(
            context, name, lastExitIp, lastExitCountry, lastPingMs ?: 0,
        )
    }

    @Synchronized
    override fun stop() {
        val wasRunning = running || tunOwner
        stopInternal()
        if (wasRunning) ConnectionState.markDisconnected(context, name)
    }

    @Synchronized
    private fun stopInternal() {
        if (tunOwner) {
            tunOwner = false
            TipsVpnService.instance?.let { runCatching { it.stopTun() } }
        }
        controlSocket?.let { runCatching { GephControl(it).stop() } }
        process?.let { proc ->
            if (!proc.waitFor(1_500, TimeUnit.MILLISECONDS)) {
                proc.destroy()
                if (!proc.waitFor(1_000, TimeUnit.MILLISECONDS)) proc.destroyForcibly()
            }
        }
        process = null
        controlSocket = null
        socksPort = -1
        running = false
        runningExit = null
        traceCache = null
    }

    private fun ensureVpnService(timeoutMs: Long, cancelled: () -> Boolean): TipsVpnService {
        TipsVpnService.instance?.let { return it }
        try {
            context.startService(Intent(context, TipsVpnService::class.java))
        } catch (e: Exception) {
            throw EngineException(
                "TUN_FAILED",
                "could not start TipsVpnService for Geph TUN: ${e.message}",
            )
        }
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, 10_000)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "Geph startTun cancelled")
            TipsVpnService.instance?.let { return it }
            Thread.sleep(50)
        }
        throw EngineException("TUN_FAILED", "TipsVpnService did not come up for Geph TUN")
    }

    // ------------------------------------------------------------------
    // Process + config (verbatim broker from upstream v0.5.5).
    // ------------------------------------------------------------------
    private class RunningProcess(
        val process: Process,
        val controlSocket: String,
        private val lines: MutableList<String>,
        val configFile: File,
    ) {
        fun tail(): String = synchronized(lines) {
            lines.takeLast(3).joinToString(" | ").take(300)
        }
    }

    private fun startProcess(
        secret: String,
        exit: String?,
        dryRun: Boolean,
        socks: String?,
        tag: String,
    ): RunningProcess {
        val bin = binary()
        if (!bin.isFile) {
            throw EngineException("START_FAILED", "libgeph.so is not packaged in this build")
        }
        val work = dir()
        val control = File(work, "$tag.sock").apply { delete() }.absolutePath
        // Query (dry-run) and tunnel processes must not share the SQLite
        // cache: a scan racing a live tunnel would lock it.
        val cache = File(work, if (dryRun) "cache-query" else "cache-${tag(secret)}").absolutePath
        val config = buildConfig(secret, exit, dryRun, socks, control, cache)
        val configFile = File(work, "config-$tag.json")
        configFile.writeText(config.toString())
        val lines = mutableListOf<String>()
        val builder = ProcessBuilder(bin.absolutePath, "--config", configFile.absolutePath)
            .directory(work)
            .redirectErrorStream(true)
        builder.environment().apply {
            put("RUST_LOG", "geph=info,geph5_client=info")
            put("NO_COLOR", "1")
            put("TERM", "dumb")
            put("HOME", work.absolutePath)
            put("TMPDIR", context.cacheDir.absolutePath)
        }
        val proc = try {
            builder.start()
        } catch (e: Exception) {
            val linker = if (File("/system/bin/linker64").exists()) {
                "/system/bin/linker64"
            } else {
                "/system/bin/linker"
            }
            try {
                ProcessBuilder(linker, bin.absolutePath, "--config", configFile.absolutePath)
                    .directory(work)
                    .redirectErrorStream(true)
                    .apply { environment().putAll(builder.environment()) }
                    .start()
            } catch (e2: Exception) {
                throw EngineException(
                    "START_FAILED",
                    "could not exec Geph core: ${e.message} / ${e2.message}",
                )
            }
        }
        Thread {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        // Never log raw core lines with the secret in
                        // them; keep a sanitized tail for failures.
                        val clean = CrashLog.sanitize(
                            line.replace(Regex("\\u001B\\[[0-9;]*[A-Za-z]"), "").trim(),
                        )
                        if (clean.isNotEmpty() && (secret.isEmpty() || !line.contains(secret))) {
                            synchronized(lines) {
                                lines.add(clean)
                                if (lines.size > 40) lines.removeAt(0)
                            }
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        return RunningProcess(proc, control, lines, configFile)
    }

    private fun stopProcess(rp: RunningProcess) {
        rp.configFile.delete()
        runCatching { GephControl(rp.controlSocket).stop() }
        if (!rp.process.waitFor(1_500, TimeUnit.MILLISECONDS)) {
            rp.process.destroy()
            if (!rp.process.waitFor(1_000, TimeUnit.MILLISECONDS)) {
                rp.process.destroyForcibly()
            }
        }
    }

    private fun awaitControl(
        rp: RunningProcess,
        deadline: Long,
        cancelled: () -> Boolean,
    ): GephControl {
        val control = GephControl(rp.controlSocket)
        val limit = minOf(deadline, System.currentTimeMillis() + 30_000)
        while (System.currentTimeMillis() < limit) {
            if (cancelled()) throw EngineException("CANCELLED", "Geph start cancelled")
            if (!rp.process.isAlive) {
                throw EngineException(
                    "START_FAILED",
                    "Geph exited during startup: ${rp.tail()}",
                )
            }
            if (control.reachable()) {
                // Core has read its config; it carries the account
                // secret, so it does not stay on disk while running.
                rp.configFile.delete()
                return control
            }
            Thread.sleep(250)
        }
        throw EngineException("START_FAILED", "Geph control socket did not come up: ${rp.tail()}")
    }

    private fun tag(secret: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest((secret.ifEmpty { "anon" }).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(32)

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun socksGreetingOk(port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 3_000)
            socket.soTimeout = 3_000
            socket.getOutputStream().apply { write(byteArrayOf(5, 1, 0)); flush() }
            val reply = ByteArray(2)
            var read = 0
            while (read < 2) {
                val n = socket.getInputStream().read(reply, read, 2 - read)
                if (n < 0) break
                read += n
            }
            read == 2 && reply[0].toInt() == 5 && reply[1].toInt() == 0
        }
    } catch (_: Exception) {
        false
    }

    // ------------------------------------------------------------------
    // Account secret: Android Keystore AES-GCM, never plaintext/logged.
    // ------------------------------------------------------------------
    private fun secretFile() = File(dir(), "geph-account.bin")

    @Synchronized
    private fun readSecret(): String? = runCatching {
        val f = secretFile()
        if (!f.isFile) return null
        val bytes = f.readBytes()
        if (bytes.size <= 12) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, keystoreKey(),
            GCMParameterSpec(128, bytes.copyOfRange(0, 12)),
        )
        String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
            .filter { it.isDigit() }
            .takeIf { it.length in 16..40 }
    }.getOrNull()

    @Synchronized
    private fun saveSecret(secret: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        secretFile().writeBytes(cipher.iv + cipher.doFinal(secret.toByteArray(Charsets.UTF_8)))
    }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val KEY_ALIAS = "tipstopnetwork_geph_v1"

        internal data class GephExit(
            val country: String,
            val city: String,
            val load: Double,
            val category: String,
            val levels: Set<String>,
        ) {
            fun allows(plus: Boolean): Boolean =
                levels.isEmpty() || if (plus) "Plus" in levels else "Free" in levels
        }

        /** net_status: `{exits: {key: [pubkey, ExitDescriptor, ExitMetadata]}}`. */
        internal fun parseExits(netStatus: JSONObject?): List<GephExit> {
            val exits = netStatus?.optJSONObject("exits") ?: return emptyList()
            val out = ArrayList<GephExit>()
            exits.keys().forEach { key ->
                val tuple = exits.optJSONArray(key) ?: return@forEach
                val desc = tuple.optJSONObject(1) ?: return@forEach
                val meta = tuple.optJSONObject(2)
                val levels = meta?.optJSONArray("allowed_levels")?.let { arr ->
                    (0 until arr.length()).map { arr.optString(it) }
                        .filter { it.isNotBlank() }.toSet()
                }.orEmpty()
                out += GephExit(
                    country = desc.optString("country").trim().uppercase(),
                    city = desc.optString("city").trim(),
                    load = desc.optDouble("load", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                    category = meta?.optString("category", "core")
                        ?.ifBlank { "core" } ?: "core",
                    levels = levels,
                )
            }
            return out.filter { it.country.length == 2 }
        }

        /**
         * geph5-client config. `Config` is deny_unknown_fields at
         * v0.5.5, so every key here is one of upstream's fields.
         * Broker routes/keys verbatim from geph5-app
         * default-config.yaml at geph5-client-v0.5.5.
         */
        internal fun buildConfig(
            secret: String,
            exit: String?,
            dryRun: Boolean,
            socks: String?,
            controlSocket: String,
            cacheFile: String,
        ): JSONObject {
            fun fronted(front: String, host: String) =
                JSONObject().put(
                    "fronted",
                    JSONObject().put("front", front).put("host", host),
                )
            val constraint: Any = when {
                exit.isNullOrBlank() -> "auto"
                exit.contains("|") -> JSONObject().put(
                    "country_city",
                    JSONArray()
                        .put(exit.substringBefore("|").uppercase())
                        .put(exit.substringAfter("|")),
                )
                else -> JSONObject().put("country", exit.uppercase())
            }
            return JSONObject().apply {
                put("socks5_listen", socks ?: JSONObject.NULL)
                put("http_proxy_listen", JSONObject.NULL)
                put("pac_listen", JSONObject.NULL)
                put("control_listen", JSONObject.NULL)
                put("control_listen_unix", controlSocket)
                put("exit_constraint", constraint)
                put("allow_direct", !dryRun)
                put("cache", cacheFile)
                put(
                    "broker",
                    JSONObject().put(
                        "priority_race",
                        JSONObject()
                            .put(
                                "1500",
                                JSONObject().put(
                                    "aws_lambda",
                                    JSONObject()
                                        .put("function_name", "geph-lambda-bouncer")
                                        .put("region", "us-east-1")
                                        .put(
                                            "obfs_key",
                                            "855MJGAMB58MCPJBB97NADJ36D64WM2T:C4TN2M1H68VNMRVCCH57GDV2C5VN6V3RB8QMWP235D0P4RT2ACV7GVTRCHX3EC37",
                                        ),
                                ),
                            )
                            .put("1000", fronted("https://gcore.com/", "broker-gcore.geph.io"))
                            .put("0", fronted("https://fonts.bunny.net/", "geph-broker-d5ff98b7.b-cdn.net"))
                            .put("500", fronted("https://www.cdn77.com/", "1826209743.rsc.cdn77.org")),
                    ),
                )
                put("tunneled_broker", JSONObject().put("direct", "https://broker.geph.io"))
                put(
                    "broker_keys",
                    JSONObject()
                        .put("master", "88c1d2d4197bed815b01a22cadfc6c35aa246dddb553682037a118aebfaa3954")
                        .put("mizaru_free", "0558216cbab7a9c46f298f4c26e171add9af87d0694988b8a8fe52ee932aa754")
                        .put("mizaru_plus", "cf6f58868c6d9459b3a63bc2bd86165631b3e916bad7f62b578cd9614e0bcb3b")
                        .put(
                            "mizaru_bw",
                            "3082010a0282010100d0ae53a794ea37bf2e100cb3a872177ec6c11e8375fdcbf92960ce0293465674eb1426a1841b7622a58979a5ff3f8aa2301a621545e9b90bb39d1a6bfda19d6ca1aae74a3192ddfd2b9558eb652c3c2c22f42bdde272852fb67d93cae5846213512c474bf799844aee019bf718f6fa64223be06364459fc8dec66796b141d450d730c4fffe1cac7df8f05591560afa44bcf274f6c0e2303b39c21ab09d19b459ee594512b8341f3d407c026e2509f42c6d89f82f6a3a36fd5c05ad423cd99ad39089403eb9122ea60ef6648afff65438e8e26ce41fa55b9b18741965c77a627bae947bd38fc345e9adab42d6c458f6e194e4232cfd3f04924d5a5e932fe769610203010001",
                        ),
                )
                put("port_forward", JSONArray())
                put("spoof_dns", false)
                put("passthrough_china", false)
                put("allow_lan", true)
                put("dry_run", dryRun)
                put("credentials", JSONObject().put("secret", secret))
                put(
                    "sess_metadata",
                    JSONObject().put(
                        "filter",
                        JSONObject().put("nsfw", false).put("ads", false),
                    ),
                )
                put("task_limit", JSONObject.NULL)
            }
        }
    }
}

/** geph5 control protocol: newline JSON-RPC 2.0 over a unix socket. */
internal class GephControl(private val socketPath: String) {
    data class Session(
        val protocol: String,
        val country: String,
        val city: String,
        val load: Double,
    )

    data class ConnInfo(val state: String, val sessions: List<Session>) {
        val connected: Boolean get() = state == "Connected" && sessions.isNotEmpty()
    }

    fun call(method: String, params: JSONArray = JSONArray(), timeoutMs: Int = 15_000): Any? {
        LocalSocket().use { socket ->
            socket.connect(
                LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM),
            )
            socket.soTimeout = timeoutMs
            val request = JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", method)
                .put("params", params)
                .put("id", 1)
            socket.outputStream.write((request.toString() + "\n").toByteArray(Charsets.UTF_8))
            socket.outputStream.flush()
            val line = BufferedReader(
                InputStreamReader(socket.inputStream, Charsets.UTF_8),
            ).readLine() ?: throw IOException("Geph closed the control connection")
            val answer = JSONObject(line)
            answer.optJSONObject("error")?.let {
                throw IOException("Geph: ${it.optString("message", "error")}")
            }
            return answer.opt("result")?.takeIf { it != JSONObject.NULL }
        }
    }

    fun reachable(): Boolean = runCatching {
        LocalSocket().use {
            it.connect(
                LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM),
            )
        }
    }.isSuccess

    fun connInfo(): ConnInfo {
        val o = unwrapOk(call("conn_info", timeoutMs = 4_000)) as? JSONObject
            ?: return ConnInfo("Disconnected", emptyList())
        val sessions = o.optJSONArray("sessions")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val s = arr.optJSONObject(i) ?: return@mapNotNull null
                val exit = s.optJSONObject("exit") ?: JSONObject()
                Session(
                    protocol = s.optString("protocol"),
                    country = exit.optString("country").uppercase(),
                    city = exit.optString("city"),
                    load = exit.optDouble("load", 0.0),
                )
            }
        }.orEmpty()
        return ConnInfo(o.optString("state", "Disconnected"), sessions)
    }

    fun netStatus(): JSONObject? =
        unwrapOk(call("net_status", timeoutMs = 20_000)) as? JSONObject

    fun startRegistration(): Int =
        (unwrapOk(call("start_registration", timeoutMs = 30_000)) as? Number)?.toInt()
            ?: throw IOException("Geph returned no registration index")

    fun pollRegistration(index: Int): Pair<Double, String?> {
        val o = unwrapOk(
            call("poll_registration", JSONArray().put(index), 10_000),
        ) as? JSONObject ?: return 0.0 to null
        val secret = if (o.isNull("secret")) null
            else o.optString("secret").takeIf { it.isNotBlank() }
        return o.optDouble("progress", 0.0) to secret
    }

    fun brokerRpc(method: String, params: JSONArray): Any? =
        unwrapOk(call("broker_rpc", JSONArray().put(method).put(params), 20_000))

    fun stop() {
        runCatching { call("stop", timeoutMs = 2_000) }
    }

    companion object {
        fun unwrapOk(value: Any?): Any? {
            if (value is JSONObject && value.length() == 1 && value.has("Ok")) {
                return value.opt("Ok")?.takeIf { it != JSONObject.NULL }
            }
            if (value is JSONObject && value.length() == 1 && value.has("Err")) {
                throw IOException("Geph: ${value.opt("Err")}")
            }
            return value
        }
    }
}
