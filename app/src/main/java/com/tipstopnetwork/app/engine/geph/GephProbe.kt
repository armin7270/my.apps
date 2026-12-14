package com.tipstopnetwork.app.engine.geph

import android.content.Context
import com.tipstopnetwork.app.core.AppFiles
import android.os.SystemClock
import com.tipstopnetwork.app.engine.wireguard.WgProbe
import com.tipstopnetwork.app.vpn.LivePing
import java.io.File

/**
 * «پینگ کشورها»: measures real latency through each Geph exit country, one at a time, so the
 * automatic choice can pick the fastest. Never while Geph is connected.
 *
 * Each probe runs on a COPY of the account's cache: it already holds today's connect token, and
 * the network allows about twenty of those per account per day; a fresh cache per country would
 * spend them and could leave the real connection without one.
 */
object GephProbe {
    private const val SESSION_BUDGET_MS = 45_000L

    data class Result(val country: String, val ok: Boolean, val ms: Long?)

    /** The network's exit list (net_status), kept for the picker. Blocking. */
    fun refreshExits(context: Context): kotlin.Result<List<GephExit>> = runCatching {
        val status = GephEngine.withControl(context) { it.netStatus() } ?: throw IllegalStateException("no answer")
        GephStore.get(context).saveNetStatus(status)
        GephExits.parse(status)
    }

    fun measure(
        context: Context,
        countries: List<String>,
        onResult: (Result) -> Unit,
        cancelled: () -> Boolean,
    ): List<Result> {
        val app = context.applicationContext
        check(GephEngine.liveControl == null) { "Geph is connected" }
        val cred = GephAccount.credential(app) ?: throw IllegalStateException("no Geph account")
        val dir = File(GephEngine.dir(app), "probe").apply {
            deleteRecursively()
            check(AppFiles.ensureDir(this)) { "Geph probe directory unavailable at $absolutePath" }
        }
        val db = File(dir, "db")
        val main = GephEngine.cacheFile(app, cred)
        listOf("", "-wal", "-shm").forEach { s ->
            val src = File(main.path + s)
            if (src.exists()) runCatching {
                val dest = File(db.path + s)
                check(AppFiles.ensureParent(dest)) { "Geph probe directory unavailable for ${dest.absolutePath}" }
                src.copyTo(dest, overwrite = true)
            }
        }
        val store = GephStore.get(app)
        val out = ArrayList<Result>()
        try {
            for (code in countries) {
                if (cancelled()) break
                val r = probeOne(app, cred, code, db, dir)
                store.recordPing(code, r.ok, r.ms)
                out += r
                onResult(r)
            }
        } finally {
            dir.deleteRecursively()
        }
        return out
    }

    private fun probeOne(app: Context, cred: GephCredential, code: String, db: File, dir: File): Result {
        val socket = File(dir, "probe.sock").apply { delete() }.absolutePath
        val port = WgProbe.freePort()
        val run = GephRun(
            credential = cred,
            exit = GephExitChoice(code),
            dryRun = false,
            controlSocket = socket,
            cacheFile = db.absolutePath,
            socks5 = "127.0.0.1:$port",
            allowDirect = GephStore.get(app).snapshot().allowDirect,
        )
        val cfg = File(dir, "config.json").apply { AppFiles.writeText(this, GephConfig.build(run).toString()) }
        val proc = GephProcess.start(app, "probe", cfg, dir, onLine = {}, onExit = {})
        val c = GephControl(socket)
        return try {
            val start = SystemClock.elapsedRealtime()
            var connected = false
            while (SystemClock.elapsedRealtime() - start < SESSION_BUDGET_MS && proc.isAlive) {
                if (runCatching { c.connInfo(3_000).connected }.getOrDefault(false)) { connected = true; break }
                Thread.sleep(400)
            }
            if (!connected) return Result(code, false, null)
            // The first request through a fresh session is slower; the second is the latency.
            LivePing.measure("127.0.0.1", port, 10_000)
            val ms = LivePing.measure("127.0.0.1", port, 10_000)
            Result(code, ms != null, ms)
        } catch (_: Exception) {
            Result(code, false, null)
        } finally {
            proc.stop(c)
        }
    }
}
