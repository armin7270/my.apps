package com.tipstopnetwork.app.engine.foxy

/**
 * What the Firefox browser's built-in VPN ("IP Protection", toolkit/components/ipprotection in
 * mozilla-firefox) does, as constants the engine follows. Pure (JVM-tested).
 *
 * Firefox (IPPChannelFilter.serverToProxyInfo / IPProtectionServerlist):
 *  - Server list: Remote Settings `main/vpn-serverlist`; recommended location = country `REC`
 *    (anycast `p.m1.fastly-masque.net`), else `US`. One random non-quarantined server of the city.
 *  - A server with no `protocols` defaults to `connect` with scheme `https` on the server's own
 *    port (every entry of the live list has no protocols, port 2499): an HTTPS proxy, i.e. HTTP
 *    CONNECT inside TLS over TCP, ALPN h2 then http/1.1 (Necko). No HTTP/3 / MASQUE connect-udp
 *    unless the list names a `masque` protocol, which it currently never does.
 *  - Auth: `Proxy-Authorization: Bearer <Guardian proxy pass>`; TRANSPARENT_PROXY_RESOLVES_HOST
 *    (the proxy resolves destinations) and ALWAYS_TUNNEL_VIA_PROXY (CONNECT even for http://).
 *  - failOverTimeout 10 s between the protocols of a server's fallback chain.
 */
internal object FirefoxIpProtection {
    /** The order Firefox uses: TCP/TLS HTTP/2, then HTTP/1.1; QUIC/HTTP3 only as a last resort. */
    val AUTO_ORDER = listOf(2, 1, 3)

    const val FAILOVER_TIMEOUT_MS = 10_000L

    /**
     * Version order for one connect. A protocol the user picked runs alone. Auto follows Firefox;
     * the version that last worked on this phone goes first only when it is a TCP one (HTTP/3 is
     * never promoted ahead of the TCP versions Firefox uses).
     */
    fun versionOrder(protocol: FoxyProtocol, lastGood: Int): List<Int> {
        if (protocol != FoxyProtocol.AUTO) return listOf(protocol.version)
        return if (lastGood == 2 || lastGood == 1) listOf(lastGood) + AUTO_ORDER.filter { it != lastGood } else AUTO_ORDER
    }
}
