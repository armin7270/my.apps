package ir.tipstopnetwork.app

import android.content.Context

/**
 * Persisted engine settings (PoW SNI from the SNI Scanner, Xray
 * profiles). Same durability contract as SplitKill: commit(), not
 * apply(), so closing the app right after saving cannot lose them
 * (Armin, 2026-12-20).
 */
object EngineSettings {
    private const val PREFS = "tipfree_engine_settings"

    fun powSni(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("pow_sni", null)?.takeIf { it.isNotBlank() }

    fun setPowSni(context: Context, sni: String?): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("pow_sni", sni?.trim()?.takeIf { it.isNotBlank() })
            .commit()

    /** Raw pasted Xray links / subscription URL, one per line. */
    fun xrayProfiles(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("xray_profiles", "") ?: ""

    fun setXrayProfiles(context: Context, raw: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("xray_profiles", raw).commit()
}
