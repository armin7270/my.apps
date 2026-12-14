package com.tipstopnetwork.app.engine.geph

import android.content.Context
import com.tipstopnetwork.app.core.AppFiles
import android.os.SystemClock
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Shared plumbing for Geph: where its files live, the engine's log, and a QUERY engine (dry run,
 * no ports, no account) that answers broker questions (free account, sign-in check, exit list)
 * while nothing is connected. It stops 20 s after the last question, so it never runs on in the
 * background. While a tunnel is up, questions go to the running engine instead.
 */
object GephEngine {

    fun available(context: Context): Boolean = GephProcess.binary(context.applicationContext) != null

    fun dir(context: Context): File = AppFiles.dir(context, "geph", AppFiles.NO_BACKUP_FIRST)
    private fun cacheDir(context: Context): File = File(dir(context), "cache").also {
        check(AppFiles.ensureDir(it)) { "Geph cache directory unavailable at ${it.absolutePath}" }
    }
    fun cacheFile(context: Context, cred: GephCredential): File = File(cacheDir(context), "db-" + cred.tag())
    internal fun socketPath(context: Context, name: String): String = File(dir(context), "$name.sock").absolutePath

    /** The running tunnel's engine, set by the coordinator while it is up. */
    @Volatile internal var liveControl: GephControl? = null

    // ── the query engine ─────────────────────────────────────────────────────────────────────

    @Volatile private var query: GephProcess? = null
    @Volatile private var queryControl: GephControl? = null
    private val queryLock = Any()
    private var users = 0
    private var idleStop: ScheduledFuture<*>? = null
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "geph-query-timer").apply { isDaemon = true } }

    /** Runs [block] against an engine that can answer broker questions. Blocking. */
    fun <T> withControl(context: Context, block: (GephControl) -> T): T {
        liveControl?.let { return block(it) }
        val control = synchronized(queryLock) {
            users++
            idleStop?.cancel(false)
            idleStop = null
            try {
                ensureQueryLocked(context.applicationContext)
            } catch (error: Throwable) {
                users--
                throw error
            }
        }
        try {
            return block(control)
        } finally {
            synchronized(queryLock) {
                users--
                if (users == 0) {
                    idleStop = timer.schedule({ synchronized(queryLock) { if (users == 0) stopQueryNow() } }, 20, TimeUnit.SECONDS)
                }
            }
        }
    }

    private fun ensureQueryLocked(app: Context): GephControl {
        queryControl?.takeIf { query?.isAlive == true }?.let { return it }
        val control = socketPath(app, "query")
        File(control).delete()
        val run = GephRun(
            credential = null,
            exit = GephExitChoice.AUTO,
            dryRun = true,
            controlSocket = control,
            cacheFile = File(cacheDir(app), "query-db").absolutePath,
        )
        val cfg = File(dir(app), "config-query.json")
        AppFiles.writeText(cfg, GephConfig.build(run).toString())
        val proc = GephProcess.start(app, "query", cfg, dir(app), onLine = { log(it) }, onExit = {})
        val c = GephControl(control)
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < deadline && proc.isAlive) {
            if (c.reachable()) {
                query = proc
                queryControl = c
                return c
            }
            Thread.sleep(250)
        }
        proc.stop(null)
        throw IllegalStateException("Geph did not start")
    }

    /** Stops the query engine now if nobody is using it (the app went to the background). */
    fun onAppBackground() {
        synchronized(queryLock) {
            if (users == 0) {
                idleStop?.cancel(false)
                idleStop = null
                stopQueryNow()
            }
        }
    }

    private fun stopQueryNow() {
        val proc = query ?: return
        query = null
        val c = queryControl
        queryControl = null
        Thread({ proc.stop(c) }, "geph-query-stop").start()
    }

    // ── log ───────────────────────────────────────────────────────────────────────────────────

    /** The losers of every route race: dozens of "failures" per successful connect. */
    private val NOISE = Regex("dial stage failed|returning unexpired cached|calling broker through|DEBUG|TRACE", RegexOption.IGNORE_CASE)
    private val IMPORTANT = Regex("error|fail|connected|exit|auth|level|panic", RegexOption.IGNORE_CASE)
    @Volatile private var lastLogAt = 0L
    @Volatile private var burst = 0

    /**
     * One engine line into the app log. Noise is dropped; ordinary info lines are rate-limited
     * (at most 20 per 10 s) so a chatty engine never keeps the CPU busy writing logs.
     */
    fun log(line: String) {
        if (NOISE.containsMatchIn(line)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastLogAt > 10_000L) { lastLogAt = now; burst = 0 }
        if (!IMPORTANT.containsMatchIn(line) && ++burst > 20) return
        AppLogRepository.debug(LogSource.SERVICE, "[GEPH] " + line.take(300))
    }
}
