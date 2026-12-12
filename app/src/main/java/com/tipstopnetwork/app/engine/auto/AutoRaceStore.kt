package com.tipstopnetwork.app.engine.auto

import com.tipstopnetwork.app.engine.EngineMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AutoProbeState { PENDING, PROBING, DONE, FAILED, SKIPPED }

data class AutoProbeEntry(
    val engine: EngineMode,
    val state: AutoProbeState = AutoProbeState.PENDING,
    val pingMs: Long? = null,
    /** Verified exit country when a country lock is on, else null. */
    val exitCountry: String? = null,
)

data class AutoRaceSnapshot(
    val active: Boolean = false,
    val entries: List<AutoProbeEntry> = emptyList(),
    val winner: EngineMode? = null,
    val startedAt: Long = 0L,
    /** Parallel clean-IP/config scan note shown as a live step. */
    val scanNote: String = "",
    /** Detected operator (Irancell/MCI/Rightel/TCI…) shown as a live step. */
    val operatorNote: String = "",
)

/**
 * Live state of the Auto engine race, published by the service while it
 * probes and rendered by the connect overlay as visible steps (engine name
 * + live ping), the same presentation as the other engines' steppers.
 * [winner] stays set after the race so the home subtitle can show which
 * engine Auto picked; it clears on the next race or when Auto is turned off.
 */
object AutoRaceStore {
    private val mutable = MutableStateFlow(AutoRaceSnapshot())
    val snapshot: StateFlow<AutoRaceSnapshot> = mutable.asStateFlow()

    @Synchronized
    fun begin(order: List<EngineMode>) {
        mutable.value = AutoRaceSnapshot(
            active = true,
            entries = order.map { AutoProbeEntry(it) },
            startedAt = System.currentTimeMillis(),
        )
    }

    @Synchronized
    fun probing(engine: EngineMode) = update(engine, AutoProbeState.PROBING, null)

    @Synchronized
    fun done(engine: EngineMode, pingMs: Long, exitCountry: String? = null) =
        update(engine, AutoProbeState.DONE, pingMs, exitCountry)

    @Synchronized
    fun failed(engine: EngineMode) = update(engine, AutoProbeState.FAILED, null)

    @Synchronized
    fun skipped(engine: EngineMode) = update(engine, AutoProbeState.SKIPPED, null)

    /** Race over: [winner] is about to connect (null = every probe failed). */
    @Synchronized
    fun scan(note: String) {
        if (mutable.value.entries.isEmpty()) return
        mutable.value = mutable.value.copy(scanNote = note)
    }

    @Synchronized
    fun operator(note: String) {
        mutable.value = mutable.value.copy(operatorNote = note)
    }

    @Synchronized
    fun finish(winner: EngineMode?) {
        mutable.value = mutable.value.copy(active = false, winner = winner)
    }

    @Synchronized
    fun reset() {
        mutable.value = AutoRaceSnapshot()
    }

    private fun update(
        engine: EngineMode,
        state: AutoProbeState,
        pingMs: Long?,
        exitCountry: String? = null,
    ) {
        val current = mutable.value
        if (!current.active) return
        mutable.value = current.copy(
            entries = current.entries.map {
                if (it.engine == engine) {
                    it.copy(
                        state = state,
                        pingMs = pingMs ?: it.pingMs,
                        exitCountry = exitCountry ?: it.exitCountry,
                    )
                } else {
                    it
                }
            },
        )
    }
}
