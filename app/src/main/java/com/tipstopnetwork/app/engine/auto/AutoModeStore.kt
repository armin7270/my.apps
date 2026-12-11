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
class AutoModeStore private constructor(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutableEnabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = mutableEnabled.asStateFlow()

    fun snapshot(): Boolean = mutableEnabled.value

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

    /** Fresh cached winner for [networkKey], or null when absent/stale. */
    fun cachedWinner(networkKey: String, now: Long = System.currentTimeMillis()): EngineMode? =
        cachedWinnerInfo(networkKey, now)?.engine

    /** Fresh cached winner with its probe ping and age base, for the Auto page. */
    fun cachedWinnerInfo(
        networkKey: String,
        now: Long = System.currentTimeMillis(),
    ): AutoWinnerInfo? {
        if (networkKey.isBlank()) return null
        val raw = prefs.getString(KEY_WINNER_PREFIX + networkKey, null) ?: return null
        val parts = raw.split('|')
        if (parts.size != 3) return null
        val at = parts[2].toLongOrNull() ?: return null
        if (now - at !in 0..WINNER_TTL_MS) return null
        val engine = EngineMode.entries.firstOrNull { it.id == parts[0] } ?: return null
        return AutoWinnerInfo(engine, parts[1].toLongOrNull() ?: 0L, at)
    }

    fun recordWinner(networkKey: String, engine: EngineMode, pingMs: Long) {
        if (networkKey.isBlank()) return
        prefs.edit()
            .putString(
                KEY_WINNER_PREFIX + networkKey,
                "${engine.id}|$pingMs|${System.currentTimeMillis()}",
            )
            .apply()
    }

    fun clearWinner(networkKey: String) {
        if (networkKey.isBlank()) return
        prefs.edit().remove(KEY_WINNER_PREFIX + networkKey).apply()
    }

    /** Forget every network's winner (Auto page clear action fallback). */
    fun clearAllWinners() {
        val editor = prefs.edit()
        prefs.all.keys
            .filter { it.startsWith(KEY_WINNER_PREFIX) }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    companion object {
        private const val PREFS = "auto_engine_v1"
        private const val KEY_ENABLED = "auto_enabled"
        private const val KEY_WINNER_PREFIX = "winner."
        /** A network's winner is trusted for 6 hours, then re-raced. */
        const val WINNER_TTL_MS = 6L * 60 * 60 * 1000

        @Volatile private var instance: AutoModeStore? = null

        fun get(context: Context): AutoModeStore = instance ?: synchronized(this) {
            instance ?: AutoModeStore(context.applicationContext).also { instance = it }
        }
    }
}

/** A network's remembered Auto winner: engine, probe ping, record time. */
data class AutoWinnerInfo(
    val engine: EngineMode,
    val pingMs: Long,
    val recordedAt: Long,
)
