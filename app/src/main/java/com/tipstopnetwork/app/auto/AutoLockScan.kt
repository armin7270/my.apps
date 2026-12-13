package com.tipstopnetwork.app.auto

import java.util.Locale

/**
 * Pure, location-general helpers for the Auto clean-IP/config scan.
 *
 * Nothing here is country-specific: the selected lock country (any ISO
 * code, or none for plain Auto) and the detected operator/carrier class
 * of the user's own internet drive candidate prioritisation, the
 * clean-IP seed pool and the per-network+location ranking cache key.
 * A hint only ever reorders candidates — the real exit country is
 * always verified through the tunnel before a locked candidate wins,
 * so a misleading name can never produce a wrong-country connection.
 */
object AutoLockScan {

    /** Ranking cache key: one verified ranking per network AND location. */
    fun rankingKey(networkKey: String, lockCountry: String): String {
        val lock = lockCountry.trim().uppercase(Locale.US)
        return if (lock.isEmpty()) networkKey else "$networkKey|lock:$lock"
    }

    /**
     * True when the candidate's own text (display name, SNI/Host, path)
     * hints at [lockCountry]: the ISO code as a delimited token, the
     * English or Persian country name, or the regional-indicator flag.
     * Works for any country via [Locale] display names.
     */
    fun countryHint(uri: String, lockCountry: String): Boolean {
        val lock = lockCountry.trim().uppercase(Locale.US)
        if (lock.length != 2) return false
        val query = PatternihaList.queryOf(uri)
        val haystack = listOf(
            PatternihaList.displayName(uri),
            query["sni"].orEmpty(),
            query["host"].orEmpty(),
            query["path"].orEmpty(),
        ).joinToString(" ")
        if (haystack.contains(flagEmoji(lock))) return true
        val lower = haystack.lowercase(Locale.US)
        val names = listOf(
            Locale("", lock).getDisplayCountry(Locale.ENGLISH),
            Locale("", lock).getDisplayCountry(Locale("fa")),
        ).filter { it.length >= 3 }
        if (names.any { lower.contains(it.lowercase(Locale.US)) }) return true
        // ISO code only as a delimited token ("DE | node", "node-de-1",
        // "de.example"), never inside a longer word/uuid fragment.
        val token = Regex("(?<![A-Za-z0-9])${lock}(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
        return token.containsMatchIn(haystack)
    }

    fun flagEmoji(countryCode: String): String {
        val lock = countryCode.trim().uppercase(Locale.US)
        if (lock.length != 2 || lock.any { it !in 'A'..'Z' }) return ""
        return lock.map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }
            .joinToString("")
    }

    /**
     * Operator-aware clean-IP seeds: addresses this codebase already
     * knows per carrier class (MCI SNI filtering vs Irancell/Rightel IP
     * filtering vs fixed lines), then the shared defaults. The live
     * scan still measures every seed on the user's actual line and
     * samples the published Cloudflare ranges, so a stale seed can
     * only lose the measurement, never be trusted blindly.
     */
    fun operatorSeeds(carrierClass: String): List<String> {
        val perOperator = when (carrierClass.trim().lowercase(Locale.US)) {
            "irancell" -> listOf("104.26.14.40", "104.26.13.100", "104.18.9.83")
            "mci" -> listOf("104.26.13.100", "104.26.14.200", "188.114.98.0")
            "rightel", "shatel" -> listOf("104.26.14.40", "104.18.8.83", "188.114.99.0")
            "tci", "fixed", "mobinnet", "asiatech", "hiweb", "parsonline", "pishgaman" ->
                listOf("104.26.13.100", "104.18.8.83", "104.16.132.229")
            else -> emptyList()
        }
        return (perOperator + DEFAULT_SEEDS).distinct()
    }

    val DEFAULT_SEEDS = listOf(
        "104.26.13.100", "104.26.14.40", "104.18.8.83", "104.18.9.83",
        "104.26.14.200", "188.114.98.0", "188.114.99.0", "104.16.132.229",
        "162.159.36.1", "104.26.13.50",
    )

    /**
     * Country of a Cloudflare colo (ingress data centre) for the major
     * colos, used only to prioritise measured clean IPs whose ingress
     * sits in the selected location. Ingress is not exit: verification
     * through the config still decides. Unknown colo -> null.
     */
    fun coloCountry(colo: String?): String? = COLO_COUNTRY[colo?.trim()?.uppercase(Locale.US)]

    private val COLO_COUNTRY = mapOf(
        "FRA" to "DE", "MUC" to "DE", "BER" to "DE", "HAM" to "DE", "DUS" to "DE", "STR" to "DE",
        "AMS" to "NL", "RTM" to "NL",
        "LHR" to "GB", "MAN" to "GB", "EDI" to "GB",
        "CDG" to "FR", "MRS" to "FR", "LYS" to "FR",
        "VIE" to "AT", "ZRH" to "CH", "GVA" to "CH",
        "WAW" to "PL", "PRG" to "CZ", "BUD" to "HU", "BTS" to "SK",
        "ARN" to "SE", "CPH" to "DK", "OSL" to "NO", "HEL" to "FI",
        "DUB" to "IE", "BRU" to "BE", "LUX" to "LU",
        "MAD" to "ES", "BCN" to "ES", "LIS" to "PT",
        "MXP" to "IT", "FCO" to "IT",
        "OTP" to "RO", "SOF" to "BG", "ZAG" to "HR", "BEG" to "RS",
        "ATH" to "GR", "IST" to "TR", "ANK" to "TR",
        "RIX" to "LV", "TLL" to "EE", "VNO" to "LT",
        "KBP" to "UA", "MSQ" to "BY", "SVO" to "RU", "LED" to "RU",
        "IAD" to "US", "ORD" to "US", "DFW" to "US", "LAX" to "US", "SJC" to "US",
        "SEA" to "US", "MIA" to "US", "ATL" to "US", "EWR" to "US", "BOS" to "US",
        "YYZ" to "CA", "YVR" to "CA", "YUL" to "CA",
        "NRT" to "JP", "KIX" to "JP", "ICN" to "KR", "SIN" to "SG", "HKG" to "HK",
        "TPE" to "TW", "BKK" to "TH", "KUL" to "MY", "CGK" to "ID", "MNL" to "PH",
        "DEL" to "IN", "BOM" to "IN", "BLR" to "IN", "MAA" to "IN",
        "SYD" to "AU", "MEL" to "AU", "AKL" to "NZ",
        "DXB" to "AE", "DOH" to "QA", "BAH" to "BH", "KWI" to "KW",
        "TLV" to "IL", "AMM" to "JO", "BEY" to "LB",
        "GRU" to "BR", "GIG" to "BR", "EZE" to "AR", "SCL" to "CL", "BOG" to "CO",
        "JNB" to "ZA", "CPT" to "ZA", "LOS" to "NG", "NBO" to "KE", "CAI" to "EG",
    )

    /**
     * Locked-race engine order, general for any country: engines that
     * can deliver a chosen exit country by construction first (PoW
     * Psiphon region, Xray verified-exit scan, Tor ExitNodes), then
     * user-config engines (Panel/SSH/Geph), and Direct last — its
     * locked exit is the same Psiphon chain PoW already tried, or a
     * Gate/Riseup relay when the user configured one.
     */
    val LOCKED_ENGINE_IDS = listOf(
        "uac_pow", "xray_cf", "tor_webtunnel", "panel", "ssh", "geph", "uac_direct",
    )
}
