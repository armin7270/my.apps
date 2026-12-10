package com.tipstopnetwork.app.engine

import android.content.Context
import com.tipstopnetwork.app.core.ConnectionStateStore
import com.tipstopnetwork.app.engine.tor.TorStatusStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class EngineModeStore private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutableMode = MutableStateFlow(loadInitialMode())
    val mode: StateFlow<EngineMode> = mutableMode.asStateFlow()

    private fun loadInitialMode(): EngineMode {
        val stored = EngineMode.fromStored(prefs.getString(KEY_MODE, null))
        val introApplied = prefs.getBoolean(EngineDirectIntro.FLAG_KEY, false)
        val resolved = EngineDirectIntro.resolve(stored, introApplied)
        if (!introApplied || resolved != stored) {
            prefs.edit()
                .putString(KEY_MODE, resolved.id)
                .putBoolean(EngineDirectIntro.FLAG_KEY, true)
                .commit()
            if (!resolved.isTor) TorStatusStore.reset()
            if (!resolved.isPow) com.tipstopnetwork.app.engine.pow.PowStatusStore.reset()
            if (!resolved.isDirect) com.tipstopnetwork.app.engine.direct.DirectStatusStore.reset()
            if (!resolved.isServerless) com.tipstopnetwork.app.engine.serverless.ServerlessStatusStore.reset()
            if (!resolved.isPanel) com.tipstopnetwork.app.engine.panel.PanelStatusStore.reset()
            if (!resolved.isSsh) com.tipstopnetwork.app.engine.ssh.SshStatusStore.reset()
        }
        return resolved
    }

    fun snapshot(): EngineMode = mutableMode.value

    @Synchronized
    fun setMode(mode: EngineMode): EngineModeChangeResult {
        if (mode == mutableMode.value) return EngineModeChangeResult.APPLIED
        if (!canChangeEngineMode(ConnectionStateStore.state.value)) {
            return EngineModeChangeResult.BLOCKED_WHILE_ACTIVE
        }
        prefs.edit().putString(KEY_MODE, mode.id).apply()
        mutableMode.value = mode
        if (!mode.isTor) TorStatusStore.reset()
        if (!mode.isPow) com.tipstopnetwork.app.engine.pow.PowStatusStore.reset()
        if (!mode.isDirect) com.tipstopnetwork.app.engine.direct.DirectStatusStore.reset()
        if (!mode.isServerless) com.tipstopnetwork.app.engine.serverless.ServerlessStatusStore.reset()
        if (!mode.isPanel) com.tipstopnetwork.app.engine.panel.PanelStatusStore.reset()
        if (!mode.isSsh) com.tipstopnetwork.app.engine.ssh.SshStatusStore.reset()
        return EngineModeChangeResult.APPLIED
    }

    companion object {
        private const val PREFS = "connection_engine_v1"
        private const val KEY_MODE = "engine_mode"

        @Volatile private var instance: EngineModeStore? = null

        fun get(context: Context): EngineModeStore = instance ?: synchronized(this) {
            instance ?: EngineModeStore(context.applicationContext).also { instance = it }
        }
    }
}
