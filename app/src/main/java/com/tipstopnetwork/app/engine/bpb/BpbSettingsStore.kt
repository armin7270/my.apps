package com.tipstopnetwork.app.engine.bpb

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * SharedPreferences store for [BpbSettings], mirroring the DirectDomainWhitelist
 * singleton pattern: one process-wide instance, StateFlow for Compose, plain
 * [snapshot] for the VPN service / config builders.
 */
class BpbSettingsStore private constructor(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read())
    val state: StateFlow<BpbSettings> = mutable.asStateFlow()

    fun snapshot(): BpbSettings = mutable.value

    @Synchronized
    fun save(value: BpbSettings): BpbSettings {
        val v = value.validated()
        prefs.edit()
            .putBoolean("fragment_enabled", v.fragmentEnabled)
            .putString("fragment_packets", v.fragmentPackets)
            .putString("fragment_length", v.fragmentLength.xray)
            .putString("fragment_delay_ms", v.fragmentDelayMs.xray)
            .putString("fragment_max_split", v.fragmentMaxSplit.xray)
            .putBoolean("udp_noise_enabled", v.udpNoiseEnabled)
            .putInt("udp_noise_count", v.udpNoiseCount)
            .putString("udp_noise_size", v.udpNoiseSize.xray)
            .putString("udp_noise_delay_ms", v.udpNoiseDelayMs.xray)
            .putString("udp_noise_reset_s", v.udpNoiseResetSeconds.xray)
            .putBoolean("sanction_enabled", v.sanctionEnabled)
            .putString("sanction_dns", v.sanctionDns)
            .putString("sanction_categories", v.sanctionCategories.joinToString(","))
            .putString("sanction_custom_domains", v.sanctionCustomDomains.joinToString("\n"))
            .putBoolean("block_ads", v.blockAds)
            .putBoolean("block_malware", v.blockMalware)
            .putBoolean("block_phishing", v.blockPhishing)
            .putBoolean("chain_enabled", v.chainEnabled)
            .putString("chain_uri", v.chainUri)
            .apply()
        mutable.value = v
        return v
    }

    fun update(block: (BpbSettings) -> BpbSettings): BpbSettings = save(block(snapshot()))

    fun resetDefaults(): BpbSettings = save(BpbSettings.DEFAULT)

    private fun read(): BpbSettings {
        val d = BpbSettings.DEFAULT
        fun b(key: String, default: Boolean) = prefs.getBoolean(key, default)
        fun s(key: String, default: String) = prefs.getString(key, default) ?: default
        fun range(key: String, default: BpbRange) =
            BpbRange.parse(s(key, default.xray)) ?: default
        val categoriesRaw = prefs.getString("sanction_categories", null)
        return BpbSettings(
            fragmentEnabled = b("fragment_enabled", d.fragmentEnabled),
            fragmentPackets = s("fragment_packets", d.fragmentPackets),
            fragmentLength = range("fragment_length", d.fragmentLength),
            fragmentDelayMs = range("fragment_delay_ms", d.fragmentDelayMs),
            fragmentMaxSplit = range("fragment_max_split", d.fragmentMaxSplit),
            udpNoiseEnabled = b("udp_noise_enabled", d.udpNoiseEnabled),
            udpNoiseCount = prefs.getInt("udp_noise_count", d.udpNoiseCount),
            udpNoiseSize = range("udp_noise_size", d.udpNoiseSize),
            udpNoiseDelayMs = range("udp_noise_delay_ms", d.udpNoiseDelayMs),
            udpNoiseResetSeconds = range("udp_noise_reset_s", d.udpNoiseResetSeconds),
            sanctionEnabled = b("sanction_enabled", d.sanctionEnabled),
            sanctionDns = s("sanction_dns", d.sanctionDns),
            // Absent key = first run = all presets; stored empty = user turned all off.
            sanctionCategories = categoriesRaw
                ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
                ?: d.sanctionCategories,
            sanctionCustomDomains = s("sanction_custom_domains", "")
                .split('\n', ',', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() },
            blockAds = b("block_ads", d.blockAds),
            blockMalware = b("block_malware", d.blockMalware),
            blockPhishing = b("block_phishing", d.blockPhishing),
            chainEnabled = b("chain_enabled", d.chainEnabled),
            chainUri = s("chain_uri", d.chainUri),
        ).validated()
    }

    companion object {
        private const val PREFS = "bpb_features_v1"

        @Volatile private var instance: BpbSettingsStore? = null

        fun get(context: Context): BpbSettingsStore =
            instance ?: synchronized(this) {
                instance ?: BpbSettingsStore(context.applicationContext).also { instance = it }
            }

        /** Defaults until [get] has been called once (UI / VPN start). */
        fun snapshotOrDefault(): BpbSettings = instance?.snapshot() ?: BpbSettings.DEFAULT
    }
}
