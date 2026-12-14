package com.tipstopnetwork.app.engine.ssh

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchChangedHostKeyException
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import com.tipstopnetwork.app.engine.auto.AutoProbeOutcome
import com.tipstopnetwork.app.engine.scanner.EngineScanReport
import com.tipstopnetwork.app.engine.scanner.EngineScanStore
import com.tipstopnetwork.app.engine.tor.TorTunRelayConfig
import com.tipstopnetwork.app.engine.wireguard.WgProbe
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.mci.DomesticDirect
import com.tipstopnetwork.app.mci.DomesticSocksSplit
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import com.tipstopnetwork.app.settings.CONNECTION_MODE_PROXY
import com.tipstopnetwork.app.settings.NetworkGuardStore
import com.tipstopnetwork.app.settings.TunBackend
import com.tipstopnetwork.app.vpn.ExitIpInfoRepository
import com.tipstopnetwork.app.vpn.LivePing
import com.tipstopnetwork.app.vpn.SocksTunRelay
import com.tipstopnetwork.app.vpn.TunStats
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * TIP SSH coordinator (Engine 7): an SSH session to the user's own server
 * exposed as a loopback SOCKS5 ([SshSocksServer] over JSch direct-tcpip
 * channels), fronted by the Iran split ([DomesticSocksSplit], Tor/Geph
 * pattern) and the TUN relay. Mirrors BPB-VPN's SSH mode
 * (bia-pain-bache/BPB-VPN, GPL-3.0; behavior only, original Kotlin here):
 * key and/or password auth (keyboard-interactive answers the password),
 * TOFU host-key pinning by SHA256 fingerprint, keepalives, reconnect with
 * backoff when the session drops, auth/host-key failures are fatal.
 *
 * SSH carries TCP only: the relay runs with UDP blocked (Tor's pattern,
 * dead UDP sessions freed in 1 s so QUIC falls back to TCP) and fake-DNS,
 * so names are resolved by the SSH server, never the ISP resolver.
 * Block/Chain/sanction-bypass are Xray-config features and do not apply
 * here; Iran-direct and pause ride the split like Geph.
 *
 * Connected is published only after a real request passes through the
 * SOCKS path — the app's real-traffic rule — and the verified exit
 * IP/country is logged like Panel/Geph.
 */
internal class SshConnectionCoordinator(private val service: VpnService) {
    private val app = service.applicationContext
    private val tunRelay = SocksTunRelay()
    private val opMutex = Mutex()
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var session: LiveSession? = null
    @Volatile private var ssh: Session? = null
    @Volatile private var fatalError: String? = null
    private val stopping = AtomicBoolean(true)
    private val socksServer = SshSocksServer { host, port -> dial(host, port) }

    private data class LiveSession(
        val enginePort: Int,
        val frontPort: Int,
        val proxyMode: Boolean,
        val serverLabel: String,
    )

    /** The port device traffic enters (the Iran split in front of SSH). */
    fun socksPort(): Int = session?.frontPort ?: 0

    fun isRunning(): Boolean {
        val s = session ?: return false
        return fatalError == null && socksServer.isRunning() &&
            (s.proxyMode || tunRelay.isRunning())
    }

    /** Pause rides the Iran split's direct-only mode; SSH always fronts with it. */
    fun supportsPause(): Boolean = session != null

    fun tunStats(): TunStats = runCatching { tunRelay.stats() }.getOrDefault(TunStats.ZERO)

    fun activeLabel(): String = session?.serverLabel.orEmpty()

