package com.tipstopnetwork.app.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Light mode: fewer visual effects for low-end / 32-bit phones. */
internal enum class LowGraphicsMode { AUTO, ON, OFF }

internal class LowGraphicsStore private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read())
    val mode: StateFlow<LowGraphicsMode> = mutable.asStateFlow()

    /** True when effects should be reduced right now. */
    fun effective(): Boolean = when (mutable.value) {
        LowGraphicsMode.ON -> true
        LowGraphicsMode.OFF -> false
        LowGraphicsMode.AUTO -> isLowEndDevice(appContext)
    }

    fun set(mode: LowGraphicsMode) {
        if (mutable.value == mode) return
        prefs.edit().putString(KEY, mode.name).apply()
        mutable.value = mode
    }

    private fun read(): LowGraphicsMode =
        runCatching { LowGraphicsMode.valueOf(prefs.getString(KEY, LowGraphicsMode.AUTO.name)!!) }
            .getOrDefault(LowGraphicsMode.AUTO)

    companion object {
        private const val PREFS = "app_preferences"
        private const val KEY = "low_graphics_mode"

        @Volatile private var instance: LowGraphicsStore? = null

        fun get(context: Context): LowGraphicsStore = instance ?: synchronized(this) {
            instance ?: LowGraphicsStore(context.applicationContext).also { instance = it }
        }

        /**
         * Low-end heuristics: 32-bit-only ABI (armeabi-v7a / x86), under
         * ~3 GB RAM, Android low-RAM flag, or very old Android. The halo
         * glow + infinite animations around the connect disc stutter
         * badly on such phones, so Auto turns light mode on for them.
         */
        fun isLowEndDevice(context: Context): Boolean {
            val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
            val only32Bit = abis.isNotEmpty() && abis.none { it.contains("64") }
            if (only32Bit) return true
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return true
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return false
            if (am.isLowRamDevice) return true
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            return info.totalMem in 1 until 3_221_225_472L // < 3 GiB
        }
    }
}
