package com.tipstopnetwork.app.engine.auto

import android.content.Context
import com.tipstopnetwork.app.core.ConnectionStateStore
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeChangeResult
import com.tipstopnetwork.app.engine.canChangeEngineMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The "Auto" engine selection (Armin's request, 2026-12-10): instead of a
 * sixth [EngineMode] — which would leak into every exhaustive `when`, the
 * status stores and the connect overlay — Auto is a separate boolean layered
 * over the existing selection. [com.tipstopnetwork.app.engine.EngineModeStore]
 * keeps holding the user's last real engine, which doubles as the fallback
 * when every probe fails. The service races the engines, then hands the
 * winner to the existing per-engine connect path untouched.
 *
 * Also remembers the winning engine per network (keyed by the same
 * fingerprint learning key the Xray Auto ranking uses) so a repeat connect
 * on the same network goes straight to the winner and only re-races on
 * failure.
 */
class AutoModeStore private constructor(private val appContext: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutableEnabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = mutableEnabled.asStateFlow()

    /**
     * Country lock (Armin's request, 2026-12-11): "" = any country (the
     * original race); otherwise an uppercase ISO code and the race may
     * only pick an engine whose real exit is that country.
     */
    private val mutableLockedCountry = MutableStateFlow(
        normalizeCountry(prefs.getString(KEY_LOCKED_COUNTRY, "")),
    )
    val lockedCountry: StateFlow<String> = mutableLockedCountry.asStateFlow()

    init {
        // Migration (Armin, 2026-12-11): the lock picker used to list
        // every ISO country, including ones no engine can exit in
        // (TR hung the race). A stored lock that is no longer
        // deliverable is cleared once, with a notice for the UI.
        val stored = mutableLockedCountry.value
        if (stored.isNotEmpty() && !AutoLockCountries.isSupported(
                stored,
                psiphonCachedRegions = runCatching {
                    com.tipstopnetwork.app.engine.pow.PowEngineStore
                        .get(appContext).availableRegions()
                }.getOrDefault(emptyList()),
                gephCountries = runCatching {
                    com.tipstopnetwork.app.engine.geph.GephStore
                        .get(appContext).exits.value.map { it.country }
                }.getOrDefault(emptyList()),
            )
        ) {
            prefs.edit()
                .remove(KEY_LOCKED_COUNTRY)
                .putString(KEY_LOCK_CLEARED_NOTICE, stored)
                .apply()
            mutableLockedCountry.value = ""
        }
    }

    /** Country whose stored lock was cleared as undeliverable, once. */
    fun consumeLockClearedNotice(): String? {
        val code = prefs.getString(KEY_LOCK_CLEARED_NOTICE, null)
            ?.takeIf { it.isNotBlank() } ?: return null
        prefs.edit().remove(KEY_LOCK_CLEARED_NOTICE).apply()
        return code
    }

    fun snapshot(): Boolean = mutableEnabled.value

    fun lockedCountrySnapshot(): String = mutableLockedCountry.value

    /** Lock changes apply to the next connect; a live session is untouched. */
    @Synchronized
    fun setLockedCountry(code: String) {
        val next = normalizeCountry(code).takeIf { candidate ->
            AutoLockCountries.isSupported(
                candidate,
                psiphonCachedRegions = runCatching {
                    com.tipstopnetwork.app.engine.pow.PowEngineStore
                        .get(appContext).availableRegions()
                }.getOrDefault(emptyList()),
                gephCountries = runCatching {
                    com.tipstopnetwork.app.engine.geph.GephStore
                        .get(appContext).exits.value.map { it.country }
                }.getOrDefault(emptyList()),
            )
        }.orEmpty()
        if (next == mutableLockedCountry.value) return
        prefs.edit().apply {
            if (next.isEmpty()) remove(KEY_LOCKED_COUNTRY)
            else putString(KEY_LOCKED_COUNTRY, next)
        }.apply()
        mutableLockedCountry.value = next
    }

    /** Same guard as switching engines: never while a session is active. */
    @Synchronized
    fun setEnabled(value: Boolean): EngineModeChangeResult {
        if (value == mutableEnabled.value) return EngineModeChangeResult.APPLIED
        if (!canChangeEngineMode(ConnectionStateStore.state.value)) {
            return EngineModeChangeResult.BLOCKED_WHILE_ACTIVE
        }
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        mutableEnabled.value = value
        return EngineModeChangeResult.APPLIED
    }

    /**
     * Winner cache key: the network plus the country lock, so changing the
     * locked country never reuses a winner recorded for another country
     * (or for no lock).
     */
    private fun winnerKey(networkKey: String, lockCountry: String): String =
        KEY_WINNER_PREFIX + networkKey + "|" + normalizeCountry(lockCountry)

    /** Fresh cached winner for [networkKey], or null when absent/stale. */
    fun cachedWinner(
        networkKey: String,
        lockCountry: String = lockedCountrySnapshot(),
        now: Long = System.currentTimeMillis(),
    ): EngineMode? = cachedWinnerInfo(networkKey, lockCountry, now)?.engine

    /** Fresh cached winner with its probe ping and age base, for the Auto page. */
    fun cachedWinnerInfo(
        networkKey: String,
        lockCountry: String = lockedCountrySnapshot(),
        now: Long = System.currentTimeMillis(),
    ): AutoWinnerInfo? {
        if (networkKey.isBlank()) return null
        val raw = prefs.getString(winnerKey(networkKey, lockCountry), null) ?: return null
        val parts = raw.split('|')
        if (parts.size != 3) return null
        val at = parts[2].toLongOrNull() ?: return null
        if (now - at !in 0..WINNER_TTL_MS) return null
        val engine = EngineMode.entries.firstOrNull { it.id == parts[0] } ?: return null
        return AutoWinnerInfo(engine, parts[1].toLongOrNull() ?: 0L, at)
    }

    fun recordWinner(
        networkKey: String,
        engine: EngineMode,
        pingMs: Long,
        lockCountry: String = lockedCountrySnapshot(),
    ) {
        if (networkKey.isBlank()) return
        prefs.edit()
            .putString(
                winnerKey(networkKey, lockCountry),
                "${engine.id}|$pingMs|${System.currentTimeMillis()}",
            )
            .apply()
    }

    fun clearWinner(networkKey: String, lockCountry: String = lockedCountrySnapshot()) {
        if (networkKey.isBlank()) return
        prefs.edit().remove(winnerKey(networkKey, lockCountry)).apply()
    }

    /** Forget every network's winner (Auto page clear action fallback). */
    fun clearAllWinners() {
        val editor = prefs.edit()
        prefs.all.keys
            .filter { it.startsWith(KEY_WINNER_PREFIX) }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    // ------------------------------------------------------------------
    // Last-connection memory (Armin's request, 2026-12-11): the winner
    // cache above is per network and only remembers the engine, so a
    // repeat Auto connect could still re-race (new network, 6 h passed,
    // process death). This remembers the last *successful* Auto
    // connection itself — engine, config identity, lock, verified exit —
    // in the same app-private prefs, so it survives restarts. The next
    // Auto connect tries it directly first (bounded, verified) and only
    // races when that fails. One global record: the last thing that
    // worked for the user, wherever they are now.
    // ------------------------------------------------------------------

    /** Remembered last successful Auto connection, or null when absent/stale. */
    fun lastConnection(now: Long = System.currentTimeMillis()): AutoLastConnection? {
        val engineId = prefs.getString(KEY_LAST_ENGINE, null) ?: return null
        val engine = EngineMode.entries.firstOrNull { it.id == engineId } ?: return null
        val recordedAt = prefs.getLong(KEY_LAST_AT, 0L)
        if (recordedAt <= 0L || now - recordedAt !in 0..LAST_CONNECTION_TTL_MS) return null
        return AutoLastConnection(
            engine = engine,
            configIdentity = prefs.getString(KEY_LAST_IDENTITY, "").orEmpty(),
            lockCountry = normalizeCountry(prefs.getString(KEY_LAST_LOCK, "")),
            exitIp = prefs.getString(KEY_LAST_EXIT_IP, "").orEmpty(),
            exitCountry = normalizeCountry(prefs.getString(KEY_LAST_EXIT_COUNTRY, "")),
            pingMs = prefs.getLong(KEY_LAST_PING, 0L),
            networkKey = prefs.getString(KEY_LAST_NETWORK, "").orEmpty(),
            recordedAt = recordedAt,
            failures = prefs.getInt(KEY_LAST_FAILURES, 0),
        )
    }

    /** Record a verified Auto success; resets the fast-path strike count. */
    fun recordLastConnection(
        engine: EngineMode,
        configIdentity: String,
        lockCountry: String,
        exitIp: String,
        exitCountry: String,
        pingMs: Long,
        networkKey: String,
    ) {
        prefs.edit()
            .putString(KEY_LAST_ENGINE, engine.id)
            .putString(KEY_LAST_IDENTITY, configIdentity)
            .putString(KEY_LAST_LOCK, normalizeCountry(lockCountry))
            .putString(KEY_LAST_EXIT_IP, exitIp.trim())
            .putString(KEY_LAST_EXIT_COUNTRY, normalizeCountry(exitCountry))
            .putLong(KEY_LAST_PING, pingMs)
            .putString(KEY_LAST_NETWORK, networkKey)
            .putLong(KEY_LAST_AT, System.currentTimeMillis())
            .putInt(KEY_LAST_FAILURES, 0)
            .apply()
    }

    /**
     * One fast-reconnect failure. Returns the strike count; at
     * [LAST_CONNECTION_MAX_FAILURES] the memory is dropped so the next
     * connect races immediately instead of wasting another fast attempt
     * (the race winner then re-records a fresh memory).
     */
    fun recordLastConnectionFailure(): Int {
        val strikes = prefs.getInt(KEY_LAST_FAILURES, 0) + 1
        if (strikes >= LAST_CONNECTION_MAX_FAILURES) {
            clearLastConnection()
        } else {
            prefs.edit().putInt(KEY_LAST_FAILURES, strikes).apply()
        }
        return strikes
    }

    fun clearLastConnection() {
        prefs.edit()
            .remove(KEY_LAST_ENGINE)
            .remove(KEY_LAST_IDENTITY)
            .remove(KEY_LAST_LOCK)
            .remove(KEY_LAST_EXIT_IP)
            .remove(KEY_LAST_EXIT_COUNTRY)
            .remove(KEY_LAST_PING)
            .remove(KEY_LAST_NETWORK)
            .remove(KEY_LAST_AT)
            .remove(KEY_LAST_FAILURES)
            .apply()
    }

    companion object {
        private const val PREFS = "auto_engine_v1"
        private const val KEY_ENABLED = "auto_enabled"
        private const val KEY_LOCKED_COUNTRY = "locked_country"
        private const val KEY_LOCK_CLEARED_NOTICE = "lock_cleared_notice"
        private const val KEY_WINNER_PREFIX = "winner."
        private const val KEY_LAST_ENGINE = "last_engine"
        private const val KEY_LAST_IDENTITY = "last_identity"
        private const val KEY_LAST_LOCK = "last_lock"
        private const val KEY_LAST_EXIT_IP = "last_exit_ip"
        private const val KEY_LAST_EXIT_COUNTRY = "last_exit_country"
        private const val KEY_LAST_PING = "last_ping"
        private const val KEY_LAST_NETWORK = "last_network"
        private const val KEY_LAST_AT = "last_at"
        private const val KEY_LAST_FAILURES = "last_failures"
        /** A network's winner is trusted for 6 hours, then re-raced. */
        const val WINNER_TTL_MS = 6L * 60 * 60 * 1000
        /**
         * The last successful connection is trusted for a week: long
         * enough to survive days away, short enough that a dead server
         * or rotated config is not retried forever. Every success
         * refreshes it, and two fast-path failures drop it sooner.
         */
        const val LAST_CONNECTION_TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val LAST_CONNECTION_MAX_FAILURES = 2

        @Volatile private var instance: AutoModeStore? = null

        fun get(context: Context): AutoModeStore = instance ?: synchronized(this) {
            instance ?: AutoModeStore(context.applicationContext).also { instance = it }
        }

        /** Uppercase ISO alpha-2, or "" for any country / invalid input. */
        fun normalizeCountry(code: String?): String {
            val key = code?.trim()?.uppercase().orEmpty()
            return if (key.length == 2 && key.all { it in 'A'..'Z' }) key else ""
        }
    }
}

/** A network's remembered Auto winner: engine, probe ping, record time. */
data class AutoWinnerInfo(
    val engine: EngineMode,
    val pingMs: Long,
    val recordedAt: Long,
)

/**
 * The last verified Auto connection, persisted across restarts for the
 * one-click fast reconnect. [configIdentity] is an opaque per-engine
 * fingerprint of the configuration that connected (profile/config id,
 * exit country/mode, hashed SSH endpoint — never credentials); the fast
 * path only runs while the current configuration still matches it.
 * [failures] counts consecutive fast-path failures (strikes).
 */
data class AutoLastConnection(
    val engine: EngineMode,
    val configIdentity: String,
    val lockCountry: String,
    val exitIp: String,
    val exitCountry: String,
    val pingMs: Long,
    val networkKey: String,
    val recordedAt: Long,
    val failures: Int,
)
