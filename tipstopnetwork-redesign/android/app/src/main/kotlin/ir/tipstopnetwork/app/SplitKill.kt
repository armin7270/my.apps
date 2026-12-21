package ir.tipstopnetwork.app

import android.content.Context

/**
 * Split tunneling + Kill Switch settings (Armin, 2026-12-18).
 * Split: selected packages stay OUT of the TUN (addDisallowedApplication),
 * everything else goes through the VPN — v2rayNG-style.
 * Kill Switch: when on, a disconnect/engine death leaves a blocking
 * TUN up so traffic cannot leak direct until reconnect or manual off.
 *
 * Persistence contract (Armin, 2026-12-20: "انتخاب برنامه برای عبور
 * مستقیم ذخیره نمی‌شود"): writes use commit(), not apply(). apply()
 * is asynchronous — closing/killing the app right after Save lost
 * the selection before it reached disk. Sets are defensively copied
 * both ways: SharedPreferences keeps the exact set instance passed
 * to putStringSet, and getStringSet hands back a live set callers
 * must not mutate; either aliasing silently corrupts the saved
 * selection. Callers get the commit result and must verify by
 * reading back.
 */
object SplitKill {
    private const val PREFS = "tipfree_split_kill"

    fun splitPackages(context: Context): Set<String> =
        HashSet(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getStringSet("split", emptySet()) ?: emptySet(),
        )

    /** Synchronous durable write; true only when it hit disk. */
    fun setSplitPackages(context: Context, packages: Set<String>): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet("split", HashSet(packages)).commit()

    fun killSwitch(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("kill_switch", false)

    /** Synchronous durable write; true only when it hit disk. */
    fun setKillSwitch(context: Context, on: Boolean): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("kill_switch", on).commit()
}
