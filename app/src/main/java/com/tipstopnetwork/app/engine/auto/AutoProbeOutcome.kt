package com.tipstopnetwork.app.engine.auto

/**
 * One Auto-race probe result: the real ping through the engine's SOCKS
 * port, plus the exit country verified through that same SOCKS port when
 * a country lock is on (null when no lock is set, or when the engine's
 * exit is trusted by construction — Geph's broker-reported exit). A probe
 * whose verified exit does not match the lock returns null instead, so a
 * wrong-country engine can never win the race.
 */
data class AutoProbeOutcome(
    val pingMs: Long,
    val exitCountry: String? = null,
)
