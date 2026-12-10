package com.tipstopnetwork.app.simorgh.auto

import com.tipstopnetwork.app.engine.EngineMode

/**
 * Minimal stand-in for Blackdey's Auto orchestrator (simorgh/auto), ported for
 * Phase 3 (Foxy) only: the Firefox VPN coordinator asks this object whether it
 * is running inside an Auto attempt and what budget that attempt has left.
 *
 * TipsTopNetwork does not ship the Auto orchestrator itself, so nothing is
 * ever running here: [running] is always false and [remainingMs] always null,
 * which makes the coordinator use its full manual budget — exactly the
 * source's behavior outside Auto. [timeoutMs] keeps the source's per-engine
 * whole-attempt budget table verbatim (AGPL-3.0) so a future Auto port can
 * take over this file without touching the engines.
 */
object AutoConnector {
    fun running(): Boolean = false

    fun remainingMs(nowMs: Long = System.currentTimeMillis()): Long? = null

    internal const val UNPROVEN_ROUTE_TIMEOUT_MS = 40_000L

    fun timeoutMs(mode: EngineMode): Long = when (mode) {
        EngineMode.TOR_WEBTUNNEL -> 150_000L
        EngineMode.UAC_POW -> 120_000L
        EngineMode.FOXY_FIREFOX -> 180_000L
        EngineMode.WIREGUARD -> 120_000L
        // Its first connect also makes the free account (a proof-of-work puzzle, about a minute).
        EngineMode.GEPH -> 180_000L
        EngineMode.UAC_DIRECT -> 60_000L
        EngineMode.XRAY_CF -> 75_000L
        // Falcon connects through the Xray core with a plain profile, like XRAY_CF.
        EngineMode.FALCON -> 75_000L
    }
}
