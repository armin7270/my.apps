package com.tipstopnetwork.app.engine.sni

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Fragment intensity for TIP SNI. The values are Patterniha's proven MMDF fragA
 * profiles (MITM-DomainFronting v27): the ClientHello is chopped into tiny exact
 * pieces (lengths cycle per fragment) so the SNI never appears whole in one packet
 * for DPI to read. Large range-based chunks (the first shipped attempt) left the
 * SNI intact inside a single fragment and the ISP reset those connections.
 * Stage 1 fragments the tlshello; stage 2 (MEDIUM/STRONG) fragments the first
 * packet further. Delays are milliseconds.
 */
enum class SniIntensity(
    val lengths: String,
    val delays: String,
    val maxSplit: Int,
    val secondStageEnabled: Boolean,
    val secondLengths: String,
    val secondDelays: String,
    val secondMaxSplit: Int,
) {
    LIGHT(
        lengths = "6,32,1",
        delays = "0",
        maxSplit = 0,
        secondStageEnabled = false,
        secondLengths = "48,1",
        secondDelays = "1",
        secondMaxSplit = 11,
    ),
    MEDIUM(
        lengths = "6,32,1",
        delays = "0",
        maxSplit = 0,
        secondStageEnabled = true,
        secondLengths = "48,1",
        secondDelays = "1",
        secondMaxSplit = 11,
    ),
    STRONG(
        lengths = "6,99,1",
        delays = "0",
        maxSplit = 0,
        secondStageEnabled = true,
        secondLengths = "115,1",
        secondDelays = "1",
        secondMaxSplit = 11,
    );

    companion object {
        fun fromStored(raw: String?): SniIntensity =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: MEDIUM
    }
}

/**
 * Engine 6 (TIP SNI) settings. [fakeSni] and [frontIp] are used ONLY for the
 * best-effort reachability probe in SniConnectionCoordinator; the shipped engine
 * itself is fragment-only (no front mode).
 */
data class SniEngineSettings(
    val fakeSni: String = DEFAULT_FAKE_SNI,
    val intensity: SniIntensity = SniIntensity.MEDIUM,
    val fragmentEnabled: Boolean = true,
    val frontIp: String = DEFAULT_FRONT_IP,
) {
    fun validated(): SniEngineSettings = copy(
        fakeSni = fakeSni.trim(),
        frontIp = frontIp.trim().takeIf { IPV4_REGEX.matches(it) } ?: DEFAULT_FRONT_IP,
    )

    companion object {
        const val DEFAULT_FAKE_SNI = "auth.vercel.com"
        const val DEFAULT_FRONT_IP = "188.114.98.0"
        val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
        val DEFAULT = SniEngineSettings()
    }
}

class SniEngineStore private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(load())
    val settings: StateFlow<SniEngineSettings> = mutable.asStateFlow()

    fun snapshot(): SniEngineSettings = mutable.value

    @Synchronized
    fun save(value: SniEngineSettings) {
        val v = value.validated()
        prefs.edit()
            .putString(KEY_FAKE_SNI, v.fakeSni)
            .putString(KEY_INTENSITY, v.intensity.name)
            .putBoolean(KEY_FRAGMENT_ENABLED, v.fragmentEnabled)
            .putString(KEY_FRONT_IP, v.frontIp)
            .apply()
        mutable.value = v
    }

    @Synchronized
    fun update(transform: (SniEngineSettings) -> SniEngineSettings) {
        save(transform(mutable.value))
    }

    fun resetToDefaults() = save(SniEngineSettings.DEFAULT)

    private fun load(): SniEngineSettings {
        val d = SniEngineSettings.DEFAULT
        return SniEngineSettings(
            fakeSni = prefs.getString(KEY_FAKE_SNI, d.fakeSni) ?: d.fakeSni,
            intensity = SniIntensity.fromStored(prefs.getString(KEY_INTENSITY, null)),
            fragmentEnabled = prefs.getBoolean(KEY_FRAGMENT_ENABLED, d.fragmentEnabled),
            frontIp = prefs.getString(KEY_FRONT_IP, d.frontIp) ?: d.frontIp,
        ).validated()
    }

    companion object {
        private const val PREFS = "sni_engine_v1"
        private const val KEY_FAKE_SNI = "fakeSni"
        private const val KEY_INTENSITY = "intensity"
        private const val KEY_FRAGMENT_ENABLED = "fragmentEnabled"
        private const val KEY_FRONT_IP = "frontIp"

        @Volatile private var instance: SniEngineStore? = null
        fun get(context: Context): SniEngineStore = instance ?: synchronized(this) {
            instance ?: SniEngineStore(context.applicationContext).also { instance = it }
        }
    }
}
