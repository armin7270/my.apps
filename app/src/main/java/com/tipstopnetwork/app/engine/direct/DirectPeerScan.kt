// UAC Direct Core
// Copyright (c) 2026 Floxu1 (behroozuac) - UAC-authored contributions only.
// SPDX-License-Identifier: AGPL-3.0-only
// Additional terms: core/direct/NOTICE.md (repository root; AGPL-3.0 sections 7(b), 7(c)).

package com.tipstopnetwork.app.engine.direct

import android.content.Context
import com.tipstopnetwork.app.engine.DEFAULT_MASQUE_SNI
import com.tipstopnetwork.app.engine.scanner.CleanIpProbe
import com.tipstopnetwork.app.engine.scanner.EngineScanReport
import com.tipstopnetwork.app.engine.scanner.EngineScanStore
import com.tipstopnetwork.app.logging.LogSource
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Connect-time Direct peer scan (fix368).
 *
 * Evidence: PoW's manual MASQUE H2 scan probed many 162.159.198.x peers,
 * most rejected (400), .226 accepted in 905 ms with SNI chatgpt.com and
 * carried; Direct's fast path instead dialled one remembered peer (.32),
 * which was dead for payload, and burned the whole Auto budget.
 *
 * This pre-scan probes candidate peers in parallel with the same SNI the
 * native H2 carrier will send. A TLS/HTTP answer here is only
 * reachability — it is NOT MASQUE acceptance. The winner is handed to
 * the native core as `direct_preferred_peer` (warm), never
 * `forced_peer`, so the native parallel scan still races the other
 * candidates and the coordinator's real-traffic gate (native SOCKS
 * payload + DNS/HTTPS) remains the only acceptance verdict.
 *
 * Candidates, in order: the verified H2 profile peer (PoW or Direct,
 * per network), peers cached from earlier verified connects on this
 * network/operator, then a deterministic spread over 162.159.198.0/24
 * (the range PoW's scan found accepted peers in) plus the shipped
 * 162.159.199.2 seed. The excluded (just-failed) peer is never probed.
 */
internal object DirectPeerScan {
    private const val MAX_CANDIDATES = 48
    private const val PARALLEL = 24
    private const val PROBE_TIMEOUT_MS = 900
    private const val MAX_AGE_MS = 24 * 60 * 60 * 1_000L
    private const val SEED_PEER = "162.159.199.2"

    data class Result(
        val selectedPeer: String?,
        val checked: Int,
        val accepted: Int,
        val total: Int,
        val rankedPeers: List<String>,
    )

    /** Deterministic spread over 162.159.198.0/24, verified/cached first. Pure, unit-tested. */
    internal fun candidates(
        verifiedPeer: String?,
        cachedPeers: List<String>,
        excludedIp: String?,
        max: Int = MAX_CANDIDATES,
    ): List<String> {
        val out = LinkedHashSet<String>()
        fun add(raw: String?) {
            val ip = raw?.substringBefore(':')?.trim().orEmpty()
            if (ip.isNotEmpty() && ip != excludedIp) out += ip
        }
        add(verifiedPeer)
        cachedPeers.forEach(::add)
        // Stride 37 (coprime with 254) spreads probes across the /24
        // instead of clustering on neighbouring, equally-filtered hosts.
        var host = 1
        while (out.size < max) {
            add("162.159.198.$host")
            host = (host + 37 - 1) % 254 + 1
            if (out.size >= max) break
        }
        if (out.size < max) add(SEED_PEER)
        return out.take(max)
    }

    suspend fun scan(
        context: Context,
        networkKey: String?,
        verifiedPeer: String?,
        excludedIp: String?,
        sni: String,
        budgetMs: Long,
    ): Result {
        val cached = if (networkKey != null) cachedPeers(context, networkKey) else emptyList()
        val candidates = candidates(verifiedPeer, cached, excludedIp)
        EngineScanStore.begin("uac_direct", candidates.size, "peer-scan", networkKey.orEmpty(), LogSource.XRAY)
        DirectStatusStore.beginIpScan()
        val checked = AtomicInteger(0)
        val accepted = AtomicInteger(0)
        val liveChecks = java.util.Collections.synchronizedList(mutableListOf<DirectIpCheck>())
        val samples = withTimeoutOrNull(budgetMs) {
            CleanIpProbe.measureAll(
                candidates,
                CleanIpProbe.Options(
                    sni = sni.ifBlank { DEFAULT_MASQUE_SNI },
                    rounds = 1,
                    timeoutMs = PROBE_TIMEOUT_MS,
                    port = 443,
                ),
                parallel = PARALLEL,
            ) { sample ->
                val done = checked.incrementAndGet()
                if (sample.okHttp.isNotEmpty() || sample.tlsMs.any { it != null }) accepted.incrementAndGet()
                liveChecks += DirectIpCheck(
                                address = "${sample.ip}:443",
                                fromRange = sample.ip.startsWith("162.159.198."),
                                stage = if (sample.okHttp.isNotEmpty() || sample.tlsMs.any { it != null }) {
                                    DirectIpStage.WIREGUARD
                                } else {
                                    DirectIpStage.HTTPS_FAILED
                                },
                                pingMs = sample.medianMs ?: sample.tlsMs.firstOrNull(),
                            )
                DirectStatusStore.updateIpScan(
                    DirectIpScan(
                        total = candidates.size,
                        checks = synchronized(liveChecks) { liveChecks.toList() },
                        sweepChecked = done,
                    ),
                )
            }
        }.orEmpty()
        // Fastest real answer wins; HTTP answer outranks bare TLS.
        val ranked = samples
            .mapNotNull { sample ->
                val ms = sample.medianMs ?: sample.tlsMs.filterNotNull().minOrNull() ?: return@mapNotNull null
                Triple(sample.ip, ms, sample.okHttp.isNotEmpty())
            }
            .sortedWith(compareByDescending<Triple<String, Long, Boolean>> { it.third }.thenBy { it.second })
        val selected = ranked.firstOrNull()?.first
        val result = Result(
            selectedPeer = selected?.let { "$it:443" },
            checked = checked.get(),
            accepted = ranked.size,
            total = candidates.size,
            rankedPeers = ranked.map { it.first },
        )
        EngineScanStore.report(
            EngineScanReport(
                engineId = "uac_direct",
                total = result.total,
                checked = result.checked,
                accepted = result.accepted,
                selected = result.selectedPeer.orEmpty(),
                source = when {
                    verifiedPeer != null && selected == verifiedPeer.substringBefore(':') -> "verified-profile"
                    selected != null && selected in cached -> "cache"
                    selected != null -> "162.159.198.0/24"
                    else -> "peer-scan"
                },
                networkKey = networkKey.orEmpty(),
                detail = "sni=${sni.ifBlank { DEFAULT_MASQUE_SNI }} reachability-only; native MASQUE+real-traffic decides",
            ),
            LogSource.XRAY,
        )
        if (networkKey != null && result.rankedPeers.isNotEmpty()) {
            rememberRanked(context, networkKey, result.rankedPeers)
        }
        return result
    }

    /** Cache ranked peers per network/operator; verified winner goes first. */
    fun rememberRanked(context: Context, networkKey: String, peers: List<String>) {
        val clean = peers.map { it.substringBefore(':') }.filter { it.isNotEmpty() }.distinct().take(8)
        if (clean.isEmpty()) return
        val prefs = context.getSharedPreferences("direct_peer_scan", Context.MODE_PRIVATE)
        val edit = prefs.edit()
        if (!prefs.contains(networkKey) && prefs.all.size >= 16) {
            prefs.all.minByOrNull {
                runCatching { JSONObject(it.value.toString()).optLong("at") }.getOrDefault(0L)
            }?.let { edit.remove(it.key) }
        }
        edit.putString(
            networkKey,
            JSONObject().put("at", System.currentTimeMillis()).put("peers", JSONArray(clean)).toString(),
        ).apply()
    }

    fun cachedPeers(context: Context, networkKey: String): List<String> {
        val raw = context.getSharedPreferences("direct_peer_scan", Context.MODE_PRIVATE)
            .getString(networkKey, null) ?: return emptyList()
        return runCatching {
            val entry = JSONObject(raw)
            if (System.currentTimeMillis() - entry.optLong("at") !in 0..MAX_AGE_MS) return emptyList()
            val peers = entry.optJSONArray("peers") ?: return emptyList()
            (0 until peers.length()).map { peers.optString(it) }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }
}