    suspend fun connect(
        settings: AdvancedSettingsData,
        backend: TunBackend,
        lockCountry: String = "",
        establishTun: (AdvancedSettingsData) -> ParcelFileDescriptor?,
    ) = withContext(Dispatchers.IO) {
        opMutex.withLock {
            stopLocked()
            val s = settings.validated()
            val proxyMode = s.connectionMode == CONNECTION_MODE_PROXY
            val started = SystemClock.elapsedRealtime()
            val store = SshSettingsStore.get(app)
            val sshSettings = store.snapshot().validated()
            try {
                checkConfigured(sshSettings)
                // fix368: one configured server = a 1/1 scan, reported
                // honestly instead of exempting SSH from the scan step.
                EngineScanStore.begin("ssh", 1, "configured-server")
                publish(SshPhase.STARTING, "در حال اتصال SSH به ${sshSettings.serverLabel}…", started, sshSettings)
                coroutineContext.ensureActive()
                stopping.set(false)
                fatalError = null
                ssh = openSession(store, sshSettings, CONNECT_TIMEOUT_MS)
                coroutineContext.ensureActive()
                val enginePort = WgProbe.freePort()
                check(socksServer.start(enginePort)) { "SSH SOCKS could not listen on $enginePort" }
                publish(SshPhase.VERIFYING, "در حال بررسی ترافیک واقعی…", started, sshSettings)
                val latency = LivePing.measure("127.0.0.1", enginePort, PROBE_MS)
                    ?: LivePing.measure("127.0.0.1", enginePort, PROBE_MS)
                    ?: throw IllegalStateException(
                        "no answer through SSH server ${sshSettings.serverLabel}",
                    )
                coroutineContext.ensureActive()
                // Auto country lock: the exit is the user's server country,
                // unknown until verified through the engine SOCKS port.
                val lock = lockCountry.trim().uppercase()
                if (lock.isNotEmpty()) {
                    val country = ExitIpInfoRepository.get(app)
                        .lookupViaBlocking(enginePort)
                        ?.countryCode?.trim()?.uppercase().orEmpty()
                    if (country != lock) {
                        throw IllegalStateException(
                            "SSH server exit country " +
                                "${country.ifBlank { "unknown" }} does not match " +
                                "locked country $lock",
                        )
                    }
                }
                // Iran split always in front: Iran-direct when enabled, and
                // pause (direct-only) works in both modes like Geph/Tor.
                val iranDirect = NetworkGuardStore.get(app).snapshot().iranDirect
                DomesticDirect.ensure(app)
                DomesticDirect.applyEnabled(iranDirect)
                val frontPort = if (proxyMode) s.socksPort else WgProbe.freePort()
                check(DomesticSocksSplit.start(frontPort, enginePort)) {
                    "Iran split failed on $frontPort -> $enginePort"
                }
                val live = LiveSession(enginePort, frontPort, proxyMode, sshSettings.serverLabel)
                if (!proxyMode) startTun(s, backend, live, establishTun)
                session = live
                SshStatusStore.socksPort = frontPort
                publish(
                    SshPhase.CONNECTED,
                    "وصل شد · SSH · ${sshSettings.serverLabel}",
                    started,
                    sshSettings,
                    latencyMs = latency,
                )
                EngineScanStore.report(
                    EngineScanReport(
                        "ssh", 1, 1, 1,
                        selected = sshSettings.serverLabel, source = "configured-server",
                        detail = "${latency}ms real-traffic verified",
                    ),
                )
                AppLogRepository.success(
                    LogSource.SERVICE,
                    "[SSH] connected ${sshSettings.serverLabel} ${latency}ms in " +
                        "${SystemClock.elapsedRealtime() - started}ms proxy=$proxyMode",
                )
                startReconnectWatcher(store, sshSettings)
                verifyExitAsync(live)
            } catch (cancelled: CancellationException) {
                runCatching { DomesticSocksSplit.stop() }
                stopLocked()
                SshStatusStore.reset()
                throw cancelled
            } catch (error: Throwable) {
                runCatching { DomesticSocksSplit.stop() }
                stopLocked()
                publish(
                    SshPhase.FAILED,
                    error.message.orEmpty().ifBlank { "TIP SSH connect failed" }.take(160),
                    started,
                    sshSettings,
                )
                throw error
            }
        }
    }

