package com.tipstopnetwork.app.engine.falcon

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * TIP Falcon settings: either a full config link ([linkUri]) pasted by the user, or a
 * manual server described by [domain] + [uuid] and the transport fields below.
 */
data class FalconSettings(
    /** SNI / WS Host domain of the Falcon server; also the fallback dial address. */
    val domain: String = "",
    /** Optional IP/host override dialed instead of [domain]; may be blank. */
    val serverAddress: String = "",
    val port: Int = DEFAULT_PORT,
    val uuid: String = "",
    /** "VMESS" or "VLESS" (manual mode only; a pasted link carries its own protocol). */
    val protocol: String = "VMESS",
    /** "ws" or "grpc" (manual mode only). */
    val transport: String = "ws",
    /** WebSocket path when [transport] is "ws". */
    val path: String = "/",
    /** gRPC service name when [transport] is "grpc". */
    val serviceName: String = "",
    /** Full vless:// / vmess:// / trojan:// link; wins over the manual fields when set. */
    val linkUri: String = "",
) {
    fun validated(): FalconSettings = copy(
        domain = domain.trim(),
        serverAddress = serverAddress.trim(),
        port = port.takeIf { it in 1..65535 } ?: DEFAULT_PORT,
        uuid = uuid.trim(),
        protocol = protocol.trim().uppercase().takeIf { it == "VLESS" } ?: "VMESS",
        transport = transport.trim().lowercase().takeIf { it == "grpc" } ?: "ws",
        path = path.trim().ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" },
        serviceName = serviceName.trim(),
        linkUri = linkUri.trim(),
    )

    /** True when [buildProfile] can build a profile from these settings. */
    val isConfigured: Boolean
        get() = linkUri.isNotBlank() || (domain.isNotBlank() && uuid.isNotBlank())

    companion object {
        const val DEFAULT_PORT = 443
    }
}

class FalconEngineStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read())
    val settings: StateFlow<FalconSettings> = mutable.asStateFlow()

    fun snapshot(): FalconSettings = mutable.value

    @Synchronized
    fun save(next: FalconSettings) {
        val value = next.validated()
        prefs.edit()
            .putString(KEY_DOMAIN, value.domain)
            .putString(KEY_SERVER_ADDRESS, value.serverAddress)
            .putInt(KEY_PORT, value.port)
            .putString(KEY_UUID, value.uuid)
            .putString(KEY_PROTOCOL, value.protocol)
            .putString(KEY_TRANSPORT, value.transport)
            .putString(KEY_PATH, value.path)
            .putString(KEY_SERVICE_NAME, value.serviceName)
            .putString(KEY_LINK_URI, value.linkUri)
            .apply()
        mutable.value = value
    }

    fun update(transform: (FalconSettings) -> FalconSettings) = save(transform(snapshot()))

    private fun read(): FalconSettings = FalconSettings(
        domain = prefs.getString(KEY_DOMAIN, "").orEmpty(),
        serverAddress = prefs.getString(KEY_SERVER_ADDRESS, "").orEmpty(),
        port = prefs.getInt(KEY_PORT, FalconSettings.DEFAULT_PORT),
        uuid = prefs.getString(KEY_UUID, "").orEmpty(),
        protocol = prefs.getString(KEY_PROTOCOL, "VMESS").orEmpty(),
        transport = prefs.getString(KEY_TRANSPORT, "ws").orEmpty(),
        path = prefs.getString(KEY_PATH, "/").orEmpty(),
        serviceName = prefs.getString(KEY_SERVICE_NAME, "").orEmpty(),
        linkUri = prefs.getString(KEY_LINK_URI, "").orEmpty(),
    ).validated()

    companion object {
        private const val PREFS = "falcon_engine_v1"
        private const val KEY_DOMAIN = "domain"
        private const val KEY_SERVER_ADDRESS = "server_address"
        private const val KEY_PORT = "port"
        private const val KEY_UUID = "uuid"
        private const val KEY_PROTOCOL = "protocol"
        private const val KEY_TRANSPORT = "transport"
        private const val KEY_PATH = "path"
        private const val KEY_SERVICE_NAME = "service_name"
        private const val KEY_LINK_URI = "link_uri"

        @Volatile private var instance: FalconEngineStore? = null

        fun get(context: Context): FalconEngineStore = instance ?: synchronized(this) {
            instance ?: FalconEngineStore(context.applicationContext).also { instance = it }
        }
    }
}
