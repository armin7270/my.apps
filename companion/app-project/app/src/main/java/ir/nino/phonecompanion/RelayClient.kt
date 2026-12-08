package ir.nino.phonecompanion

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Dormant Telegram relay (v0.2). Runs inside [CompanionForegroundService]
 * and does nothing until a bot token and chat id are saved in MainActivity
 * (see [ControlState.isRelayConfigured]).
 *
 * Protocol: long-poll the Bot API `getUpdates` (plain HttpURLConnection,
 * no libraries). A message is a command only when ALL of these hold:
 *  - it comes from the configured chat id,
 *  - its text starts with the current on-device pairing code, a space,
 *    and the literal `WA`,
 *  - the rest is `contact|message` with both parts non-empty.
 * Example: `187898 WA Ali|سلام، رسیدی؟`
 *
 * A valid command runs the same WhatsApp flow as the on-device panel —
 * which still stops before sending and asks for approval on the phone.
 * Progress is reported back to the same Telegram chat. Anything malformed,
 * from the wrong chat, or with the wrong code is ignored and logged once.
 * Network or token failures are logged and retried next cycle; they must
 * never crash the host service.
 */
class RelayClient(private val context: Context) {

    @Volatile
    private var running = false

    private var thread: Thread? = null

    @Volatile
    private var lastUpdateId: Long = 0

    fun start() {
        if (running) return
        running = true
        val worker = Thread { loop() }
        worker.name = "RelayClient"
        worker.isDaemon = true
        thread = worker
        worker.start()
        CompanionLog.append(context, "RELAY", "Relay client started")
    }

    fun stop() {
        if (!running) return
        running = false
        thread?.interrupt()
        thread = null
        CompanionLog.append(context, "RELAY", "Relay client stopped")
    }

    fun isRunning(): Boolean = running

    private fun loop() {
        skipBacklog()
        while (running) {
            try {
                if (!ControlState.isRelayConfigured(context)) {
                    sleepQuietly(IDLE_SLEEP_MS)
                    continue
                }
                pollOnce()
            } catch (e: Exception) {
                CompanionLog.append(context, "RELAY", "Poll failed: " + e.message)
                sleepQuietly(ERROR_SLEEP_MS)
            }
        }
    }

    /**
     * On start, jump past any updates that arrived while the relay was
     * off, so a stale queued command can never execute later.
     */
    private fun skipBacklog() {
        try {
            if (!ControlState.isRelayConfigured(context)) return
            val result = callApi("getUpdates", JSONObject().put("timeout", 0))
            val updates = result?.optJSONArray("result") ?: return
            var skipped = 0
            for (i in 0 until updates.length()) {
                val update = updates.optJSONObject(i) ?: continue
                val id = update.optLong("update_id", 0)
                if (id > lastUpdateId) lastUpdateId = id
                skipped++
            }
            if (skipped > 0) {
                CompanionLog.append(context, "RELAY", "Skipped " + skipped + " backlog update(s)")
            }
        } catch (e: Exception) {
            CompanionLog.append(context, "RELAY", "Backlog skip failed: " + e.message)
        }
    }

    private fun pollOnce() {
        val params = JSONObject()
            .put("timeout", LONG_POLL_SECONDS)
            .put("offset", lastUpdateId + 1)
        val result = callApi("getUpdates", params) ?: return
        val updates = result.optJSONArray("result") ?: return
        for (i in 0 until updates.length()) {
            val update = updates.optJSONObject(i) ?: continue
            val id = update.optLong("update_id", 0)
            if (id > lastUpdateId) lastUpdateId = id
            handleUpdate(update)
        }
    }

