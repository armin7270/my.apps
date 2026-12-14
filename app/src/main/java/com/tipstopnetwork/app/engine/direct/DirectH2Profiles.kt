// UAC Direct Core
// Copyright (c) 2026 Floxu1 (behroozuac) - UAC-authored contributions only.
// SPDX-License-Identifier: AGPL-3.0-only
// Additional terms: core/direct/NOTICE.md (repository root; AGPL-3.0 sections 7(b), 7(c)).
// Third-party rights and attributions are preserved.

package com.tipstopnetwork.app.engine.direct

import android.content.Context
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.vpn.NetworkFingerprint
import com.tipstopnetwork.app.vpn.NetworkFingerprintResolver
import org.json.JSONObject

/** Records the H2 route that worked on the current network. */
internal object DirectH2Profiles {
    private const val MAX_AGE_MS = 24 * 60 * 60 * 1_000L
    private const val SAVED_PEER = "Saved clean HTTP/2 address "
    private val h2Keys = listOf(
        "h2_fragmentation", "h2_fingerprint", "tls_curve_preset",
        "h2_large_windows", "h2_socket_tuning", "perf_profile",
    )

    data class Profile(
        val source: String,
        val peer: String,
        val settings: JSONObject,
        val networkKey: String,
        val verifiedAt: Long,
    ) {
        fun applyTo(config: JSONObject) {
            // fix368: never forced_peer. A single forced peer was the
            // dead-.32 trap: native scan disabled, payload timeout ate
            // the whole budget. Preferred = warm candidate raced against
            // the native parallel scan; real traffic decides.
            config.put("direct_preferred_peer", peer)
            h2Keys.forEach { key -> settings.opt(key)?.let { config.put(key, it) } }
        }
    }

    fun rememberPow(context: Context, original: NetworkFingerprint, config: String, log: String) {
        runCatching {
            val current = NetworkFingerprintResolver(context).capture()
            if (!original.isSameUnderlyingNetwork(current) || original.key != current.key) return
            val options = JSONObject(config)
            if (options.optString("masque_transport") != "h2") return
            val logged = log.lineSequence().lastOrNull { it.startsWith(SAVED_PEER) }
                ?.removePrefix(SAVED_PEER)?.trim() ?: return
            val peer = ipv4H2Peer(logged) ?: return
            save(context, current, "pow", peer, options)
            AppLogRepository.debug(LogSource.POW, "Verified HTTP/2 profile recorded for Direct: peer=$peer")
        }
    }

    @Synchronized
    fun save(context: Context, network: NetworkFingerprint, source: String, peer: String, options: JSONObject) {
        if (network.networkHandle < 0) return
        val normalized = ipv4H2Peer(peer) ?: return
        val entry = JSONObject()
            .put("network", network.exactStorageKey())
            .put("at", System.currentTimeMillis())
            .put("peer", normalized)
            .put("settings", JSONObject().apply {
                h2Keys.forEach { key -> options.opt(key)?.let { put(key, it) } }
                if (source == "direct") put("direct_android_identity", options.optBoolean("direct_android_identity"))
            })
        val preferences = prefs(context)
        // Per-network slot for every source (pow included: one global
        // "pow" slot meant another operator overwrote the verified
        // profile), plus the legacy source slot for older readers.
        val key = "$source/" + network.exactStorageKey()
        val edit = preferences.edit()
        if (!preferences.contains(key)) {
            val sameSource = preferences.all.filterKeys { it.startsWith("$source/") }
            if (sameSource.size >= 16) {
                sameSource.minByOrNull { runCatching { JSONObject(it.value.toString()).getLong("at") }.getOrDefault(0L) }
                    ?.let { edit.remove(it.key) }
            }
        }
        edit.putString(key, entry.toString())
        edit.putString(source, entry.toString()).apply()
    }

    fun find(context: Context, network: NetworkFingerprint?, excludedIp: String?): Profile? {
        if (network == null || network.networkHandle < 0) return null
        val preferences = prefs(context)
        // fix368: "pow" was saved by rememberPow but never read here, so
        // PoW's verified H2 profile (peer .226, SNI chatgpt.com) was
        // recorded and then ignored by every Direct connect.
        for (key in listOf(
            "direct/" + network.exactStorageKey(),
            "pow/" + network.exactStorageKey(),
            "pow",
            "direct",
        )) {
            val source = key.substringBefore('/')
            val entry = runCatching { JSONObject(preferences.getString(key, null) ?: "") }
                .getOrNull() ?: continue
            val verifiedAt = entry.optLong("at")
            val networkKey = entry.optString("network")
            val age = System.currentTimeMillis() - verifiedAt
            if (age !in 0..MAX_AGE_MS || networkKey != network.exactStorageKey()) continue
            val peer = ipv4H2Peer(entry.optString("peer")) ?: continue
            if (peer.substringBefore(':') == excludedIp) continue
            val settings = entry.optJSONObject("settings") ?: continue
            return Profile(source, peer, settings, networkKey, verifiedAt)
        }
        return null
    }

    @Synchronized
    fun forgetDirect(context: Context, networkKey: String) {
        val p = prefs(context)
        val saved = runCatching { JSONObject(p.getString("direct", "") ?: "") }.getOrNull()
        val edit = p.edit().remove("direct/$networkKey")
        if (saved?.optString("network") == networkKey) edit.remove("direct")
        edit.apply()
        val retry = context.getSharedPreferences("direct_h2_startup", Context.MODE_PRIVATE)
        if (retry.getString("network", null) == networkKey) retry.edit().clear().apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("direct_verified_h2_profiles", Context.MODE_PRIVATE)
}

internal fun ipv4H2Peer(value: String): String? {
    val ip = value.substringBefore(':')
    val octets = ip.split('.')
    if (octets.size != 4 || octets.any { part ->
            part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' } || part.toInt() > 255
        }
    ) return null
    // PoW can log the original UDP gateway address after connecting to its H2 port.
    val port = value.substringAfter(':', "443")
    if (port != "443" && port != "1701") return null
    return "${octets.joinToString(".") { it.toInt().toString() }}:443"
}
