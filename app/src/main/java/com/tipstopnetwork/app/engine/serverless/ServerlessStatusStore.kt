package com.tipstopnetwork.app.engine.serverless

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ServerlessPhase { IDLE, STARTING, VERIFYING, CONNECTED, FAILED }

@Immutable
data class ServerlessStatus(
    val phase: ServerlessPhase = ServerlessPhase.IDLE,
    val detail: String = "",
    val latencyMs: Long? = null,
    /** Verified exit IP through the SOCKS path; for Serverless this is the user's own IP. */
    val exitIp: String = "",
    val countryCode: String = "",
    val startedAt: Long = 0L,
)

/** Live TIP Serverless status for Home, the connect overlay and settings. */
object ServerlessStatusStore {
    private val mutable = MutableStateFlow(ServerlessStatus())
    val status: StateFlow<ServerlessStatus> = mutable.asStateFlow()

    /** Loopback SOCKS port while a session/probe is up (0 when none). */
    @Volatile var socksPort: Int = 0

    fun update(transform: (ServerlessStatus) -> ServerlessStatus) {
        mutable.value = transform(mutable.value)
    }

    fun reset() {
        mutable.value = ServerlessStatus()
        socksPort = 0
    }
}
