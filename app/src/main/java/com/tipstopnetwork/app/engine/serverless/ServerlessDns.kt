package com.tipstopnetwork.app.engine.serverless

import com.tipstopnetwork.app.vpn.AdaptiveDnsResolvers
import java.net.URI

/**
 * TIP Serverless DNS mode plan (BPB-VPN Serverless DNS equivalent;
 * bia-pain-bache/BPB-VPN, GPL-3.0 — behavior/config shape only, original
 * Kotlin here).
 *
 * How BPB's DNS mode works: the proxy outbound is a plain freedom (happy
 * eyeballs, ForceIP — no fragment, no noise). The win is resolution: names
 * are resolved through encrypted DNS dialed directly (`https+local://`,
 * outside Xray routing) instead of the ISP's poisoned resolver, so sites
 * blocked only by DNS poisoning return their real IPs and connect directly.
 * BPB's default resolver is the user's own worker DoH; optionally it adds
 * "fake-SNI" DoH servers: h2c DoH to a resolver IP, carried by a freedom
 * outbound that wraps it in TLS with decoy SNI `www.google.com` while
 * verifying the peer certificate against the resolver's real name
 * (`verifyPeerCertByName`), redirected to pinned bootstrap IPs. That hides
 * the filtered DoH SNI (dns.google / cloudflare-dns.com) from DPI.
 *
 * Honest semantics, same as Packet mode: exit IP stays the user's own IP;
 * SNI/IP-blocked services stay blocked. DNS mode only defeats DNS poisoning
 * (and is lighter/faster than fragmenting everything).
 */
internal object ServerlessDns {

    /** BPB's fake-SNI DoH trio (constants.dart `fakeSniServers`). */
    data class FakeSniServer(
        val name: String,
        val address: String,
        val bootstraps: List<String>,
        val sni: String,
    ) {
        val dnsTag: String get() = "$name-dns"
        val wrapperTag: String get() = "tls-wrapper-$name"
        val bootstrapHost: String get() = "$name.bootstraps"
    }

    val FAKE_SNI_SERVERS = listOf(
        FakeSniServer(
            name = "cloudflare",
            address = "1.1.1.1",
            bootstraps = listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001"),
            sni = "one.one.one.one",
        ),
        FakeSniServer(
            name = "google",
            address = "8.8.8.8",
            bootstraps = listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844"),
            sni = "dns.google",
        ),
        FakeSniServer(
            name = "quad9",
            address = "9.9.9.10",
            bootstraps = listOf("9.9.9.10", "149.112.112.10", "2620:fe::10", "2620:fe::fe:10"),
            sni = "dns10.quad9.net",
        ),
    )

    /** Decoy SNI shown to DPI on the fake-SNI TLS wrappers (BPB's choice). */
    private const val DECOY_SNI = "www.google.com"

    /**
     * Everything [ServerlessXrayConfig] needs for DNS mode, pre-rendered as
     * JSON fragments in the builder's existing string style.
     */
    data class Plan(
        /** `dns.hosts` entries (no surrounding braces), may be empty. */
        val hostsJson: String,
        /** `dns.servers` entries for the encrypted resolvers, comma-joined. */
        val serversJson: String,
        /** Extra outbounds (fake-SNI TLS wrappers), empty when fake-SNI off. */
        val wrapperOutbounds: List<String>,
        /** Routing rules sending each fake-SNI DNS tag to its wrapper. */
        val wrapperRules: List<String>,
        /** Log-safe resolver label: preset id, or custom host only. */
        val resolverLabel: String,
    )

    fun plan(settings: ServerlessSettings, ipv4Only: Boolean): Plan {
        val queryStrategy = if (ipv4Only) "UseIPv4" else "UseIP"
        val hosts = linkedMapOf<String, List<String>>()
        val servers = mutableListOf<String>()

        // Selected resolver: custom DoH URL wins over the preset. Dialed
        // `+local` (directly, outside routing) exactly as BPB dials its
        // selected servers; the proxy outbound is freedom anyway, but +local
        // also keeps it out of Chain Proxy's exit when a chain is set.
        val custom = settings.dnsCustomUrl.trim()
        val resolverLabel: String
        if (custom.isNotEmpty()) {
            val host = runCatching { URI(custom).host }.getOrNull().orEmpty()
            resolverLabel = "custom:$host"
            if (host.isNotEmpty() && !isIpLiteral(host)) {
                // No bootstrap IPs known for a custom host: resolve just that
                // name with the phone resolver (BPB's unknownHosts handling).
                servers += """{"address":"localhost","domains":["full:${q(host)}"],"skipFallback":true}"""
            }
            servers += dohServerJson(custom.replaceFirst("https://", "https+local://"), queryStrategy)
        } else {
            val preset = AdaptiveDnsResolvers.all.firstOrNull { it.id == settings.dnsPresetId }
                ?: AdaptiveDnsResolvers.CLOUDFLARE
            resolverLabel = preset.id
            hosts.putAll(preset.bootstrapHosts)
            servers += dohServerJson(
                preset.url.replaceFirst("https://", "https+local://"),
                queryStrategy,
            )
        }

        val wrappers = mutableListOf<String>()
        val rules = mutableListOf<String>()
        if (settings.dnsFakeSni) {
            val ipStrategy = if (ipv4Only) "ForceIPv4" else "ForceIP"
            for (server in FAKE_SNI_SERVERS) {
                hosts[server.bootstrapHost] = server.bootstraps
                servers += """{"address":"h2c://${server.address}/dns-query","tag":"${server.dnsTag}","queryStrategy":"$queryStrategy","timeoutMs":3000,"skipFallback":false}"""
                wrappers += """{"tag":"${server.wrapperTag}","protocol":"freedom","settings":{"redirect":"${server.bootstrapHost}:443"},"streamSettings":{"security":"tls","tlsSettings":{"serverName":"$DECOY_SNI","alpn":["h2"],"fingerprint":"chrome","verifyPeerCertByName":"${server.sni}"},"sockopt":{"domainStrategy":"$ipStrategy","happyEyeballs":{"tryDelayMs":300,"prioritizeIPv6":${!ipv4Only},"interleave":4,"maxConcurrentTry":20}}}}"""
                rules += """{"type":"field","inboundTag":["${server.dnsTag}"],"outboundTag":"${server.wrapperTag}"}"""
            }
        }

        val hostsJson = hosts.entries.joinToString(",") { (host, addresses) ->
            val encoded = addresses.joinToString(",") { "\"${q(it)}\"" }
            "\"${q(host)}\":[$encoded]"
        }
        return Plan(
            hostsJson = hostsJson,
            serversJson = servers.joinToString(","),
            wrapperOutbounds = wrappers,
            wrapperRules = rules,
            resolverLabel = resolverLabel,
        )
    }

    private fun dohServerJson(address: String, queryStrategy: String): String =
        """{"address":"${q(address)}","queryStrategy":"$queryStrategy","timeoutMs":3000,"skipFallback":false}"""

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.all { it.isDigit() || it == '.' }

    private fun q(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
}