    private fun handleUpdate(update: JSONObject) {
        val message = update.optJSONObject("message") ?: return
        val chat = message.optJSONObject("chat") ?: return
        val fromChatId = chat.optLong("id", 0).toString()
        val text = message.optString("text", "")

        if (fromChatId != ControlState.getRelayChatId(context)) {
            CompanionLog.append(context, "RELAY", "Ignored message from wrong chat: " + fromChatId)
            return
        }
        val command = parseCommand(text)
        if (command == null) {
            CompanionLog.append(context, "RELAY", "Ignored malformed or wrong-code message")
            return
        }
        val contact = command.first
        val messageText = command.second
        CompanionLog.append(context, "RELAY", "WA command accepted for contact: " + contact)

        val service = NinoAccessibilityService.activeInstance
        if (service == null) {
            CompanionLog.append(context, "RELAY", "Accessibility service not connected; command dropped")
            sendMessageAsync("failed: accessibility service not connected")
            return
        }
        val started = WhatsAppFlow.start(service, contact, messageText, RelayFlowListener())
        if (!started) {
            sendMessageAsync("failed: another flow is already running")
        }
    }

    /**
     * Parses `<pairing code> WA <contact>|<message>`. Returns null for
     * anything else, including a wrong pairing code.
     */
    private fun parseCommand(text: String): Pair<String, String>? {
        val trimmed = text.trim()
        val prefix = ControlState.ensurePairingCode(context) + " WA "
        if (!trimmed.startsWith(prefix)) return null
        val payload = trimmed.substring(prefix.length)
        val separator = payload.indexOf('|')
        if (separator < 0) return null
        val contact = payload.substring(0, separator).trim()
        val message = payload.substring(separator + 1).trim()
        if (contact.isEmpty() || message.isEmpty()) return null
        return Pair(contact, message)
    }

    /** Flow progress, reported back to the configured Telegram chat. */
    private inner class RelayFlowListener : WhatsAppFlow.Listener {
        override fun onTyping() {
            sendMessageAsync("typing…")
        }

        override fun onAwaitingApproval(contact: String, message: String) {
            sendMessageAsync("ready — waiting for your approval on the phone")
        }

        override fun onFinished(result: String) {
            sendMessageAsync(result)
        }
    }

    /** sendMessage is called from several threads; never block them on IO. */
    private fun sendMessageAsync(text: String) {
        val worker = Thread {
            try {
                val chatIdText = ControlState.getRelayChatId(context)
                val params = JSONObject()
                val chatIdLong = chatIdText.toLongOrNull()
                if (chatIdLong != null) {
                    params.put("chat_id", chatIdLong)
                } else {
                    params.put("chat_id", chatIdText)
                }
                params.put("text", text)
                callApi("sendMessage", params)
            } catch (e: Exception) {
                CompanionLog.append(context, "RELAY", "sendMessage failed: " + e.message)
            }
        }
        worker.name = "RelaySend"
        worker.isDaemon = true
        worker.start()
    }

    /**
     * One Bot API call. Returns the decoded response object, or null on any
     * failure (already logged). Never throws to the caller.
     */
    private fun callApi(method: String, params: JSONObject): JSONObject? {
        val token = ControlState.getBotToken(context)
        if (token.isBlank()) return null
        var connection: HttpURLConnection? = null
        try {
            connection = URL("https://api.telegram.org/bot" + token + "/" + method)
                .openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            val writer = OutputStreamWriter(connection.outputStream, "UTF-8")
            writer.write(params.toString())
            writer.flush()
            writer.close()
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            if (stream == null) {
                CompanionLog.append(context, "RELAY", method + " returned HTTP " + code)
                return null
            }
            val reader = BufferedReader(InputStreamReader(stream, "UTF-8"))
            val body = StringBuilder()
            var line = reader.readLine()
            while (line != null) {
                body.append(line)
                line = reader.readLine()
            }
            reader.close()
            val json = JSONObject(body.toString())
            if (!json.optBoolean("ok", false)) {
                CompanionLog.append(
                    context, "RELAY",
                    method + " not ok: " + json.optString("description", "HTTP " + code)
                )
                return null
            }
            return json
        } catch (e: Exception) {
            CompanionLog.append(context, "RELAY", method + " failed: " + e.message)
            return null
        } finally {
            connection?.disconnect()
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            // stop() interrupts; the running flag ends the loop.
        }
    }

    companion object {
        private const val LONG_POLL_SECONDS = 10
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 25_000
        private const val IDLE_SLEEP_MS = 5_000L
        private const val ERROR_SLEEP_MS = 3_000L
    }
}
