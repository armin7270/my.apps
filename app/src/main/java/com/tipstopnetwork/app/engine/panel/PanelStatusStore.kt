package com.tipstopnetwork.app.engine.panel

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PanelPhase { IDLE, STARTING, VERIFYING, CONNECTED, FAILED }

@Immutable
data class PanelStatus(
    val phase: PanelPhase = PanelPhase.IDLE,
    val detail: String = "",
    val latencyMs: Long? = null,
    /** Selected config at connect time (name + protocol badge for Home). */
    val configName: String = "",
    val protocolBadge: String = "",
    /** Verified exit IP/country through the SOCKS path (Geph's pattern). */
    val exitIp: String = "",
    val countryCode: String = "",
    val startedAt: Long = 0L,
)

/** Live TIP Panel status for Home, the connect overlay and settings. */
object PanelStatusStore {
    private val mutable = MutableStateFlow(PanelStatus())
    val status: StateFlow<PanelStatus> = mutable.asStateFlow()

    /** Loopback SOCKS port while a session/probe is up (0 when none). */
    @Volatile var socksPort: Int = 0

    fun update(transform: (PanelStatus) -> PanelStatus) {
        mutable.value = transform(mutable.value)
    }

    fun reset() {
        mutable.value = PanelStatus()
        socksPort = 0
    }
}
