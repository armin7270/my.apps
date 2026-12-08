package ir.nino.phonecompanion

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared on-device activity log (DESIGN.md: "On-device log only").
 * Stored in app-private storage, appended by every component, capped in
 * size: once the file passes [MAX_BYTES] the oldest part is dropped so only
 * roughly the newest [KEEP_BYTES] remain.
 */
object CompanionLog {

    private const val LOG_FILE = "companion_log.txt"
    private const val MAX_BYTES = 64 * 1024
    private const val KEEP_BYTES = 48 * 1024

    private val lock = Any()
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    fun append(context: Context, tag: String, message: String) {
        synchronized(lock) {
            try {
                val file = File(context.filesDir, LOG_FILE)
                val line = timeFormat.format(Date()) + " [" + tag + "] " + message + "\n"
                file.appendText(line)
                trimIfNeeded(file)
            } catch (e: Exception) {
                // Logging must never crash a service; swallow IO failures.
            }
        }
    }

    fun read(context: Context): String {
        synchronized(lock) {
            val file = File(context.filesDir, LOG_FILE)
            if (!file.exists()) return ""
            return try {
                file.readText()
            } catch (e: Exception) {
                ""
            }
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            try {
                val file = File(context.filesDir, LOG_FILE)
                if (file.exists()) file.writeText("")
            } catch (e: Exception) {
                // See append(): never crash the caller.
            }
        }
    }

    private fun trimIfNeeded(file: File) {
        if (file.length() <= MAX_BYTES) return
        val text = file.readText()
        if (text.length <= KEEP_BYTES) return
        val tail = text.substring(text.length - KEEP_BYTES)
        val firstNewline = tail.indexOf('\n')
        val cleanTail = if (firstNewline >= 0) tail.substring(firstNewline + 1) else tail
        file.writeText(cleanTail)
    }
}
