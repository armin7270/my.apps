package com.tipstopnetwork.app.engine.geph

import android.content.Context
import com.tipstopnetwork.app.core.AppFiles
import android.util.Log
import com.tipstopnetwork.app.engine.tor.TorExec
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * One running geph5-client, exec'd from nativeLibraryDir as `libgeph.so` (built from Geph's
 * public source in CI, see .github/workflows/build.yml), the same way Firefox VPN's sing-box and
 * Tor are started: a child process with the app's UID, so a crash in it can never take the app
 * down, and its own sockets never loop through the VPN (the app excludes itself from the TUN).
 *
 * It runs as a local SOCKS5 proxy; the app's own TUN relay (hev / zeptun) carries the device
 * traffic to it, exactly like the other exec'd engines.
 */
internal class GephProcess private constructor(val name: String, private val process: Process) {

    val isAlive: Boolean get() = runCatching { process.isAlive }.getOrDefault(false)

    /** Asks the engine to exit, then makes sure of it. */
    fun stop(control: GephControl?) {
        if (!isAlive) return
        runCatching { control?.stop() }
        val gone = runCatching { process.waitFor(1_500, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!gone) {
            runCatching { process.destroy() }
            if (!runCatching { process.waitFor(1_000, TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
                runCatching { process.destroyForcibly() }
            }
        }
        runCatching { process.inputStream.close() }
        runCatching { process.outputStream.close() }
    }

    companion object {
        private const val TAG = "GephProcess"
        const val BINARY = "libgeph.so"

        fun binary(context: Context): File? =
            File(context.applicationInfo.nativeLibraryDir.orEmpty(), BINARY).takeIf { it.isFile }

        /**
         * Starts the engine with [configFile]. [onLine] gets every line it prints (ANSI stripped);
         * [onExit] fires once, off the main thread, when the process ends for any reason.
         */
        fun start(
            context: Context,
            name: String,
            configFile: File,
            workDir: File,
            onLine: (String) -> Unit,
            onExit: (Int) -> Unit,
        ): GephProcess {
            check(AppFiles.ensureDir(workDir)) { "Geph work directory unavailable at ${workDir.absolutePath}" }
            check(AppFiles.ensureParent(configFile)) { "Geph config directory unavailable for ${configFile.absolutePath}" }
            val bin = binary(context) ?: throw GephMissingException()
            val args = listOf("--config", configFile.absolutePath)
            val attempts = listOfNotNull(
                TorExec.argv(bin, args),
                TorExec.detectLinker()?.let { TorExec.argv(bin, args, linker = it) },
            ).distinct()
            var started: Process? = null
            var lastError: Throwable? = null
            for (argv in attempts) {
                val result = runCatching {
                    ProcessBuilder(argv).directory(workDir).redirectErrorStream(true).also { pb ->
                        pb.environment().apply {
                            // The debug default prints one line per losing path of every route race
                            // and writes each line into SQLite: info keeps the phone's CPU and
                            // flash out of it.
                            put("RUST_LOG", "geph=info,geph5_client=info")
                            put("NO_COLOR", "1")
                            put("TERM", "dumb")
                            put("HOME", workDir.absolutePath)
                            put("TMPDIR", AppFiles.root(context, AppFiles.CACHE_FIRST).absolutePath)
                        }
                    }.start()
                }
                if (result.isSuccess) {
                    started = result.getOrThrow()
                    break
                }
                lastError = result.exceptionOrNull()
            }
            val process = started ?: throw IllegalStateException("Could not start Geph", lastError)
            val gp = GephProcess(name, process)
            Thread({
                runCatching {
                    BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { r ->
                        while (true) {
                            val line = r.readLine() ?: break
                            val clean = line.replace(ANSI, "").trim()
                            if (clean.isNotEmpty()) onLine(clean)
                        }
                    }
                }
                val code = runCatching { process.waitFor() }.getOrDefault(-1)
                Log.i(TAG, "$name exited with $code")
                onExit(code)
            }, "geph-$name").apply { isDaemon = true }.start()
            return gp
        }

        private val ANSI = Regex("\u001B\\[[0-9;]*[A-Za-z]")
    }
}

class GephMissingException : IllegalStateException("libgeph.so is not bundled in this build")
