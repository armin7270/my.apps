package com.tipstopnetwork.app.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.first
import com.tipstopnetwork.app.BuildConfig
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.core.ConnectionStateStore
import com.tipstopnetwork.app.core.EngineSetupGuard
import com.tipstopnetwork.app.core.VpnController
import com.tipstopnetwork.app.location.GpsSpoofRuntime
import com.tipstopnetwork.app.settings.AdvancedSettingsStore
import com.tipstopnetwork.app.settings.CONNECTION_MODE_PROXY
import com.tipstopnetwork.app.settings.NetworkGuardStore
import com.tipstopnetwork.app.ui.theme.AppThemeStore
import com.tipstopnetwork.app.ui.theme.TipsTopNetworkTheme
import com.tipstopnetwork.app.ui.theme.UacThemeState
import com.tipstopnetwork.app.vpn.AutoConnectCoordinator
import com.tipstopnetwork.app.vpn.AutoConnectOrigin
import com.tipstopnetwork.app.vpn.ConnectionMetricsStore
import com.tipstopnetwork.app.vpn.LivePing
import com.tipstopnetwork.app.vpn.MonthlyTrafficStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val granted = result.resultCode == Activity.RESULT_OK || VpnService.prepare(this) == null
        if (granted) {
            startVpnService()
        } else {
            ConnectionStateStore.markError()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        continueConnectionStart()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppFontScale.wrap(newBase))
    }

    override fun applyOverrideConfiguration(overrideConfiguration: Configuration?) {
        super.applyOverrideConfiguration(overrideConfiguration?.let(AppFontScale::lock))
    }

    override fun getResources(): Resources {
        val resources = super.getResources()
        AppFontScale.lock(resources)
        return resources
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(AppFontScale.lock(newConfig))
        AppFontScale.lock(resources)
        applyShellOrientation()
    }

    private fun applyShellOrientation() {
        requestedOrientation = if (BuildConfig.TV_MODE) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyShellOrientation()
        GpsSpoofRuntime.attach(this)
        NetworkGuardStore.get(this)
        MonthlyTrafficStore.get(this)
        AutoConnectCoordinator.ensureWatching(this)
        // Phase 3 follow-up: status/navigation bar style follows the
        // effective theme mode instead of being fixed dark. Seed the store
        // (which mirrors the persisted mode into UacThemeState) and the
        // system-dark flag from the current configuration first.
        AppThemeStore.get(this)
        UacThemeState.systemDark =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
                Configuration.UI_MODE_NIGHT_NO
        applySystemBarStyle(UacThemeState.isLightEffective())
        setContent {
            val state = ConnectionStateStore.state.collectAsStateWithLifecycle().value
            TipsTopNetworkTheme {
                // Re-apply whenever the effective palette flips light/dark
                // (drawer toggle or a SYSTEM-mode change).
                val paletteLight = UacThemeState.palette.light
                SideEffect { applySystemBarStyle(paletteLight) }
                TvFocusProvider {
                    MainScreen(
                        state = state,
                        onConnect = ::beginConnect,
                        onDisconnect = ::beginDisconnect,
                        onSwitchProfile = ::beginProfileSwitch,
                        onMinimize = { moveTaskToBack(true) },
                        onCloseApp = { closeAppFromBack(state) },
                    )
                }
            }
        }
        if (savedInstanceState == null) {
            handleQuickTileIntent(intent)
            handleSetupIntent(intent)
        }
        if (savedInstanceState == null) {
            window.decorView.post { AutoConnectCoordinator.tryStart(this, AutoConnectOrigin.APP_START) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                runForegroundPingLoop()
            }
        }
    }

    override fun onStop() {
        // Geph's account sync only runs while the app is in front; settle it now.
        com.tipstopnetwork.app.engine.geph.GephEngine.onAppBackground()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleQuickTileIntent(intent)
        handleSetupIntent(intent)
    }

    /** Widget / QS tile / VpnController routed an unconfigured engine here. */
    private fun handleSetupIntent(source: Intent?) {
        val id = source?.getStringExtra(EngineSetupGuard.EXTRA_OPEN_SETUP_ENGINE) ?: return
        source.removeExtra(EngineSetupGuard.EXTRA_OPEN_SETUP_ENGINE)
        val mode = com.tipstopnetwork.app.engine.EngineMode.entries
            .firstOrNull { it.id == id } ?: return
        window.decorView.post { EngineSetupGuard.requestSetup(mode) }
    }

    private suspend fun runForegroundPingLoop() = coroutineScope {
        var awaitingFirst = true
        while (isActive) {
            if (ConnectionStateStore.state.value != ConnectionState.CONNECTED) {
                awaitingFirst = true
                // Suspend until connected instead of waking every 400 ms while idle.
                ConnectionStateStore.state.first { it == ConnectionState.CONNECTED }
                continue
            }
            if (awaitingFirst) {
                delay(LivePing.SETTLE_MS)
                if (ConnectionStateStore.state.value != ConnectionState.CONNECTED) continue
                awaitingFirst = false
            }
            LivePing.awaitChipSlot(this@MainActivity) {
                isActive && ConnectionStateStore.state.value == ConnectionState.CONNECTED
            }
            if (!isActive || ConnectionStateStore.state.value != ConnectionState.CONNECTED) continue
            if (ConnectionMetricsStore.metrics.value.latencyMs == null) {
                ConnectionMetricsStore.beginLatencyMeasurement()
            }
            val sample = withContext(Dispatchers.IO) {
                runCatching { LivePing.measure(this@MainActivity) }.getOrNull()
            }
            if (sample != null) {
                ConnectionMetricsStore.publishLivePing(sample)
            } else if (ConnectionMetricsStore.metrics.value.latencyMs == null) {
                ConnectionMetricsStore.finishLatencyMeasurement()
            }
            delay(LivePing.INTERVAL_MS)
        }
    }

    private fun beginConnect() {
        // Unconfigured Panel/SSH: setup page with hint, never a raw service
        // error. Covers the QS-tile intent path too (MainScreen's disc is
        // already guarded; this is the second line).
        EngineSetupGuard.unconfiguredEngine(this)?.let { unconfigured ->
            EngineSetupGuard.requestSetup(unconfigured)
            return
        }
        if (!ConnectionStateStore.tryBeginConnect()) return
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            continueConnectionStart()
        }
    }

    /** Light palette -> light bars with dark icons; dark palette -> dark bars. */
    private fun applySystemBarStyle(light: Boolean) {
        if (light) {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.light(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT,
                ),
                navigationBarStyle = SystemBarStyle.light(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT,
                ),
            )
        } else {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            )
        }
    }

    private fun handleQuickTileIntent(source: Intent?) {
        if (source?.getBooleanExtra(EXTRA_CONNECT_FROM_QUICK_TILE, false) != true) return
        source.removeExtra(EXTRA_CONNECT_FROM_QUICK_TILE)
        window.decorView.post { beginConnect() }
    }

    private fun continueConnectionStart() {
        if (AdvancedSettingsStore(this).snapshot().connectionMode == CONNECTION_MODE_PROXY) {
            startVpnService()
        } else {
            requestVpnPermission()
        }
    }

    private fun requestVpnPermission() {
        try {
            val prepareIntent = VpnService.prepare(this)
            if (prepareIntent == null) {
                startVpnService()
            } else {
                vpnPermissionLauncher.launch(prepareIntent)
            }
        } catch (_: Throwable) {
            ConnectionStateStore.markError()
        }
    }

    private fun startVpnService() {
        try {
            VpnController.start(this)
        } catch (_: Throwable) {
            ConnectionStateStore.markError()
        }
    }

    private fun beginDisconnect() {
        if (!ConnectionStateStore.tryBeginDisconnect()) return
        try {
            VpnController.stop(this)
        } catch (_: Throwable) {
            ConnectionStateStore.markDisconnected()
        }
    }

    private fun beginProfileSwitch() {
        try {
            VpnController.switchProfile(this)
        } catch (_: Throwable) {
            ConnectionStateStore.markError()
        }
    }

    private fun closeAppFromBack(state: ConnectionState) {
        if (state == ConnectionState.CONNECTING || state == ConnectionState.DISCONNECTING) {
            runCatching { VpnController.close(this) }
        }
        finishAndRemoveTask()
    }

    companion object {
        const val EXTRA_CONNECT_FROM_QUICK_TILE = "com.tipstopnetwork.app.extra.CONNECT_FROM_QUICK_TILE"
    }
}
