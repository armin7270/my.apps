package com.tipstopnetwork.app.engine.bpb

import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom

/**
 * Native UDP noise burst, sent just before a connection starts so the first real
 * packets do not arrive on a silent line. Inspired by BPB-VPN's UDP noise maker
 * (bia-pain-bache/BPB-VPN, GPL-3.0); original Kotlin implementation.
 *
 * Bounded by construction: at most [BpbSettings.MAX_NOISE_COUNT] packets of at most
 * [BpbSettings.MAX_NOISE_SIZE] bytes, total inter-packet delay capped at
 * [MAX_TOTAL_DELAY_MS]. Off by default, IP-literal targets only (no DNS lookup can
 * stall the connect path), and every failure is swallowed — noise must never
 * block or break connecting.
 */
object UdpNoiseMaker {
    private const val MAX_TOTAL_DELAY_MS = 600L
    private val random = SecureRandom()

    /**
     * Sends the burst to [host]:[port]. [protect] should be `VpnService::protect`
     * when called from the VPN service so packets bypass an already-up tunnel.
     * Returns how many packets were actually sent (0 when off or on any failure).
     * Blocking but tightly bounded; call from a background/service thread.
     */
    fun sendBurst(
        settings: BpbSettings,
        host: String,
        port: Int,
        protect: ((DatagramSocket) -> Boolean)? = null,
    ): Int {
        val s = settings.validated()
        if (!s.udpNoiseEnabled || port !in 1..65_535) return 0
        val address = ipLiteral(host) ?: return 0
        var sent = 0
        runCatching {
            DatagramSocket().use { socket ->
                protect?.let { runCatching { it(socket) } }
                var delayBudgetMs = MAX_TOTAL_DELAY_MS
                repeat(s.udpNoiseCount) { index ->
                    if (index > 0 && delayBudgetMs > 0) {
                        val delayMs = randomIn(s.udpNoiseDelayMs).toLong()
                            .coerceAtMost(delayBudgetMs)
                        if (delayMs > 0) {
                            Thread.sleep(delayMs)
                            delayBudgetMs -= delayMs
                        }
                    }
                    val payload = ByteArray(randomIn(s.udpNoiseSize))
                    random.nextBytes(payload)
                    socket.send(DatagramPacket(payload, payload.size, address, port))
                    sent++
                }
            }
        }.onFailure { error ->
            AppLogRepository.warning(
                LogSource.XRAY,
                "[BPB] UDP noise burst stopped after $sent packet(s): ${error.message}",
            )
        }
        if (sent > 0) {
            AppLogRepository.info(
                LogSource.XRAY,
                "[BPB] UDP noise: $sent packet(s) ${s.udpNoiseSize}B to $host:$port",
            )
        }
        return sent
    }

    private fun randomIn(range: BpbRange): Int =
        if (range.min >= range.max) range.min
        else range.min + random.nextInt(range.max - range.min + 1)

    /** Parses an IPv4/IPv6 literal without touching DNS; null for hostnames. */
    private fun ipLiteral(host: String): InetAddress? {
        val value = host.trim().removePrefix("[").removeSuffix("]")
        val isV4 = value.split('.').let { parts ->
            parts.size == 4 && parts.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }
        }
        val isV6 = ':' in value && value.all { it.isLetterOrDigit() || it == ':' || it == '.' }
        if (!isV4 && !isV6) return null
        return runCatching { InetAddress.getByName(value) }.getOrNull()
    }
}
