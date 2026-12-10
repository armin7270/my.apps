package com.tipstopnetwork.app.engine.ssh

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * TIP SSH settings (non-secret part only).
 *
 * Engine 8 mirrors BPB-VPN's SSH mode (bia-pain-bache/BPB-VPN, GPL-3.0;
 * behavior only, original Kotlin here): an SSH session to the user's own
 * server exposed as a local SOCKS5, TUN -> relay -> SOCKS like Panel/Geph.
 * Auth is private key and/or password (+ keyboard-interactive answering the
 * password, like BPB), the host key is TOFU-pinned by SHA256 fingerprint.
 *
 * Secrets (password, private key, passphrase) never enter this state: they
 * live only in app-private prefs and are read back through
 * [SshSettingsStore.secrets] by the coordinator. [hasPassword]/[hasPrivateKey]
 * are presence flags so the UI can show "saved" without seeing the values.
 */
data class SshSettings(
    val host: String = "",
    val port: Int = 22,
    val username: String = "",
    /** Pinned host key fingerprint ("SHA256:…"); empty = trust on first use. */
    val pinnedHostKey: String = "",
    /** SSH keepalive interval in seconds (0 = off). BPB defaults to 15. */
    val keepAliveSeconds: Int = 15,
    val hasPassword: Boolean = false,
    val hasPrivateKey: Boolean = false,
) {
    val isConfigured: Boolean
        get() = host.isNotBlank() && username.isNotBlank() && (hasPassword || hasPrivateKey)

    /** "host:port" for labels/logs (never carries credentials). */
    val serverLabel: String get() = if (host.isBlank()) "" else "$host:$port"

    fun validated(): SshSettings = copy(
        host = host.trim(),
        port = port.coerceIn(1, 65_535),
        username = username.trim(),
        pinnedHostKey = pinnedHostKey.trim(),
        keepAliveSeconds = keepAliveSeconds.coerceIn(0, 300),
    )
}

/** SSH credentials. Read only by the coordinator; never logged, never in UI state. */
data class SshSecrets(
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = "",
)

class SshSettingsStore private constructor(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(load())
    val state: StateFlow<SshSettings> = mutable.asStateFlow()

    fun snapshot(): SshSettings = mutable.value

    /**
     * Persist non-secret settings. Changing host/port drops the pinned host
     * key (it belongs to the old server) unless the block pins a new one —
     * same rule as BPB's SSH settings page.
     */
    @Synchronized
    fun update(block: (SshSettings) -> SshSettings) {
        val old = mutable.value
        var next = block(old).validated()
        if ((next.host != old.host || next.port != old.port) &&
            next.pinnedHostKey == old.pinnedHostKey
        ) {
            next = next.copy(pinnedHostKey = "")
        }
        next = next.copy(
            hasPassword = prefs.getString(KEY_PASSWORD, "").orEmpty().isNotEmpty(),
            hasPrivateKey = prefs.getString(KEY_PRIVATE_KEY, "").orEmpty().isNotEmpty(),
        )
        prefs.edit()
            .putString(KEY_HOST, next.host)
            .putInt(KEY_PORT, next.port)
            .putString(KEY_USERNAME, next.username)
            .putString(KEY_HOST_KEY, next.pinnedHostKey)
            .putInt(KEY_KEEP_ALIVE, next.keepAliveSeconds)
            .apply()
        mutable.value = next
    }

    /** Current credentials from app-private prefs. Coordinator use only. */
    fun secrets(): SshSecrets = SshSecrets(
        password = prefs.getString(KEY_PASSWORD, "").orEmpty(),
        privateKey = prefs.getString(KEY_PRIVATE_KEY, "").orEmpty(),
        passphrase = prefs.getString(KEY_PASSPHRASE, "").orEmpty(),
    )

    /**
     * Save credentials; a null argument keeps the stored value, an empty
     * string clears it. Refreshes the presence flags in [state].
     */
    @Synchronized
    fun saveSecrets(password: String? = null, privateKey: String? = null, passphrase: String? = null) {
        val edit = prefs.edit()
        if (password != null) edit.putString(KEY_PASSWORD, password)
        if (privateKey != null) edit.putString(KEY_PRIVATE_KEY, privateKey)
        if (passphrase != null) edit.putString(KEY_PASSPHRASE, passphrase)
        edit.apply()
        mutable.value = mutable.value.copy(
            hasPassword = prefs.getString(KEY_PASSWORD, "").orEmpty().isNotEmpty(),
            hasPrivateKey = prefs.getString(KEY_PRIVATE_KEY, "").orEmpty().isNotEmpty(),
        )
    }

    /** TOFU: remember the first host key seen for the current server. */
    fun pinHostKey(fingerprint: String) {
        if (fingerprint.isBlank() || mutable.value.pinnedHostKey.isNotBlank()) return
        update { it.copy(pinnedHostKey = fingerprint) }
    }

    fun clearPinnedHostKey() = update { it.copy(pinnedHostKey = "") }

    private fun load(): SshSettings = SshSettings(
        host = prefs.getString(KEY_HOST, "").orEmpty(),
        port = prefs.getInt(KEY_PORT, 22),
        username = prefs.getString(KEY_USERNAME, "").orEmpty(),
        pinnedHostKey = prefs.getString(KEY_HOST_KEY, "").orEmpty(),
        keepAliveSeconds = prefs.getInt(KEY_KEEP_ALIVE, 15),
        hasPassword = prefs.getString(KEY_PASSWORD, "").orEmpty().isNotEmpty(),
        hasPrivateKey = prefs.getString(KEY_PRIVATE_KEY, "").orEmpty().isNotEmpty(),
    ).validated()

    companion object {
        private const val PREFS = "ssh_engine_v1"
        private const val KEY_HOST = "host"
        private const val KEY_PORT = "port"
        private const val KEY_USERNAME = "username"
        private const val KEY_HOST_KEY = "pinned_host_key"
        private const val KEY_KEEP_ALIVE = "keep_alive_seconds"
        private const val KEY_PASSWORD = "password"
        private const val KEY_PRIVATE_KEY = "private_key"
        private const val KEY_PASSPHRASE = "passphrase"

        @Volatile private var instance: SshSettingsStore? = null

        fun get(context: Context): SshSettingsStore = instance ?: synchronized(this) {
            instance ?: SshSettingsStore(context.applicationContext).also { instance = it }
        }
    }
}
