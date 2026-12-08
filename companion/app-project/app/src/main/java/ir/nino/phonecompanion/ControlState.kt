package ir.nino.phonecompanion

import android.content.Context
import kotlin.random.Random

/**
 * Small shared state, backed by SharedPreferences:
 *  - the local pairing code (DESIGN.md: one-time code shown on the phone;
 *    in v0.1 it is only generated, displayed and stored locally — there is
 *    no network channel yet), and
 *  - the "control disabled" kill flag set by the STOP button / notification
 *    Stop action. Every service checks [isControlEnabled] before acting.
 */
object ControlState {

    private const val PREFS = "companion_state"
    private const val KEY_DISABLED = "control_disabled"
    private const val KEY_PAIRING_CODE = "pairing_code"
    private const val KEY_SERVICE_RUNNING = "service_running"

    fun isServiceRunning(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_SERVICE_RUNNING, false)
    }

    fun setServiceRunning(context: Context, running: Boolean) {
        prefs(context).edit().putBoolean(KEY_SERVICE_RUNNING, running).apply()
    }

    fun isControlEnabled(context: Context): Boolean {
        return !prefs(context).getBoolean(KEY_DISABLED, false)
    }

    fun setControlDisabled(context: Context, disabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DISABLED, disabled).apply()
    }

    /** Returns the stored pairing code, generating one on first use. */
    fun ensurePairingCode(context: Context): String {
        val existing = prefs(context).getString(KEY_PAIRING_CODE, null)
        if (existing != null) return existing
        return regeneratePairingCode(context)
    }

    fun regeneratePairingCode(context: Context): String {
        val code = Random.nextInt(100000, 1000000).toString()
        prefs(context).edit().putString(KEY_PAIRING_CODE, code).apply()
        return code
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
