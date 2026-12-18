package ir.tipstopnetwork.app

import android.content.Context
import java.io.File

/**
 * Global crash capture (Armin, 2026-12-18: Tor connected, then the app
 * "closed mid-work" with nothing shown). Before this there was NO
 * uncaught-exception handler on Android and no breadcrumb trail, so a
 * native/JVM death was silent and undiagnosable.
 *
 * Root-cause pressure found in the Tor path: hev ran with
 * max-session-count: 0 (unlimited) + 256KiB TCP buffers and a 300s
 * timeout, and the domestic-split/fragment proxies spawned an
 * unbounded thread pair per connection. On a slow Tor circuit
 * (ping ~6s) sessions pile up instead of dying, memory/thread count
 * grows until Android kills the process — which looks exactly like
 * "the app closed by itself". Those bounds are now capped in
 * TipsVpnService/TorEngine; this handler makes any remaining death
 * visible: a sanitized diagnostic (no secrets, no account codes, no
 * bridge lines) is written synchronously and shown in the Activity
 * (log + status) on the next launch via the `lastCrash` channel call.
 */
object CrashLog {
    private const val FILE = "crash-last.txt"
    private const val BREADCRUMB = "crash-breadcrumb.txt"
    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            // Never swallow: hand back to the system handler so the
            // process still dies honestly instead of zombie-running.
            if (previous != null) previous.uncaughtException(thread, error)
            else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    /** Last real milestone (engine/phase only, never secrets). */
    fun breadcrumb(context: Context, text: String) {
        runCatching {
            File(context.applicationContext.filesDir, BREADCRUMB)
                .writeText("${System.currentTimeMillis()} ${sanitize(text)}")
        }
    }

    /**
     * Lifecycle diagnostic (not a crash): e.g. the process was killed
     * while the VPN was up and START_STICKY restarted the service with
     * a dead tunnel. Shown on next launch exactly like a crash report
     * so a silent force-close is never silent again. No secrets.
     */
    fun note(context: Context, text: String) {
        runCatching {
            File(context.applicationContext.filesDir, FILE)
                .writeText("TipFree lifecycle: ${sanitize(text)}")
        }
    }

    /** Read + clear the stored crash report; null when none. */
    fun consume(context: Context): String? {
        val f = File(context.applicationContext.filesDir, FILE)
        if (!f.isFile) return null
        val text = runCatching { f.readText().take(4000) }.getOrNull()
        runCatching { f.delete() }
        return text?.takeIf { it.isNotBlank() }
    }

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val crumb = runCatching {
            File(context.filesDir, BREADCRUMB).readText().take(300)
        }.getOrDefault("")
        val frames = error.stackTrace.take(12)
            .joinToString("\n") { "  at ${it.className}.${it.methodName}(${it.fileName}:${it.lineNumber})" }
        val cause = error.cause?.let {
            "\ncause: ${it.javaClass.name}: ${sanitize(it.message ?: "")}"
        } ?: ""
        File(context.filesDir, FILE).writeText(
            "time=${System.currentTimeMillis()}\n" +
                "thread=${sanitize(thread.name)}\n" +
                "error=${error.javaClass.name}: ${sanitize(error.message ?: "")}$cause\n" +
                "breadcrumb=${sanitize(crumb)}\n" +
                "connectedEngine=${ConnectionState.engine ?: "none"} " +
                "tunUp=${ConnectionState.tunUp}\n" +
                frames + "\n",
        )
    }

    /** Strip anything that could be a secret: long digit runs (account
     * codes), hex blobs, URLs with paths, bridge/config lines. */
    internal fun sanitize(text: String): String = text
        .replace(Regex("\\d{12,}"), "<digits>")
        .replace(Regex("[0-9a-fA-F]{32,}"), "<hex>")
        .replace(Regex("https?://\\S+"), "<url>")
        .replace(Regex("(?i)(secret|password|token|bridge)\\S*"), "<redacted>")
        .take(500)
}
