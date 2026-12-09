package com.tipstopnetwork.app.engine.foxy

/** Which measured Mozilla edges, and which HTTP versions on each, a connect tries. Pure. */
internal object FoxyPathPlan {
    /**
     * Indexes into [ranked] (already best first): up to two edges whose TLS handshake completed,
     * then one more edge that only answered TCP or QUIC. With no TLS edge at all, up to two of
     * the others.
     */
    fun pickServers(ranked: List<FoxyPingResult>, wide: Boolean = false, offset: Int = 0): List<Int> {
        // Distinct edges first: several countries can share one anycast address,
        // and re-trying the same address under another flag is waste. Distinct
        // by HOST as well as address: each Mozilla hostname is a different SNI,
        // and an SNI-based filter kills one name while a sibling may pass.
        val tls = ranked.indices.filter { ranked[it].reachable }
            .distinctBy { ranked[it].host }
        val rest = ranked.indices.filter { !ranked[it].reachable && ranked[it].answered }
            .distinctBy { ranked[it].host }
        // Each anti-filter method starts at a different point of the list, so
        // four methods sweep up to a dozen distinct hostnames instead of all
        // burning their budget on the same first (dead) edge.
        fun <T> List<T>.rotated(n: Int): List<T> {
            if (size <= 1) return this
            val k = ((n % size) + size) % size
            return drop(k) + take(k)
        }
        val tlsR = tls.rotated(offset)
        val restR = rest.rotated(offset)
        return if (wide) {
            // Last full-strength step: sweep more distinct edges before giving up.
            if (tlsR.isEmpty()) restR.take(6) else tlsR.take(4) + restR.take(2)
        } else {
            if (tlsR.isEmpty()) restR.take(2) else tlsR.take(2) + restR.take(1)
        }
    }

    /**
     * Versions for one edge. TLS completed: the user's order. TCP answered but TLS was reset:
     * HTTP/3 first (QUIC is a different handshake on UDP), then the TCP versions once.
     * Only QUIC answered: HTTP/3 only.
     */
    fun versionsFor(ping: FoxyPingResult, order: List<Int>): List<Int> = when {
        ping.reachable -> order
        ping.tcpMs == null -> order.filter { it == 3 }.ifEmpty { order }
        else -> (order.filter { it == 3 } + order.filter { it != 3 }).distinct()
    }
}
