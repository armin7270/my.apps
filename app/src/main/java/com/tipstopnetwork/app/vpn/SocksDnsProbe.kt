package com.tipstopnetwork.app.vpn

import android.net.Network
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

data class DnsProbeResult(
    val success: Boolean,
    val server: String,
    val latencyMs: Long? = null,
    val answerCount: Int = 0,
    val rcode: Int = -1,
    val detail: String,
)

class SocksDnsProbe {
    /**
     * Race the configured resolver against the known DoH bootstrap
     * resolvers in parallel (first real answer wins). Previously one
     * resolver with a 6s socket timeout decided alone: both candidates
     * in Armin's log timed out at 6s and the route was accepted
     * dns-degraded. Now a dead resolver loses in parallel, and the
     * whole check is bounded at [TOTAL_TIMEOUT_MS].
     */
    suspend fun verify(
        settings: AdvancedSettingsData,
        totalTimeoutMs: Long = TOTAL_TIMEOUT_MS,
        socketTimeoutMs: Int = SOCKET_TIMEOUT_MS,
    ): DnsProbeResult = raceResolvers(settings, totalTimeoutMs) { server ->
        query(settings, socketTimeoutMs.coerceAtLeast(250), server)
    }

    private fun resolverServers(settings: AdvancedSettingsData): List<String> = buildList {
        add(settings.nativeDns)
        AdaptiveDnsResolvers.ordered(settings.dnsResolverUrl)
            .forEach { addAll(it.bootstrapHosts.values.flatten()) }
        AdaptiveDnsResolvers.all.forEach { r ->
            r.bootstrapHosts.values.firstOrNull()?.firstOrNull()?.let(::add)
        }
    }.filter { it.isNotBlank() }.distinct().take(MAX_RACED_RESOLVERS)

    private suspend fun raceResolvers(
        settings: AdvancedSettingsData,
        totalTimeoutMs: Long,
        queryServer: (String) -> DnsProbeResult,
    ): DnsProbeResult = coroutineScope {
        val started = System.nanoTime()
        fun elapsed() = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
        val servers = resolverServers(settings)
        val results = Channel<DnsProbeResult>(servers.size)
        val jobs = servers.map { server ->
            launch(Dispatchers.IO) {
                val result = try {
                    runInterruptible { queryServer(server) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    DnsProbeResult(
                        success = false,
                        server = server,
                        detail = "${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                    )
                }
                results.trySend(result.copy(latencyMs = elapsed()))
            }
        }
        try {
            withTimeoutOrNull(totalTimeoutMs.coerceAtLeast(500L)) {
                var failure: DnsProbeResult? = null
                repeat(servers.size) {
                    val result = results.receive()
                    if (result.success) {
                        return@withTimeoutOrNull result.copy(
                            detail = result.detail + " raced=${servers.size} winner=${result.server}",
                        )
                    }
                    if (failure == null) failure = result
                }
                failure?.copy(
                    latencyMs = elapsed(),
                    detail = (failure?.detail.orEmpty()) +
                        " raced=${servers.size} all resolvers failed",
                )
            } ?: DnsProbeResult(
                success = false,
                server = settings.nativeDns,
                latencyMs = elapsed(),
                detail = "DNS probe timed out after $totalTimeoutMs ms raced=${servers.size}",
            )
        } finally {
            jobs.forEach { it.cancel() }
        }
    }

    suspend fun verifyOnNetwork(
        settings: AdvancedSettingsData,
        network: Network,
        totalTimeoutMs: Long = TOTAL_TIMEOUT_MS,
        socketTimeoutMs: Int = SOCKET_TIMEOUT_MS,
    ): DnsProbeResult = raceResolvers(settings, totalTimeoutMs) { server ->
        queryOnNetwork(settings, network, socketTimeoutMs.coerceAtLeast(250), server)
    }

    private fun query(
        settings: AdvancedSettingsData,
        socketTimeoutMs: Int,
        server: String = settings.nativeDns,
    ): DnsProbeResult {
        val dnsAddress = InetAddress.getByName(server)
        val transactionId = SecureRandom().nextInt(65_536)
        val query = buildDnsQuery(transactionId)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(settings.socksAddress, settings.socksPort), socketTimeoutMs)
            socket.soTimeout = socketTimeoutMs
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            output.write(byteArrayOf(0x05, 0x01, 0x00))
            output.flush()
            check(input.readUnsignedByte() == 0x05) { "invalid SOCKS version" }
            check(input.readUnsignedByte() == 0x00) { "SOCKS authentication rejected" }
            output.write(byteArrayOf(0x05, 0x01, 0x00, if (dnsAddress.address.size == 4) 0x01 else 0x04))
            output.write(dnsAddress.address)
            output.writeShort(53)
            output.flush()
            check(input.readUnsignedByte() == 0x05) { "invalid SOCKS connect version" }
            val reply = input.readUnsignedByte()
            check(reply == 0x00) { "SOCKS DNS connect failed code=$reply" }
            input.readUnsignedByte()
            readAddress(input, settings.socksAddress)
            input.readUnsignedShort()
            output.writeShort(query.size)
            output.write(query)
            output.flush()
            val responseLength = input.readUnsignedShort()
            check(responseLength in 12..4_096) { "invalid DNS TCP response length=$responseLength" }
            val responseBytes = ByteArray(responseLength).also(input::readFully)
            val dns = ByteBuffer.wrap(responseBytes).order(ByteOrder.BIG_ENDIAN)
            val responseId = dns.short.toInt() and 0xffff
            val flags = dns.short.toInt() and 0xffff
            dns.short
            val answers = dns.short.toInt() and 0xffff
            check(responseId == transactionId) { "DNS transaction mismatch" }
            val rcode = flags and 0x0f
            val response = flags and 0x8000 != 0
            val success = response && rcode == 0 && answers > 0
            return DnsProbeResult(
                success = success,
                server = server,
                answerCount = answers,
                rcode = rcode,
                detail = "transport=tcp-over-socks resolver=${AdaptiveDnsResolvers.idFor(settings.dnsResolverUrl)} " +
                    "server=$server response=$response rcode=$rcode answers=$answers",
            )
        }
    }

