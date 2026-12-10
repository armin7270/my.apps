package com.tipstopnetwork.app.engine.bpb

import android.content.Context
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.mci.GeoAssets
import java.io.File

/**
 * BPB-VPN "Block" routing presets (ads / malware / phishing), reimplemented
 * for TipsTopNetwork's existing Xray core. Inspired by BPB-VPN
 * (bia-pain-bache/BPB-VPN, GPL-3.0) — preset shapes only; original code.
 *
 * Categories come from the app's existing geo source
 * (Chocolate4U/Iran-v2ray-rules): `geosite:category-ads-all`,
 * `geosite:malware` + `geoip:malware`, `geosite:phishing` +
 * `geoip:phishing`. The bundled dat files predate the malware/phishing
 * categories, and a geosite/geoip rule naming a missing category makes
 * Xray refuse the whole config — so [refresh] checks which categories the
 * on-device dat files actually contain and only emits those. A missing
 * category is logged and surfaced in settings (update geo data there);
 * it never breaks the connection. All toggles off = [BlockPlan.EMPTY] =
 * byte-identical configs.
 */
data class BlockPlan(
    /** `geosite:…` entries for the domain block rule / DNS server. */
    val domainEntries: List<String> = emptyList(),
    /** `geoip:…` entries for the IP block rule. */
    val ipEntries: List<String> = emptyList(),
    /** Toggle keys fully or partly in effect: `ads`, `malware`, `phishing`. */
    val active: List<String> = emptyList(),
    /** Toggle keys whose category is absent from the on-device geo data. */
    val missing: List<String> = emptyList(),
) {
    val isActive: Boolean get() = domainEntries.isNotEmpty() || ipEntries.isNotEmpty()

    companion object {
        val EMPTY = BlockPlan()
    }
}

object BlockLists {
    /** Toggle key → (geosite category, geoip category or null). */
    private val PRESETS: List<Triple<String, String, String?>> = listOf(
        Triple("ads", "category-ads-all", null),
        Triple("malware", "malware", "malware"),
        Triple("phishing", "phishing", "phishing"),
    )

    @Volatile
    private var cached: BlockPlan = BlockPlan.EMPTY

    @Volatile
    private var cacheKey: String = ""

    /** Last resolved plan; [BlockPlan.EMPTY] until [refresh] runs. */
    fun snapshot(): BlockPlan = cached

    /**
     * Resolves the user's block toggles against the on-device geo data and
     * caches the plan for the (Context-free) config builders, mirroring the
     * DirectDomainWhitelist/VpnPauseStore snapshot pattern. Call on every
     * connect/reload before building a config; cheap when nothing changed
     * (dat size+mtime key), and no file IO at all when all toggles are off.
     */
    @Synchronized
    fun refresh(context: Context): BlockPlan {
        val settings = BpbSettingsStore.get(context).snapshot().validated()
        val wanted = PRESETS.filter { (key, _, _) ->
            when (key) {
                "ads" -> settings.blockAds
                "malware" -> settings.blockMalware
                else -> settings.blockPhishing
            }
        }
        if (wanted.isEmpty()) {
            if (cached != BlockPlan.EMPTY) {
                cached = BlockPlan.EMPTY
                cacheKey = ""
            }
            return cached
        }
        val dir = GeoAssets.ensure(context)
        val geositeFile = File(dir, GeoAssets.GEOSITE)
        val geoipFile = File(dir, GeoAssets.GEOIP)
        val key = buildString {
            append(wanted.joinToString(",") { it.first })
            append('|').append(geositeFile.length()).append(':').append(geositeFile.lastModified())
            append('|').append(geoipFile.length()).append(':').append(geoipFile.lastModified())
        }
        if (key == cacheKey) return cached

        val geositeCategories = categoryNames(geositeFile)
        val geoipCategories = categoryNames(geoipFile)
        val domains = ArrayList<String>()
        val ips = ArrayList<String>()
        val active = ArrayList<String>()
        val missing = ArrayList<String>()
        for ((preset, geosite, geoip) in wanted) {
            var any = false
            if (geosite in geositeCategories) {
                domains.add("geosite:$geosite")
                any = true
            }
            if (geoip != null && geoip in geoipCategories) {
                ips.add("geoip:$geoip")
                any = true
            }
            if (any) active.add(preset) else missing.add(preset)
        }
        val plan = BlockPlan(domains, ips, active, missing)
        cached = plan
        cacheKey = key
        if (plan.isActive) {
            AppLogRepository.info(
                LogSource.XRAY,
                "[BLOCK] active=${active.joinToString(",")}" +
                    if (missing.isNotEmpty()) {
                        " missing=${missing.joinToString(",")} (geo data has no such " +
                            "category yet — update geo data in Settings)"
                    } else {
                        ""
                    },
            )
        } else if (missing.isNotEmpty()) {
            AppLogRepository.warning(
                LogSource.XRAY,
                "[BLOCK] ${missing.joinToString(",")} unavailable: category absent from " +
                    "geo data — update geo data in Settings",
            )
        }
        return plan
    }

    /**
     * Category codes in a geosite.dat/geoip.dat (protobuf GeoSiteList /
     * GeoIPList: field 1 entries, each with field 1 = code). Domain/IP
     * blobs are skipped by length, so this stays fast on multi-MB files.
     * Lowercase codes; empty set on any parse problem (fail-safe: the
     * caller then emits no block rules instead of a config Xray rejects).
     */
    internal fun categoryNames(file: File): Set<String> {
        if (!file.isFile) return emptySet()
        return runCatching {
            val data = file.readBytes()
            val out = HashSet<String>()
            var i = 0
            fun varint(): Long {
                var result = 0L
                var shift = 0
                while (i < data.size) {
                    val b = data[i].toInt() and 0xff
                    i++
                    result = result or ((b and 0x7f).toLong() shl shift)
                    if (b and 0x80 == 0) return result
                    shift += 7
                    if (shift > 63) error("varint")
                }
                error("eof")
            }
            while (i < data.size) {
                val tag = varint().toInt()
                val field = tag ushr 3
                val wire = tag and 7
                when (wire) {
                    0 -> varint()
                    1 -> i += 8
                    5 -> i += 4
                    2 -> {
                        val len = varint().toInt()
                        if (len < 0 || i + len > data.size) error("length")
                        val end = i + len
                        if (field == 1) {
                            // Entry: first length-delimited field 1 is the code.
                            while (i < end) {
                                val innerTag = varint().toInt()
                                val innerField = innerTag ushr 3
                                val innerWire = innerTag and 7
                                when (innerWire) {
                                    0 -> varint()
                                    1 -> i += 8
                                    5 -> i += 4
                                    2 -> {
                                        val innerLen = varint().toInt()
                                        if (innerLen < 0 || i + innerLen > end) error("inner length")
                                        if (innerField == 1) {
                                            val code = String(
                                                data, i, innerLen, Charsets.UTF_8,
                                            ).trim().lowercase()
                                            if (code.isNotEmpty()) out.add(code)
                                        }
                                        i += innerLen
                                    }
                                    else -> error("wire $innerWire")
                                }
                            }
                        }
                        i = end
                    }
                    else -> error("wire $wire")
                }
            }
            out
        }.getOrDefault(emptySet())
    }
}
