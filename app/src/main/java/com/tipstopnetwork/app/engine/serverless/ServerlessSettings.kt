package com.tipstopnetwork.app.engine.serverless

import android.content.Context
import com.tipstopnetwork.app.engine.bpb.BpbRange
import com.tipstopnetwork.app.engine.bpb.BpbSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * TIP Serverless settings.
 *
 * Serverless is the TipsTopNetwork equivalent of BPB-VPN's Serverless modes
 * (bia-pain-bache/BPB-VPN, GPL-3.0; behavior/config shape only, original
 * Kotlin here): no server and no account — the bundled Xray core dials the
 * real destination directly, either fragmenting the TLS ClientHello with
 * UDP noise (Packet) or resolving through encrypted DNS (DNS, see
 * [ServerlessDns]). It is a DPI/DNS-poisoning bypass only; the exit IP stays
 * the user's own IP.
 *
 * These settings are deliberately separate from the Xray BPB starter-package
 * toggles: Serverless must fragment even when the BPB fragment toggle for the
 * Xray engine is off, and its noise switch must not silently change Xray.
 * The value shapes are the existing [BpbSettings]/[BpbRange] ones.
 */
/**
 * Serverless sub-mode, mirroring BPB-VPN's two Serverless modes
 * (bia-pain-bache/BPB-VPN, GPL-3.0; behavior only, original Kotlin here):
 * [PACKET] fragments TLS + UDP noise; [DNS] leaves packets alone and wins by
 * resolving names through encrypted DNS (DoH, optionally fake-SNI wrapped)
 * instead of the poisoned system resolver. Both exit from the user's own IP.
 */
enum class ServerlessMode(val stored: String) {
    PACKET("packet"),
    DNS("dns");

    companion object {
        fun fromStored(value: String?): ServerlessMode =
            values().firstOrNull { it.stored == value } ?: PACKET
    }
}

data class ServerlessSettings(
    val mode: ServerlessMode = ServerlessMode.PACKET,
    /**
     * Both modes: add BPB's fake-SNI DoH servers (Cloudflare/Google/Quad9
     * over h2c, TLS-wrapped with a decoy SNI). Default ON here — BPB defaults
     * it off in DNS mode because its default resolver is the user's own
     * worker DoH (its Packet mode always uses fake-SNI h2c); we have no
     * worker, and plain DoH SNI (dns.google, cloudflare-dns.com) is filtered
     * in Iran — dialed through Packet's fragment outbound every query died
     * (device log 2026-12-11), so the fake-SNI path is what makes Serverless
     * resolution work at all.
     */
    val dnsFakeSni: Boolean = true,
    /** DNS mode: [com.tipstopnetwork.app.vpn.AdaptiveDnsResolvers] preset id. */
    val dnsPresetId: String = "cloudflare",
    /**
     * DNS mode: optional custom DoH URL (https://…), e.g. the user's own
     * panel/worker DoH endpoint — BPB's default-resolver equivalent. When
     * set it replaces the preset. Never logged in full (host only).
     */
    val dnsCustomUrl: String = "",
    /** `tlshello`, `1-1`, `1-2`, `1-3` or `1-5`. */
    val fragmentPackets: String = "tlshello",
    val fragmentLength: BpbRange = BpbRange(100, 200),
    val fragmentDelayMs: BpbRange = BpbRange(10, 20),
    /** 0 = omit maxSplit (Xray/BPB default); otherwise a fixed/range cap. */
    val fragmentMaxSplit: BpbRange = BpbRange(0, 0),
    val udpNoiseEnabled: Boolean = true,
    val udpNoiseCount: Int = 4,
    val udpNoiseSize: BpbRange = BpbRange(40, 70),
    val udpNoiseDelayMs: BpbRange = BpbRange(1, 5),
    val udpNoiseResetSeconds: BpbRange = BpbRange(30, 60),
) {
    fun validated(): ServerlessSettings {
        val bpb = toBpbSettings().validated()
        val custom = dnsCustomUrl.trim()
        return copy(
            // Safety net only; the UI refuses invalid links before saving.
            dnsCustomUrl = custom.takeIf {
                it.length <= 512 && it.startsWith("https://") &&
                    it.none { c -> c.isWhitespace() }
            }.orEmpty(),
            dnsPresetId = dnsPresetId.ifBlank { "cloudflare" },
            fragmentPackets = bpb.fragmentPackets,
            fragmentLength = bpb.fragmentLength,
            fragmentDelayMs = bpb.fragmentDelayMs,
            fragmentMaxSplit = bpb.fragmentMaxSplit,
            udpNoiseCount = bpb.udpNoiseCount,
            udpNoiseSize = bpb.udpNoiseSize,
            udpNoiseDelayMs = bpb.udpNoiseDelayMs,
            udpNoiseResetSeconds = bpb.udpNoiseResetSeconds,
        )
    }

    /** Effective BPB-shaped settings: fragment always on, noise per its switch. */
    fun toBpbSettings(): BpbSettings = BpbSettings(
        fragmentEnabled = true,
        fragmentPackets = fragmentPackets,
        fragmentLength = fragmentLength,
        fragmentDelayMs = fragmentDelayMs,
        fragmentMaxSplit = fragmentMaxSplit,
        udpNoiseEnabled = udpNoiseEnabled,
        udpNoiseCount = udpNoiseCount,
        udpNoiseSize = udpNoiseSize,
        udpNoiseDelayMs = udpNoiseDelayMs,
        udpNoiseResetSeconds = udpNoiseResetSeconds,
        sanctionEnabled = false,
    )

    companion object {
        val DEFAULT = ServerlessSettings()
    }
}