    private fun queryOnNetwork(
        settings: AdvancedSettingsData,
        network: Network,
        socketTimeoutMs: Int,
        server: String = settings.nativeDns,
    ): DnsProbeResult {
        val dnsAddress = InetAddress.getByName(server)
        val transactionId = SecureRandom().nextInt(65_536)
        val query = buildDnsQuery(transactionId)
        network.socketFactory.createSocket().use { socket ->
            socket.connect(InetSocketAddress(dnsAddress, 53), socketTimeoutMs)
            socket.soTimeout = socketTimeoutMs
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            output.writeShort(query.size)
            output.write(query)
            output.flush()
            val responseLength = input.readUnsignedShort()
            check(responseLength in 12..4_096) { "invalid DNS TCP response length=$responseLength" }
            val responseBytes = ByteArray(responseLength).also(input::readFully)
            return parseResponse(
                settings = settings,
                transactionId = transactionId,
                responseBytes = responseBytes,
                transport = "tcp-vpn-network",
            ).copy(server = server)
        }
    }

    private fun parseResponse(
        settings: AdvancedSettingsData,
        transactionId: Int,
        responseBytes: ByteArray,
        transport: String,
    ): DnsProbeResult {
        val dns = ByteBuffer.wrap(responseBytes).order(ByteOrder.BIG_ENDIAN)
        val responseId = dns.short.toInt() and 0xffff
        val flags = dns.short.toInt() and 0xffff
        dns.short
        val answers = dns.short.toInt() and 0xffff
        check(responseId == transactionId) { "DNS transaction mismatch" }
        val rcode = flags and 0x0f
        val response = flags and 0x8000 != 0
        val success = response && rcode == 0 && answers > 0
        return DnsProbeResult(
            success = success,
            server = settings.nativeDns,
            answerCount = answers,
            rcode = rcode,
            detail = "transport=$transport resolver=${AdaptiveDnsResolvers.idFor(settings.dnsResolverUrl)} " +
                "server=${settings.nativeDns} response=$response rcode=$rcode answers=$answers",
        )
    }

    internal fun buildDnsQuery(transactionId: Int, host: String = PROBE_HOST): ByteArray {
        val labels = host.split('.')
        val size = 12 + labels.sumOf { it.toByteArray(Charsets.US_ASCII).size + 1 } + 1 + 4
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)
        buffer.putShort(transactionId.toShort())
        buffer.putShort(0x0100.toShort())
        buffer.putShort(1.toShort())
        buffer.putShort(0.toShort())
        buffer.putShort(0.toShort())
        buffer.putShort(0.toShort())
        labels.forEach { label ->
            val bytes = label.toByteArray(Charsets.US_ASCII)
            buffer.put(bytes.size.toByte())
            buffer.put(bytes)
        }
        buffer.put(0.toByte())
        buffer.putShort(1.toShort())
        buffer.putShort(1.toShort())
        return buffer.array()
    }

    private fun readAddress(input: DataInputStream, fallback: String): InetAddress {
        val address = when (val type = input.readUnsignedByte()) {
            0x01 -> InetAddress.getByAddress(ByteArray(4).also { input.readFully(it) })
            0x03 -> {
                val size = input.readUnsignedByte()
                InetAddress.getByName(String(ByteArray(size).also { input.readFully(it) }, Charsets.US_ASCII))
            }
            0x04 -> InetAddress.getByAddress(ByteArray(16).also { input.readFully(it) })
            else -> error("unsupported SOCKS address type=$type")
        }
        return if (address.isAnyLocalAddress) InetAddress.getByName(fallback) else address
    }

    companion object {
        private const val PROBE_HOST = "connectivitycheck.gstatic.com"
        private const val SOCKET_TIMEOUT_MS = 2_500
        private const val TOTAL_TIMEOUT_MS = 3_500L
        private const val MAX_RACED_RESOLVERS = 4
    }
}