    /**
     * Auto-race probe: one real SSH connect + SOCKS ping, clean teardown.
     * Skipped entirely when SSH is not configured; never touches a live
     * session and never publishes Connected.
     */
    suspend fun probe(
        settings: AdvancedSettingsData,
        timeoutMs: Long,
        lockCountry: String = "",
    ): AutoProbeOutcome? =
        withContext(Dispatchers.IO) {
            if (session != null) return@withContext null
            opMutex.withLock {
                if (session != null) return@withLock null
                val store = SshSettingsStore.get(app)
                val sshSettings = store.snapshot().validated()
                if (!sshSettings.isConfigured) return@withLock null
                var probeSsh: Session? = null
                val probeServer = SshSocksServer { host, port ->
                    openChannel(probeSsh, host, port)
                }
                try {
                    probeSsh = openSession(store, sshSettings, PROBE_CONNECT_TIMEOUT_MS)
                    val port = WgProbe.freePort()
                    if (!probeServer.start(port)) return@withLock null
                    val ping = LivePing.measure("127.0.0.1", port, PROBE_MS)
                        ?.takeIf { it in 1..timeoutMs }
                        ?: return@withLock null
                    val lock = lockCountry.trim().uppercase()
                    if (lock.isEmpty()) {
                        AutoProbeOutcome(ping)
                    } else {
                        val country = ExitIpInfoRepository.get(app)
                            .lookupViaBlocking(port)
                            ?.countryCode?.trim()?.uppercase().orEmpty()
                        if (country != lock) {
                            AppLogRepository.warning(
                                LogSource.SERVICE,
                                "[SSH] probe exit country=" +
                                    "${country.ifBlank { "unknown" }} does not " +
                                    "match lock $lock",
                            )
                            null
                        } else {
                            AutoProbeOutcome(ping, country)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                } finally {
                    probeServer.stop()
                    runCatching { probeSsh?.disconnect() }
                }
            }
        }

    /** One real request through the front SOCKS port. */
    suspend fun healthy(): Boolean = withContext(Dispatchers.IO) {
        val port = socksPort().takeIf { it > 0 } ?: return@withContext false
        fatalError == null && ssh?.isConnected == true &&
            LivePing.measure("127.0.0.1", port, 8_000) != null
    }

    fun stop() {
        session?.let { runCatching { DomesticSocksSplit.stop() } }
        session = null
        SshStatusStore.socksPort = 0
        stopLocked()
    }

    // ── internals ────────────────────────────────────────────────────────────

    private fun checkConfigured(settings: SshSettings) {
        check(settings.host.isNotBlank() && settings.username.isNotBlank()) {
            "No SSH server yet — add host and username in TIP SSH settings"
        }
        check(settings.hasPassword || settings.hasPrivateKey) {
            "No SSH password or private key yet — add one in TIP SSH settings"
        }
    }

    /**
     * Opens and authenticates one SSH session. The socket is protected
     * before connecting so the session itself never loops into the TUN.
     * Throws with a user-readable message on auth/host-key/key problems.
     */
    private fun openSession(
        store: SshSettingsStore,
        settings: SshSettings,
        connectTimeoutMs: Int,
    ): Session {
        val secrets = store.secrets()
        val jsch = JSch()
        if (secrets.privateKey.isNotBlank()) {
            validatePrivateKey(secrets.privateKey)
            try {
                jsch.addIdentity(
                    "tip-ssh",
                    secrets.privateKey.toByteArray(Charsets.UTF_8),
                    null,
                    secrets.passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8),
                )
            } catch (error: JSchException) {
                throw IllegalStateException(privateKeyError(secrets.privateKey, error))
            }
        }
        val repo = TofuHostKeyRepository(store)
        val session = jsch.getSession(settings.username, settings.host, settings.port)
        session.setHostKeyRepository(repo)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig(
            "PreferredAuthentications",
            when {
                secrets.privateKey.isNotBlank() && secrets.password.isNotEmpty() ->
                    "publickey,password,keyboard-interactive"
                secrets.privateKey.isNotBlank() -> "publickey"
                else -> "password,keyboard-interactive"
            },
        )
        if (secrets.password.isNotEmpty()) session.setPassword(secrets.password)
        session.setUserInfo(SshUserInfo(secrets.password))
        session.setSocketFactory(ProtectingSocketFactory(connectTimeoutMs))
        if (settings.keepAliveSeconds > 0) {
            runCatching { session.setServerAliveInterval(settings.keepAliveSeconds * 1000) }
            runCatching { session.setServerAliveCountMax(3) }
        }
        try {
            session.connect(connectTimeoutMs)
        } catch (error: JSchChangedHostKeyException) {
            runCatching { session.disconnect() }
            throw IllegalStateException(
                "SSH host key changed for ${settings.serverLabel} " +
                    "(pinned ${settings.pinnedHostKey}, server sent ${repo.changedTo.orEmpty()}). " +
                    "If you trust the new key, reset the pinned key in TIP SSH settings.",
            )
        } catch (error: JSchException) {
            runCatching { session.disconnect() }
            val message = error.message.orEmpty()
            throw IllegalStateException(
                when {
                    message.contains("Auth fail", ignoreCase = true) ->
                        "SSH login failed for ${settings.serverLabel} — wrong username, password or key"
                    message.contains("timeout", ignoreCase = true) ->
                        "SSH server ${settings.serverLabel} did not answer in time"
                    else -> "SSH connect to ${settings.serverLabel} failed: ${message.take(120)}"
                },
            )
        }
        repo.learned?.let { fingerprint ->
            store.pinHostKey(fingerprint)
            AppLogRepository.info(
                LogSource.SERVICE,
                "[SSH] pinned host key for ${settings.serverLabel}: $fingerprint",
            )
        }
        return session
    }

    /** BPB's private-key sanity checks, same user-facing wording. */
    private fun validatePrivateKey(key: String) {
        val trimmed = key.trim()
        when {
            trimmed.contains("PuTTY-User-Key-File") -> throw IllegalStateException(
                "PuTTY (.ppk) keys aren't supported: in PuTTYgen, export it as an OpenSSH key",
            )
            trimmed.startsWith("ssh-") || trimmed.startsWith("ecdsa-") ||
                trimmed.startsWith("sk-") -> throw IllegalStateException(
                "That is a public key: paste the private key in TIP SSH settings",
            )
            !trimmed.contains("PRIVATE KEY") -> throw IllegalStateException(
                "The private key isn't valid: paste the whole key, with its BEGIN and END lines",
            )
        }
    }

    private fun privateKeyError(key: String, error: JSchException): String {
        val message = error.message.orEmpty()
        return when {
            message.contains("passphrase", ignoreCase = true) ||
                message.contains("decrypt", ignoreCase = true) ->
                "The private key is encrypted or the passphrase is wrong"
            else -> "The private key can't be read: check that it is complete and unchanged"
        }
    }

    /**
     * Reconnect loop (BPB pattern): when the session drops, retry with
     * backoff while SOCKS dials wait; auth/host-key failures are fatal and
     * surface through the service watchdog instead of looping forever.
     */
    private fun startReconnectWatcher(store: SshSettingsStore, settings: SshSettings) {
        Thread({
            var backoffMs = 1_000L
            while (!stopping.get() && session != null) {
                Thread.sleep(2_000)
                if (stopping.get() || session == null) break
                if (ssh?.isConnected == true) {
                    backoffMs = 1_000L
                    continue
                }
                if (fatalError != null) break
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[SSH] session lost; reconnecting to ${settings.serverLabel}",
                )
                var reconnected = false
                while (!stopping.get() && session != null && fatalError == null) {
                    try {
                        val next = openSession(store, settings, CONNECT_TIMEOUT_MS)
                        if (stopping.get() || session == null) {
                            runCatching { next.disconnect() }
                            break
                        }
                        ssh = next
                        reconnected = true
                        backoffMs = 1_000L
                        AppLogRepository.success(
                            LogSource.SERVICE,
                            "[SSH] reconnected to ${settings.serverLabel}",
                        )
                        break
                    } catch (error: Throwable) {
                        val message = error.message.orEmpty()
                        if (message.contains("host key changed") ||
                            message.contains("login failed")
                        ) {
                            fatalError = message
                            AppLogRepository.error(
                                LogSource.SERVICE,
                                "[SSH] reconnect stopped: $message",
                            )
                            break
                        }
                        Thread.sleep(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                    }
                }
                if (!reconnected && fatalError != null) break
            }
        }, "ssh-reconnect").apply { isDaemon = true; start() }
    }

    /** SOCKS dial: wait briefly for a reconnect, then open a channel. */
    private fun dial(host: String, port: Int): SshChannelStreams? {
        val deadline = SystemClock.elapsedRealtime() + DIAL_WAIT_MS
        while (true) {
            if (stopping.get() || fatalError != null) return null
            val current = ssh
            if (current?.isConnected == true) return openChannel(current, host, port)
            if (SystemClock.elapsedRealtime() >= deadline) return null
            Thread.sleep(200)
        }
    }

    private fun openChannel(session: Session?, host: String, port: Int): SshChannelStreams? {
        val current = session?.takeIf { it.isConnected } ?: return null
        return try {
            val channel = current.openChannel("direct-tcpip") as ChannelDirectTCPIP
            channel.setHost(host)
            channel.setPort(port)
            channel.setOrgIPAddress("127.0.0.1")
            channel.setOrgPort(0)
            val input = channel.inputStream
            val output = channel.outputStream
            channel.connect(CHANNEL_TIMEOUT_MS)
            object : SshChannelStreams {
                override val input: InputStream = input
                override val output: OutputStream = output
                override fun close() {
                    runCatching { channel.disconnect() }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun startTun(
        s: AdvancedSettingsData,
        backend: TunBackend,
        live: LiveSession,
        establishTun: (AdvancedSettingsData) -> ParcelFileDescriptor?,
    ) {
        val mtu = TorTunRelayConfig.relayMtu(appMtu = s.tunMtu)
        val descriptor = checkNotNull(establishTun(s.copy(tunMtu = mtu))) {
            "Android could not establish the VPN interface"
        }
        tun = descriptor
        try {
            // SSH is TCP-only: UDP blocked (1 s session free, QUIC falls
            // back to TCP), DNS via fake-DNS map -> domain CONNECTs resolved
            // by the SSH server. Same relay shape as Tor.
            tunRelay.start(
                service, backend, descriptor,
                SocksTunRelay.Config(live.frontPort, mtu, udp = false, fakeDns = TorTunRelayConfig.MAP_DNS),
            ) {
                "ssh/hev.yml" to TorTunRelayConfig.yaml(
                    mtu = mtu,
                    socksPort = live.frontPort,
                    tunIpv4 = s.tunAddress,
                    blockUdp = true,
                    bigBuffers = s.bigBuffers,
                )
            }
        } catch (error: Throwable) {
            tun = null
            runCatching { descriptor.close() }
            throw error
        }
    }

    /** Ground-truth exit check through the front SOCKS path (Panel pattern). */
    private fun verifyExitAsync(live: LiveSession) {
        kotlin.concurrent.thread(isDaemon = true, name = "ssh-exit-verify") {
            val verified = ExitIpInfoRepository.get(app).lookupViaBlocking(live.frontPort)
                ?: return@thread
            AppLogRepository.info(
                LogSource.SERVICE,
                "[SSH] verified exit ip=${verified.ipAddress} " +
                    "country=${verified.countryCode} provider=${verified.provider} " +
                    "server=${live.serverLabel}",
            )
            if (session === live) {
                SshStatusStore.update {
                    it.copy(
                        exitIp = verified.ipAddress,
                        countryCode = verified.countryCode.trim().uppercase(),
                    )
                }
            }
        }
    }

    private fun stopLocked() {
        stopping.set(true)
        runCatching { tunRelay.stop() }
        tun?.let { runCatching { it.close() } }
        tun = null
        runCatching { socksServer.stop() }
        runCatching { ssh?.disconnect() }
        ssh = null
        fatalError = null
    }

    private fun publish(
        phase: SshPhase,
        detail: String,
        startedAt: Long,
        settings: SshSettings,
        latencyMs: Long? = null,
    ) {
        SshStatusStore.update {
            it.copy(
                phase = phase,
                detail = detail,
                latencyMs = latencyMs ?: it.latencyMs,
                serverLabel = settings.serverLabel,
                startedAt = startedAt,
            )
        }
    }

    /** TOFU pinning: first key learned, later mismatch is a hard failure. */
    private class TofuHostKeyRepository(
        private val store: SshSettingsStore,
    ) : HostKeyRepository {
        @Volatile var learned: String? = null
            private set
        @Volatile var changedTo: String? = null
            private set

        override fun check(host: String?, key: ByteArray?): Int {
            if (key == null) return HostKeyRepository.CHANGED
            val got = fingerprint(key)
            val pinned = store.snapshot().pinnedHostKey
            return when {
                pinned.isBlank() -> {
                    learned = got
                    HostKeyRepository.OK
                }
                pinned == got -> HostKeyRepository.OK
                else -> {
                    changedTo = got
                    HostKeyRepository.CHANGED
                }
            }
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID(): String = "tip-ssh"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()

        companion object {
            /** OpenSSH SHA256 fingerprint format, same as BPB/OpenSSH. */
            fun fingerprint(key: ByteArray): String {
                val digest = MessageDigest.getInstance("SHA-256").digest(key)
                val encoded = Base64.encodeToString(digest, Base64.NO_WRAP).trimEnd('=')
                return "SHA256:$encoded"
            }
        }
    }

    /** Password + keyboard-interactive answers; never prompts interactively. */
    private class SshUserInfo(private val password: String) : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = null
        override fun getPassword(): String = password
        override fun promptPassword(message: String?): Boolean = password.isNotEmpty()
        override fun promptPassphrase(message: String?): Boolean = false
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) = Unit
        override fun promptKeyboardInteractive(
            destination: String?,
            name: String?,
            instruction: String?,
            prompt: Array<String>?,
            echo: BooleanArray?,
        ): Array<String> = Array(prompt?.size ?: 0) { password }
    }

    /** Protected socket factory so the SSH session bypasses our own TUN. */
    private inner class ProtectingSocketFactory(
        private val connectTimeoutMs: Int,
    ) : SocketFactory {
        override fun createSocket(host: String, port: Int): Socket {
            val socket = Socket()
            socket.tcpNoDelay = true
            runCatching { service.protect(socket) }
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            return socket
        }

        override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
        override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000
        const val PROBE_CONNECT_TIMEOUT_MS = 15_000
        const val CHANNEL_TIMEOUT_MS = 10_000
        const val PROBE_MS = 10_000
        const val DIAL_WAIT_MS = 20_000L
    }
}
