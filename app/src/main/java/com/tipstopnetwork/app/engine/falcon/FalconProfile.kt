package com.tipstopnetwork.app.engine.falcon

import com.tipstopnetwork.app.profiles.ProfileUriParser
import com.tipstopnetwork.app.profiles.ProxyProfile
import com.tipstopnetwork.app.profiles.ProxyProtocol

/**
 * Builds the single [ProxyProfile] TIP Falcon connects with from the stored settings.
 *
 * A pasted link wins: it is parsed with [ProfileUriParser] under the fixed id
 * [PROFILE_ID]. The manual [FalconSettings.serverAddress] override is applied to a
 * parsed link only when the link dials plain TLS — profiles whose identity is pinned
 * to their own address (ECH or REALITY, see `RuntimeProxyIdentity.pinnedToOwnAddress`)
 * must never be re-pointed at another address, because the handshake would break.
 */
object FalconProfile {
    const val PROFILE_ID = "falcon:main"
    const val PROFILE_NAME = "TIP Falcon"

    fun buildProfile(snapshot: FalconSettings): ProxyProfile? {
        val settings = snapshot.validated()
        if (settings.linkUri.isNotBlank()) {
            val parsed = runCatching {
                ProfileUriParser.parse(settings.linkUri, id = PROFILE_ID)
            }.getOrNull() ?: return null
            val override = settings.serverAddress
            return if (override.isNotBlank() && parsed.security == "tls" && parsed.ech.isBlank()) {
                parsed.copy(serverHost = override)
            } else {
                parsed
            }
        }
        if (settings.domain.isBlank() || settings.uuid.isBlank()) return null
        val isGrpc = settings.transport == "grpc"
        val protocol = if (settings.protocol == "VLESS") ProxyProtocol.VLESS else ProxyProtocol.VMESS
        return ProxyProfile(
            id = PROFILE_ID,
            name = PROFILE_NAME,
            protocol = protocol,
            credential = settings.uuid,
            serverHost = settings.serverAddress.ifBlank { settings.domain },
            serverPort = settings.port,
            network = settings.transport,
            security = "tls",
            sni = settings.domain,
            host = settings.domain,
            path = if (isGrpc) "" else settings.path,
            alpn = if (isGrpc) "h2" else "http/1.1",
            fingerprint = "chrome",
            encryption = if (protocol == ProxyProtocol.VMESS) "auto" else "none",
            serviceName = if (isGrpc) settings.serviceName else "",
        )
    }
}
