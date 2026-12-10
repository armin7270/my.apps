package com.tipstopnetwork.app.engine.geph

import org.json.JSONObject

/** One Geph exit server, as the network lists it (net_status). */
data class GephExit(
    val key: String,
    val country: String,
    val city: String,
    /** 0..1, how busy the server is. */
    val load: Double,
    /** `core` or `streaming`; `auto` only ever picks core. */
    val category: String,
    /** Account levels allowed on it: "Free", "Plus". Empty means every level. */
    val levels: Set<String>,
) {
    val streaming: Boolean get() = category.equals("streaming", ignoreCase = true)
    fun allows(level: GephLevel): Boolean =
        levels.isEmpty() || if (level == GephLevel.FREE) "Free" in levels else "Plus" in levels
}

object GephExits {

    data class Country(val code: String, val exits: List<GephExit>) {
        val cities: List<String> get() = exits.map { it.city }.filter { it.isNotBlank() }.distinct()
        val lightestLoad: Double get() = exits.minOfOrNull { it.load } ?: 1.0
        fun usable(level: GephLevel): Boolean = exits.any { it.allows(level) }
    }

    /** net_status: `{exits: {key: [pubkey, ExitDescriptor, ExitMetadata]}}`. */
    fun parse(netStatus: JSONObject?): List<GephExit> {
        val exits = netStatus?.optJSONObject("exits") ?: return emptyList()
        val out = ArrayList<GephExit>()
        exits.keys().forEach { key ->
            val tuple = exits.optJSONArray(key) ?: return@forEach
            val desc = tuple.optJSONObject(1) ?: return@forEach
            val meta = tuple.optJSONObject(2)
            val levels = meta?.optJSONArray("allowed_levels")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.toSet()
            }.orEmpty()
            out += GephExit(
                key = key,
                country = desc.optString("country").trim().uppercase(),
                city = desc.optString("city").trim(),
                load = desc.optDouble("load", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                category = meta?.optString("category", "core")?.ifBlank { "core" } ?: "core",
                levels = levels,
            )
        }
        return out.filter { it.country.length == 2 }
    }

    /**
     * Grouped by country. With a [level], only what that level may use (a free account never
     * sees a Plus-only country); with null, every country the network lists — the picker uses
     * this so Plus-only countries are VISIBLE (badged) instead of silently missing.
     */
    fun countries(exits: List<GephExit>, level: GephLevel?): List<Country> =
        exits.filter { level == null || it.allows(level) }
            .groupBy { it.country }
            .map { (code, list) -> Country(code, list.sortedBy { it.load }) }
            .sortedWith(compareBy<Country> { it.lightestLoad }.thenBy { it.code })

    /**
     * The exit to ask for on «automatic»: the country with the lowest measured latency that this
     * account may use, measured within [maxAgeMs]. Null hands the choice to Geph's own `auto`.
     */
    fun fastestMeasured(
        pings: Map<String, GephPing>,
        allowed: Set<String>?,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = 3L * 24 * 3600 * 1000,
    ): String? = pings.entries
        .filter { (code, p) -> p.ok && p.ms != null && nowMs - p.atMs <= maxAgeMs && (allowed == null || code in allowed) }
        .minByOrNull { it.value.ms!! }?.key
}

/** One latency measurement through a Geph exit country. */
data class GephPing(val ok: Boolean, val ms: Long?, val atMs: Long)

enum class GephLevel { FREE, PLUS }
