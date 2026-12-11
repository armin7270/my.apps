package com.tipstopnetwork.app.engine.auto

import com.tipstopnetwork.app.engine.pow.PowRegions
import java.util.Locale

/**
 * Countries the Auto country lock can actually deliver (Armin,
 * 2026-12-11: «کشورهایی که سایفون یا تور ندارن … از لیست قفل کلا حذف
 * کن»). The picker lists ONLY these — never the full ISO list — so a
 * lock can never be set to a country no engine can exit in (the TR
 * hang: Psiphon has no Türkiye egress and Tor has no usable TR exit,
 * yet TR was selectable and every probe burned its full budget).
 *
 * Sources of truth, unioned:
 * - Psiphon egress regions ([PowRegions.knownEgress]: bundled list
 *   plus regions Psiphon advertised live and we cached) — serves
 *   TIP PoW and TIP Direct's Psiphon exit chain.
 * - Tor exit countries that are commonly provisioned with real exit
 *   capacity ([TOR_EXIT_COUNTRIES], conservative: only countries with
 *   long-standing exit relays; ExitNodes={cc} StrictNodes still
 *   verifies the real exit, so a dry country fails honestly).
 * - Geph broker countries, when a cached net_status is available
 *   (passed in by the caller; empty before the first Geph session).
 *
 * Xray/Panel/SSH exits depend on the user's configs/servers, so they
 * never add a country to the list by themselves — but under a lock
 * they are still probed and can win when their real exit matches.
 */
object AutoLockCountries {

    /** Tor exits with real, long-standing capacity (conservative). */
    val TOR_EXIT_COUNTRIES: Set<String> = setOf(
        "AT", "AU", "BE", "BG", "CA", "CH", "CZ", "DE", "DK", "EE",
        "ES", "FI", "FR", "GB", "GR", "HR", "HU", "IE", "IS", "IT",
        "JP", "LT", "LU", "LV", "MD", "NL", "NO", "PL", "PT", "RO",
        "RS", "SE", "SG", "SI", "SK", "UA", "US",
    )

    /** Recommended first (nearby / well-provisioned), all supported. */
    val RECOMMENDED: List<String> = listOf(
        "DE", "NL", "GB", "FR", "SE", "CH", "AT", "PL", "FI", "US",
        "CA", "SG", "JP", "AU",
    )

    private fun norm(codes: Collection<String>): Set<String> =
        codes.map { it.trim().uppercase(Locale.US) }
            .filter { it.length == 2 }
            .toSet()

    /** Every country at least one engine can deliver right now. */
    fun supported(
        psiphonCachedRegions: Collection<String> = emptyList(),
        gephCountries: Collection<String> = emptyList(),
    ): Set<String> =
        PowRegions.knownEgress(psiphonCachedRegions) +
            TOR_EXIT_COUNTRIES +
            norm(gephCountries)

    fun isSupported(
        code: String,
        psiphonCachedRegions: Collection<String> = emptyList(),
        gephCountries: Collection<String> = emptyList(),
    ): Boolean {
        val lock = code.trim().uppercase(Locale.US)
        return lock.isEmpty() ||
            lock in supported(psiphonCachedRegions, gephCountries)
    }

    /** Picker order: recommended supported first, then the rest A–Z. */
    fun pickerOrder(
        psiphonCachedRegions: Collection<String> = emptyList(),
        gephCountries: Collection<String> = emptyList(),
    ): List<String> {
        val all = supported(psiphonCachedRegions, gephCountries)
        return RECOMMENDED.filter { it in all } +
            (all - RECOMMENDED.toSet()).sorted()
    }

    /**
     * Which engines can deliver [code], for the honest UI note.
     * Xray/Panel/SSH are config-dependent and reported separately by
     * the caller, never promised here.
     */
    fun enginesFor(
        code: String,
        psiphonCachedRegions: Collection<String> = emptyList(),
        gephCountries: Collection<String> = emptyList(),
    ): List<String> {
        val lock = code.trim().uppercase(Locale.US)
        return buildList {
            if (lock in PowRegions.knownEgress(psiphonCachedRegions)) {
                add("TIP PoW")
                add("TIP Direct")
            }
            if (lock in TOR_EXIT_COUNTRIES) add("Tor")
            if (lock in norm(gephCountries)) add("Geph")
        }
    }
}