/** SharedPreferences store mirroring [com.tipstopnetwork.app.engine.bpb.BpbSettingsStore]. */
class ServerlessSettingsStore private constructor(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read())
    val state: StateFlow<ServerlessSettings> = mutable.asStateFlow()

    fun snapshot(): ServerlessSettings = mutable.value

    @Synchronized
    fun save(value: ServerlessSettings): ServerlessSettings {
        val v = value.validated()
        prefs.edit()
            .putString("mode", v.mode.stored)
            .putBoolean("dns_fake_sni", v.dnsFakeSni)
            .putString("dns_preset", v.dnsPresetId)
            .putString("dns_custom_url", v.dnsCustomUrl)
            .putString("fragment_packets", v.fragmentPackets)
            .putString("fragment_length", v.fragmentLength.xray)
            .putString("fragment_delay_ms", v.fragmentDelayMs.xray)
            .putString("fragment_max_split", v.fragmentMaxSplit.xray)
            .putBoolean("udp_noise_enabled", v.udpNoiseEnabled)
            .putInt("udp_noise_count", v.udpNoiseCount)
            .putString("udp_noise_size", v.udpNoiseSize.xray)
            .putString("udp_noise_delay_ms", v.udpNoiseDelayMs.xray)
            .putString("udp_noise_reset_s", v.udpNoiseResetSeconds.xray)
            .apply()
        mutable.value = v
        return v
    }

    fun update(block: (ServerlessSettings) -> ServerlessSettings): ServerlessSettings =
        save(block(snapshot()))

    fun resetDefaults(): ServerlessSettings = save(ServerlessSettings.DEFAULT)

    private fun read(): ServerlessSettings {
        val d = ServerlessSettings.DEFAULT
        fun s(key: String, default: String) = prefs.getString(key, default) ?: default
        fun range(key: String, default: BpbRange) =
            BpbRange.parse(s(key, default.xray)) ?: default
        return ServerlessSettings(
            mode = ServerlessMode.fromStored(prefs.getString("mode", null)),
            dnsFakeSni = prefs.getBoolean("dns_fake_sni", d.dnsFakeSni),
            dnsPresetId = s("dns_preset", d.dnsPresetId),
            dnsCustomUrl = s("dns_custom_url", d.dnsCustomUrl),
            fragmentPackets = s("fragment_packets", d.fragmentPackets),
            fragmentLength = range("fragment_length", d.fragmentLength),
            fragmentDelayMs = range("fragment_delay_ms", d.fragmentDelayMs),
            fragmentMaxSplit = range("fragment_max_split", d.fragmentMaxSplit),
            udpNoiseEnabled = prefs.getBoolean("udp_noise_enabled", d.udpNoiseEnabled),
            udpNoiseCount = prefs.getInt("udp_noise_count", d.udpNoiseCount),
            udpNoiseSize = range("udp_noise_size", d.udpNoiseSize),
            udpNoiseDelayMs = range("udp_noise_delay_ms", d.udpNoiseDelayMs),
            udpNoiseResetSeconds = range("udp_noise_reset_s", d.udpNoiseResetSeconds),
        ).validated()
    }

    companion object {
        private const val PREFS = "serverless_engine_v1"

        @Volatile private var instance: ServerlessSettingsStore? = null

        fun get(context: Context): ServerlessSettingsStore =
            instance ?: synchronized(this) {
                instance ?: ServerlessSettingsStore(context.applicationContext).also { instance = it }
            }
    }
}
