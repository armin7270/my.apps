package com.tipstopnetwork.app.engine.ssh

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SshPhase { IDLE, STARTING, VERIFYING, CONNECTED, FAILED }

@Immutable
data class SshStatus(
    val phase: SshPhase = SshPhase.IDLE,
    val detail: String = "",
    val latencyMs: Long? = null,
    /** "host:port" of the SSH server at connect time (no credentials). */
    val serverLabel: String = "",
    /** Verified exit IP/country through the SOCKS path (Geph/Panel pattern). */
    val exitIp: String = "",
    val countryCode: String = "",
    val startedAt: Long = 0L,
)

/** Live TIP SSH status for Home, the connect overlay and settings. */
object SshStatusStore {
    private val mutable = MutableStateFlow(SshStatus())
    val status: StateFlow<SshStatus> = mutable.asStateFlow()

    /** Loopback front SOCKS port while a session is up (0 when none). */
    @Volatile var socksPort: Int = 0

    fun update(transform: (SshStatus) -> SshStatus) {
        mutable.value = transform(mutable.value)
    }

    fun reset() {
        mutable.value = SshStatus()
        socksPort = 0
    }
}
