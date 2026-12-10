package com.tipstopnetwork.app.engine.bpb

import android.content.Context
import com.tipstopnetwork.app.engine.panel.PanelSubscriptionParser
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * BPB-VPN "Chain Proxy" exit, reimplemented for TipsTopNetwork's Xray core.
 * Inspired by BPB-VPN (bia-pain-bache/BPB-VPN, GPL-3.0) — behavior and config
 * shape only; this is original Kotlin.
 *
 * Topology (same as BPB): user traffic routes to the `chain-exit` outbound,
 * and that outbound dials its server THROUGH the engine's main outbound via
 * `streamSettings.sockopt.dialerProxy`. Final exit IP = the chain server.
 * Iran-direct / sanction / Block routing keep priority and never enter the
 * chain; the Xray DNS module keeps dialing through the main outbound (routing
 * it into the chain would make resolving the chain's own hostname circular).
 *
 * Applies to the Xray-based engines whose final route is a single outbound:
 * Xray (XRAY_CF), TIP Panel, TIP Serverless. TIP Direct splits traffic over
 * several freedom outbounds + a balancer (dialerProxy takes one outbound),
 * and TIP PoW / Tor / Geph are not Xray — the chain does not apply there.
 *
 * The chain URI's credentials are never logged; logs and UI carry only the
 * protocol badge and host:port. Off / unparsable = [ChainPlan.EMPTY] =
 * byte-identical configs (an unparsable stored URI is logged and explained
 * in settings; the UI refuses to save one in the first place).
 */
data class ChainPlan(
    /** Ready outbound JSON object; tag/dialerProxy are set per engine. */
    val outboundJson: String = "",
    /** Display badge: VLESS / Trojan / VMess / SS / WARP / SOCKS / HTTP. */
    val protocolLabel: String = "",
    val host: String = "",
    val port: Int = 0,
    /** False only for HTTP chains: UDP then stays on the main outbound. */
    val supportsUdp: Boolean = true,
) {
    val isActive: Boolean get() = outboundJson.isNotEmpty()

    val endpointLabel: String
        get() = when {
            host.isBlank() -> protocolLabel
            port > 0 -> "$host:$port"
            else -> host
        }

    /**
     * The chain outbound retagged `chain-exit`, dialing through [dialerTag]
     * (the engine's main outbound). Any finalmask the link shipped is kept:
     * fragment masks and dialerProxy coexist in one streamSettings (the mask
     * shapes packets on the dialed connection, dialerProxy picks its path).
     */
    fun outboundJson(dialerTag: String): String? {
        if (!isActive) return null
        val outbound = runCatching { JSONObject(outboundJson) }.getOrNull() ?: return null
        outbound.put("tag", TAG)
        outbound.remove("mux")
        val stream = outbound.optJSONObject("streamSettings")
            ?: JSONObject().also { outbound.put("streamSettings", it) }
        val sockopt = stream.optJSONObject("sockopt")
            ?: JSONObject().also { stream.put("sockopt", it) }
        sockopt.put("dialerProxy", dialerTag)
        if (!sockopt.has("domainStrategy")) sockopt.put("domainStrategy", "UseIP")
        return outbound.toString()
    }

    companion object {
        const val TAG = "chain-exit"
        val EMPTY = ChainPlan()
    }
}

object ChainProxy {
    /** Schemes the settings UI accepts for a chain exit. */
    val SCHEMES = setOf(
        "vless", "trojan", "vmess", "ss", "wireguard", "wg",
        "socks", "socks5", "socks5h", "http", "https",
    )

    @Volatile
    private var cached: ChainPlan = ChainPlan.EMPTY

    @Volatile
    private var cacheKey: String = ""

    /** Last resolved plan; [ChainPlan.EMPTY] until [refresh] runs. */
    fun snapshot(): ChainPlan = cached

    /**
     * Resolves the chain settings into a cached plan for the (Context-free)
     * config builders, mirroring the BlockLists snapshot pattern. Call on
     * every connect/reload before building a config.
     */
    @Synchronized
    fun refresh(context: Context): ChainPlan {
        val settings = BpbSettingsStore.get(context).snapshot().validated()
        if (!settings.chainEnabled || settings.chainUri.isBlank()) {
            if (cached != ChainPlan.EMPTY) {
                cached = ChainPlan.EMPTY
                cacheKey = ""
            }
            return cached
        }
        // Hash only: the URI itself (credentials) never enters logs or keys
        // that could be printed.
        val key = settings.chainUri.hashCode().toString()
        if (key == cacheKey) return cached
        val plan = parse(settings.chainUri)
        cached = plan ?: ChainPlan.EMPTY
        cacheKey = key
        if (plan != null) {
            AppLogRepository.info(
                LogSource.XRAY,
                "[CHAIN] active=${plan.protocolLabel} ${plan.endpointLabel} " +
                    "udp=${plan.supportsUdp}",
            )
        } else {
            AppLogRepository.warning(
                LogSource.XRAY,
                "[CHAIN] stored chain link could not be parsed — connecting " +
                    "without the chain exit; check it in BPB settings",
            )
        }
        return cached
    }

    /**
     * Parses one chain URI into a plan, or null when unusable. VLESS / Trojan /
     * VMess / SS / WireGuard reuse the TIP Panel subscription parser (same
     * outbound JSON the Panel engine already proves on the bundled core);
     * SOCKS / HTTP links are built here. Never logs the URI.
     */
    fun parse(rawUri: String): ChainPlan? {
        val uri = rawUri.trim()
        if (uri.isEmpty() || uri.any { it.isWhitespace() }) return null
        val scheme = uri.substringBefore("://", "").lowercase()
        if (scheme !in SCHEMES) return null
        return when (scheme) {
            "socks", "socks5", "socks5h" -> parseSocksHttp(uri, socks = true)
            "http", "https" -> parseSocksHttp(uri, socks = false)
            else -> PanelSubscriptionParser.parse(uri, "chain").configs.firstOrNull()
                ?.let { config ->
                    ChainPlan(
                        outboundJson = config.outboundJson,
                        protocolLabel = config.protocol.badge,
                        host = config.serverHost,
                        port = config.serverPort,
                        supportsUdp = true,
                    )
                }
        }
    }

    /** `socks5://[user:pass@]host:port`, `http(s)://[user:pass@]host:port`. */
    private fun parseSocksHttp(uri: String, socks: Boolean): ChainPlan? {
        val parsed = runCatching { URI(uri) }.getOrNull() ?: return null
        val host = parsed.host?.takeIf { it.isNotBlank() } ?: return null
        val port = parsed.port.takeIf { it in 1..65535 } ?: return null
        val userInfo = parsed.rawUserInfo?.let { decode(it) }.orEmpty()
        val user = userInfo.substringBefore(':')
        val pass = userInfo.substringAfter(':', "")
        val server = JSONObject()
            .put("address", host)
            .put("port", port)
        if (user.isNotEmpty()) {
            server.put(
                "users",
                JSONArray().put(JSONObject().put("user", user).put("pass", pass)),
            )
        }
        val outbound = JSONObject()
            .put("tag", ChainPlan.TAG)
            .put("protocol", if (socks) "socks" else "http")
            .put("settings", JSONObject().put("servers", JSONArray().put(server)))
        if (!socks && uri.startsWith("https://", ignoreCase = true)) {
            outbound.put(
                "streamSettings",
                JSONObject()
                    .put("network", "tcp")
                    .put("security", "tls")
                    .put("tlsSettings", JSONObject().put("serverName", host)),
            )
        }
        return ChainPlan(
            outboundJson = outbound.toString(),
            protocolLabel = if (socks) "SOCKS" else "HTTP",
            host = host,
            port = port,
            supportsUdp = socks,
        )
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }
            .getOrDefault(value)
}
