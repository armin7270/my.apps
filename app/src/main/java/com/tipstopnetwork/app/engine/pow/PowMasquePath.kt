package com.tipstopnetwork.app.engine.pow

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

internal class PowMasquePath {
    class Lease internal constructor() {
        internal val released = CompletableDeferred<Unit>()
    }

    private val current = MutableStateFlow<Lease?>(null)

    @Synchronized
    fun reportReady() {
        if (current.value == null) current.value = Lease()
    }

    @Synchronized
    fun reportUnavailable() {
        val previous = current.value ?: return
        current.value = null
        previous.released.complete(Unit)
    }

    fun isCurrent(lease: Lease): Boolean = current.value === lease

    suspend fun awaitVerified(verify: () -> Boolean): Lease {
        while (true) {
            val lease = current.filterNotNull().first()
            if (verify() && isCurrent(lease)) return lease
            // Readiness and the local listener can become visible in either order.
            delay(100)
        }
    }

    /**
     * Wait for a usable MASQUE path. [verify] is live evidence the outer
     * leg is carrying (native ready + chain SOCKS accepting — the same
     * evidence that declared "carrying the outer leg"). Previously this
     * blocked solely on the native "connected" status event: when that
     * event was missed or revoked by a later starting/connecting event,
     * a carrying outer leg waited the whole recovery window and Psiphon
     * never started (Armin's DE log). Carrying evidence now mints the
     * lease itself; a later reportUnavailable still revokes it.
     */
    suspend fun awaitRecovery(
        scanMs: Long,
        peerStartupMs: Long,
        nowMs: () -> Long,
        peerSelectedAtMs: () -> Long?,
        verify: () -> Boolean,
    ): Lease? {
        val scanDeadline = nowMs() + scanMs
        fun carryingLease(): Lease? {
            if (!verify()) return null
            if (current.value == null) reportReady()
            return current.value?.takeIf(::isCurrent)
        }
        // Real-time bound as well as the caller's clock: never wait
        // past scanMs even if the clock source stalls.
        val early = withTimeoutOrNull(scanMs.coerceAtLeast(1L)) {
            while (true) {
                carryingLease()?.let { return@withTimeoutOrNull it }
                val now = nowMs()
                if (now >= scanDeadline) return@withTimeoutOrNull null
                delay(minOf(100L, scanDeadline - now))
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        if (early != null) return early
        val selected = peerSelectedAtMs() ?: return null
        if (selected > scanDeadline) return null
        // Reserve setup time for the peer already selected when the scan budget ran out.
        return withTimeoutOrNull(peerStartupMs.coerceAtLeast(1L)) {
            while (peerSelectedAtMs() == selected) {
                val remaining = powOuterStartupRemainingMs(
                    nowMs(), scanDeadline, selected, peerStartupMs,
                )
                if (remaining == 0L) return@withTimeoutOrNull null
                carryingLease()?.takeIf { peerSelectedAtMs() == selected }
                    ?.let { return@withTimeoutOrNull it }
                delay(minOf(100L, remaining))
            }
            null
        }
    }

    suspend fun <T : Any> runWhileCurrent(lease: Lease, attempt: suspend () -> T): T? = supervisorScope {
        if (!isCurrent(lease)) return@supervisorScope null
        val work = async { if (isCurrent(lease)) attempt() else null }
        try {
            select {
                lease.released.onAwait { null }
                work.onAwait { if (isCurrent(lease)) it else null }
            }
        } finally {
            work.cancel()
        }
    }
}
