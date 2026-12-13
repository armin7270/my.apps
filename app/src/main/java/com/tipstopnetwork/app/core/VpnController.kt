package com.tipstopnetwork.app.core

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.tipstopnetwork.app.engine.direct.DirectEngineSettings
import com.tipstopnetwork.app.engine.direct.DirectEngineStore
import com.tipstopnetwork.app.engine.direct.DirectExitProvider
import com.tipstopnetwork.app.settings.NetworkGuardStore
import com.tipstopnetwork.app.vpn.UacVpnService

object VpnController {
    fun start(context: Context) {
        startEngine(context)
    }

    /** Starts the service with whatever engine is selected right now. */
    fun startEngine(context: Context) {
        // Unconfigured Panel/SSH never reaches the service: route to its
        // setup page instead of failing with a raw error (and feeding the
        // auto-reconnect backoff). Covers every caller that forgot to check.
        EngineSetupGuard.unconfiguredEngine(context)?.let { unconfigured ->
            if (ConnectionStateStore.state.value == ConnectionState.CONNECTING) {
                ConnectionStateStore.markDisconnected()
            }
            EngineSetupGuard.openSetupPage(context, unconfigured)
            return
        }
        // One VPN at a time: the tunnel replaces Game DNS mode.
        if (com.tipstopnetwork.app.engine.gamedns.GameDnsVpnService.running.value != null) {
            com.tipstopnetwork.app.engine.gamedns.GameDnsVpnService.stop(context)
        }
        val intent = Intent(context, UacVpnService::class.java).setAction(UacVpnService.ACTION_CONNECT)
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
        val intent = Intent(context, UacVpnService::class.java).setAction(UacVpnService.ACTION_DISCONNECT)
        context.startService(intent)
    }

    fun close(context: Context) {
        val intent = Intent(context, UacVpnService::class.java).setAction(UacVpnService.ACTION_CLOSE)
        context.startService(intent)
    }

    fun switchProfile(context: Context) {
        val intent = Intent(context, UacVpnService::class.java).setAction(UacVpnService.ACTION_SWITCH_PROFILE)
        context.startService(intent)
    }

    fun applyTorExit(context: Context) {
        val state = ConnectionStateStore.state.value
        if (state != ConnectionState.CONNECTED && state != ConnectionState.CONNECTING) return
        val intent = Intent(context, UacVpnService::class.java).setAction(UacVpnService.ACTION_APPLY_TOR_EXIT)
        context.startService(intent)
    }

    fun applyPowExit(context: Context) {
        val state = ConnectionStateStore.state.value
        if (state != ConnectionState.CONNECTED && state != ConnectionState.CONNECTING) return
        val intent = Intent(context, UacVpnService::class.java).setAction(UacVpnService.ACTION_APPLY_POW_EXIT)
        context.startService(intent)
    }

    fun selectDirectExit(context: Context, countryCode: String) {
        updateDirectExit(context) { current ->
            when (current.exitProvider) {
                DirectExitProvider.RISEUP -> current.copy(riseupCountry = countryCode)
                DirectExitProvider.VPN_GATE -> current.copy(gateCountry = countryCode)
                DirectExitProvider.PSIPHON -> current.copy(exitCountryCode = countryCode)
                // Home country picker under AUTOMATIC: an explicit country
                // only exists on the Psiphon chain, so select it honestly
                // instead of silently ignoring the pick.
                DirectExitProvider.AUTOMATIC -> current.copy(
                    exitProvider = DirectExitProvider.PSIPHON,
                    exitCountryCode = countryCode,
                )
            }
        }
    }

    fun selectDirectProvider(context: Context, provider: DirectExitProvider) =
        updateDirectExit(context) { it.copy(exitProvider = provider, wireGuardOverDirect = true) }

    private fun updateDirectExit(
        context: Context,
        change: (DirectEngineSettings) -> DirectEngineSettings,
    ) {
        val store = DirectEngineStore.get(context)
        val current = store.snapshot()
        val next = change(current).copy(wireGuardOverDirect = true).validated()
        if (next == current) return
        store.save(next)
        val state = ConnectionStateStore.state.value
        if (state != ConnectionState.CONNECTED && state != ConnectionState.CONNECTING) return
        val intent = Intent(context, UacVpnService::class.java).setAction(UacVpnService.ACTION_APPLY_DIRECT_EXIT)
        context.startService(intent)
    }

    fun applyNetworkGuard(context: Context) {
        val state = ConnectionStateStore.state.value
        val live = state == ConnectionState.CONNECTED ||
            state == ConnectionState.CONNECTING ||
            state == ConnectionState.DISCONNECTING ||
            NetworkGuardStore.blocking.value
        if (!live) return
        val intent = Intent(context, UacVpnService::class.java).setAction(UacVpnService.ACTION_APPLY_NETWORK_GUARD)
        context.startService(intent)
    }

    /** Rebuild routing so newly added/removed direct domains take effect without reconnect. */
    fun applyDirectWhitelist(context: Context) {
        if (ConnectionStateStore.state.value != ConnectionState.CONNECTED) return
        val intent = Intent(context, UacVpnService::class.java)
            .setAction(UacVpnService.ACTION_APPLY_DIRECT_WHITELIST)
        context.startService(intent)
    }
}
