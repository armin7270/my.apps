package ir.tipstopnetwork.app

import android.content.Context

/**
 * Persistent native connection state — the single source of truth the UI
 * re-reads on launch/resume.
 *
 * Root cause of the 2026-12-16 device bug: connection state lived only
 * in the Flutter widget tree, and MainActivity re-registered a fresh
 * DirectEngine on every Activity creation. Leaving/returning (Activity
 * recreation) reset the UI to "disconnected" while TipsVpnService and
 * the TUN stayed up. State now lives here (in-process volatile +
 * SharedPreferences) and is only cleared by a real stop/revoke.
 */
object ConnectionState {
    private const val PREFS = "tipstopnetwork_connection_state"

    @Volatile var engine: String? = null
        private set
    @Volatile var exitIp: String? = null
        private set
    @Volatile var exitCountry: String? = null
        private set
    @Volatile var pingMs: Int = 0
        private set
    @Volatile var connectedAtMs: Long = 0L
        private set
    @Volatile var tunUp: Boolean = false
        private set

    val connected: Boolean get() = tunUp && engine != null

    @Synchronized
    fun markConnected(
        context: Context,
        engine: String,
        exitIp: String?,
        exitCountry: String?,
        pingMs: Int,
    ) {
        this.engine = engine
        this.exitIp = exitIp
        this.exitCountry = exitCountry
        if (pingMs > 0) this.pingMs = pingMs
        if (connectedAtMs <= 0L) connectedAtMs = System.currentTimeMillis()
        tunUp = true
        persist(context)
        LaunchActions.refreshSurfaces(context)
    }

    @Synchronized
    fun updateProof(context: Context, exitIp: String?, exitCountry: String?, pingMs: Int) {
        if (exitIp != null) this.exitIp = exitIp
        if (exitCountry != null) this.exitCountry = exitCountry
        if (pingMs > 0) this.pingMs = pingMs
        if (connected) persist(context)
    }

    /** Only the owning engine (or a revoke with engine=null) clears state. */
    @Synchronized
    fun markDisconnected(context: Context, engine: String? = null) {
        if (engine != null && this.engine != null && this.engine != engine) return
        this.engine = null
        exitIp = null
        exitCountry = null
        pingMs = 0
        connectedAtMs = 0L
        tunUp = false
        persist(context)
        LaunchActions.refreshSurfaces(context)
    }

    fun snapshot(context: Context): Map<String, Any?> {
        // TUN truth comes from the live service; persisted state alone
        // (e.g. after process death) must never claim "connected".
        val liveTun = TipsVpnService.instance?.isTunUp == true
        val paused = TipsVpnService.instance?.isPaused == true
        if (!liveTun && tunUp && !paused) {
            // Service died without a clean stop: reconcile honestly.
            markDisconnected(context)
        }
        if (engine == null) restore(context)
        // Paused still counts as an active session (engine alive,
        // TUN intentionally down until the deadline).
        val isConnected = (liveTun || paused) && engine != null
        return mapOf(
            "connected" to isConnected,
            "tunUp" to liveTun,
            "engine" to if (isConnected) engine else null,
            "exitIp" to if (isConnected) exitIp else null,
            "exitCountry" to if (isConnected) exitCountry else null,
            "pingMs" to if (isConnected) pingMs else 0,
            "connectedAtMs" to if (isConnected) connectedAtMs else 0L,
            "paused" to (TipsVpnService.instance?.isPaused == true),
            "pauseDeadlineMs" to ExtrasStore.pauseDeadlineMs(context),
        )
    }

    private fun persist(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("engine", engine)
            .putString("exitIp", exitIp)
            .putString("exitCountry", exitCountry)
            .putInt("pingMs", pingMs)
            .putLong("connectedAtMs", connectedAtMs)
            .putBoolean("tunUp", tunUp)
            .apply()
    }

    /** True when prefs claim a connection (used after process death). */
    fun persistedConnected(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("tunUp", false)

    private fun restore(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        engine = p.getString("engine", null)
        exitIp = p.getString("exitIp", null)
        exitCountry = p.getString("exitCountry", null)
        pingMs = p.getInt("pingMs", 0)
        connectedAtMs = p.getLong("connectedAtMs", 0L)
        tunUp = p.getBoolean("tunUp", false)
    }
}
