package com.tipstopnetwork.app.engine.wireguard

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress

/**
 * Minimal support symbols [FoxyPing] needs, extracted from Blackdey's foxy
 * package (FoxySupport.kt / Models.kt / BoundedInput.kt, AGPL-3.0) so the
 * WireGuard endpoint resolver does not pull in the whole Firefox engine.
 * The full foxy engine arrives in a later phase.
 */
internal object FoxyHosts {
    private val hostname = Regex("^(?=.{1,253}$)([A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)(\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$")
    private val ipv4 = Regex("^(25[0-5]|2[0-4]\\d|1?\\d?\\d)(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}$")

    fun isValidIpAddress(value: String): Boolean {
        val v = value.trim().removeSurrounding("[", "]")
        if (ipv4.matches(v)) return true
        return v.contains(':') && v.all { it.isLetterOrDigit() || it == ':' || it == '.' } &&
            runCatching { InetAddress.getByName(v) }.isSuccess
    }

    fun isValidEdgeHost(value: String): Boolean {
        val host = value.trim().removeSuffix(".")
        return hostname.matches(host) || isValidIpAddress(host)
    }
}

data class ProxyCandidate(
    val host: String,
    val port: Int,
    val countryCode: String,
    val countryName: String,
    val cityCode: String = "",
) {
    val authority: String
        get() = "${if (':' in host) "[$host]" else host}:$port"
}

internal fun InputStream.readBoundedUtf8(maximumBytes: Int): String {
    require(maximumBytes > 0)
    val output = ByteArrayOutputStream(minOf(maximumBytes, 8192))
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (count > maximumBytes - output.size())
            throw IOException("Response exceeds the size limit")
        output.write(buffer, 0, count)
    }
    return output.toString(Charsets.UTF_8.name())
}
