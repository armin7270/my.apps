package com.tipstopnetwork.app.core

import android.content.Context
import android.content.Intent
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeStore
import com.tipstopnetwork.app.engine.auto.AutoModeStore
import com.tipstopnetwork.app.engine.panel.PanelStore
import com.tipstopnetwork.app.engine.ssh.SshSettingsStore
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Unconfigured-engine guard (Armin's device log 2026-12-11): tapping connect
 * with TIP Panel selected but no config, or TIP SSH selected but no server,
 * used to reach the service and fail with a raw English error — and the
 * service auto-reconnect then retried it on a 3s/6s/12s backoff. The home
 * disc was guarded in 2.0.125, but the rail-switch reconnect, widget, QS
 * tile, auto-connect and auto-reconnect paths bypassed that guard.
 *
 * Every user-initiated connect path now checks here first and routes to the
 * engine's setup page (with its hint banner) instead of starting the
 * service. Auto mode is exempt: its race already skips unconfigured
 * engines. The service-side guards stay as the last line of defense.
 */
object EngineSetupGuard {
    /** Intent extra carrying the [EngineMode.id] whose setup page to open. */
    const val EXTRA_OPEN_SETUP_ENGINE = "com.tipstopnetwork.app.extra.OPEN_SETUP_ENGINE"

    private val mutableSetupRequest = MutableStateFlow<EngineMode?>(null)

    /** Pending in-app navigation to a setup page; MainScreen collects this. */
    val setupRequest: StateFlow<EngineMode?> = mutableSetupRequest.asStateFlow()

    /**
     * The selected (or given) engine if it still needs setup before it can
     * connect — Panel with zero configs, SSH without host/username/auth —
     * or null when connecting may proceed. Reads fresh store snapshots, so
     * a config imported a moment ago counts.
     */
    fun unconfiguredEngine(
        context: Context,
        mode: EngineMode = EngineModeStore.get(context).snapshot(),
        respectAuto: Boolean = true,
    ): EngineMode? {
        if (respectAuto && AutoModeStore.get(context).snapshot()) return null
        return when {
            mode.isPanel &&
                PanelStore.get(context).snapshot().configs.isEmpty() -> EngineMode.PANEL
            mode.isSsh &&
                !SshSettingsStore.get(context).snapshot().isConfigured -> EngineMode.SSH
            else -> null
        }
    }

    /** Ask the running UI to open [mode]'s setup page with its hint banner. */
    fun requestSetup(mode: EngineMode) {
        mutableSetupRequest.value = mode
    }

    fun consumeSetupRequest() {
        mutableSetupRequest.value = null
    }

    /**
     * Open the app on [mode]'s setup page. For entry points outside the UI
     * (widget, QS tile, VpnController fallback): posts the in-app request
     * (covers an already-running activity) and launches MainActivity with
     * the setup extra (covers a cold start).
     */
    fun openSetupPage(context: Context, mode: EngineMode) {
        requestSetup(mode)
        AppLogRepository.info(
            LogSource.SERVICE,
            "Connect routed to ${mode.id} setup: engine is not configured yet",
        )
        val intent = Intent()
            .setClassName(context, "com.tipstopnetwork.app.ui.MainActivity")
            .putExtra(EXTRA_OPEN_SETUP_ENGINE, mode.id)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        runCatching { context.startActivity(intent) }
            .onFailure {
                AppLogRepository.warning(LogSource.SERVICE, "Could not open setup page", it)
            }
    }
}
