package ir.nino.phonecompanion

import android.content.Context
import kotlin.random.Random

/**
 * Small shared state, backed by SharedPreferences:
 *  - the local pairing code (DESIGN.md: one-time code shown on the phone;
 *    in v0.2 the Telegram relay also uses it as the command password), and
 *  - the "control disabled" kill flag set by the STOP button / notification
 *    Stop action. Every service checks [isControlEnabled] before acting,
 *  - the Telegram relay settings (bot token + chat id), dormant until both
 *    are set — see [isRelayConfigured] and RelayClient.
 */
object ControlState {

    private const val PREFS = "companion_state"
    private const val KEY_DISABLED = "control_disabled"
    private const val KEY_PAIRING_CODE = "pairing_code"
    private const val KEY_SERVICE_RUNNING = "service_running"
    private const val KEY_BOT_TOKEN = "relay_bot_token"
    private const val KEY_RELAY_CHAT_ID = "relay_chat_id"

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

    // ------------------------------------------------------------------
    // Telegram relay settings (v0.2). Stored on-device only; the token is
    // never logged and never leaves the phone except to api.telegram.org.
    // ------------------------------------------------------------------

    fun getBotToken(context: Context): String {
        return prefs(context).getString(KEY_BOT_TOKEN, null)?.trim() ?: ""
    }

    fun setBotToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_BOT_TOKEN, token.trim()).apply()
    }

    fun getRelayChatId(context: Context): String {
        return prefs(context).getString(KEY_RELAY_CHAT_ID, null)?.trim() ?: ""
    }

    fun setRelayChatId(context: Context, chatId: String) {
        prefs(context).edit().putString(KEY_RELAY_CHAT_ID, chatId.trim()).apply()
    }

    /** The relay stays dormant until BOTH values are present. */
    fun isRelayConfigured(context: Context): Boolean {
        return getBotToken(context).isNotEmpty() && getRelayChatId(context).isNotEmpty()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
