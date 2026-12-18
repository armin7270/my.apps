package ir.tipstopnetwork.app

import android.content.Context

/**
 * Split tunneling + Kill Switch settings (Armin, 2026-12-18).
 * Split: selected packages stay OUT of the TUN (addDisallowedApplication),
 * everything else goes through the VPN — v2rayNG-style.
 * Kill Switch: when on, a disconnect/engine death leaves a blocking
 * TUN up so traffic cannot leak direct until reconnect or manual off.
 */
object SplitKill {
    private const val PREFS = "tipfree_split_kill"

    fun splitPackages(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet("split", emptySet()) ?: emptySet()

    fun setSplitPackages(context: Context, packages: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet("split", packages).apply()
    }

    fun killSwitch(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("kill_switch", false)

    fun setKillSwitch(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("kill_switch", on).apply()
    }
}
