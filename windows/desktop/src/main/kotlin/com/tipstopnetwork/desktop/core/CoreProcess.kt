package com.tipstopnetwork.desktop.core

import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * One running engine core process. Logs are appended to a per-engine log
 * file under logsDir and the tail is kept in memory for the UI.
 */
class CoreProcess(
    val tag: String,
    private val process: Process,
    val logFile: File,
) {
    @Volatile var tail: String = ""
        private set

    init {
        Thread({
            runCatching {
                logFile.bufferedWriter().use { w ->
                    process.inputStream.bufferedReader().forEachLine { line ->
                        w.write(line); w.newLine(); w.flush()
                        synchronized(this) {
                            tail = (tail + "\n" + line).takeLast(6000)
                        }
                    }
                }
            }
        }, "core-log-$tag").apply { isDaemon = true }.start()
    }

    val isAlive: Boolean get() = process.isAlive

    fun stop(graceMs: Long = 1500) {
        if (!process.isAlive) return
        process.destroy()
        if (!process.waitFor(graceMs, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            process.waitFor(1000, TimeUnit.MILLISECONDS)
        }
    }
}

object ProcessRunner {
    /**
     * Start [exe] with [args] in [workDir]. The child's stdout+stderr are
     * merged into its log. Paths are passed as discrete argv entries
     * (ProcessBuilder never goes through a shell), so spaces in paths are
     * safe without manual quoting.
     */
    fun start(tag: String, exe: File, args: List<String>, workDir: File, env: Map<String, String> = emptyMap()): CoreProcess {
        require(exe.exists()) { "Core binary missing: ${exe.absolutePath}" }
        workDir.mkdirs()
        val logFile = File(CorePaths.logsDir, "$tag.log")
        val pb = ProcessBuilder(listOf(exe.absolutePath) + args)
            .directory(workDir)
            .redirectErrorStream(true)
        env.forEach { (k, v) -> pb.environment()[k] = v }
        val proc = pb.start()
        return CoreProcess(tag, proc, logFile)
    }
}

/** TCP-connect probe + minimal SOCKS5 no-auth handshake against a local port. */
object SocksHealth {
    fun tcpOpen(port: Int, timeoutMs: Int = 600): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), timeoutMs); true }
    }.getOrDefault(false)

    fun socks5Ready(port: Int, timeoutMs: Int = 800): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            s.soTimeout = timeoutMs
            s.getOutputStream().write(byteArrayOf(0x05, 0x01, 0x00))
            s.getOutputStream().flush()
            val buf = ByteArray(2)
            var read = 0
            while (read < 2) {
                val n = s.getInputStream().read(buf, read, 2 - read)
                if (n < 0) return false
                read += n
            }
            buf[0] == 0x05.toByte() && buf[1] == 0x00.toByte()
        }
    }.getOrDefault(false)

    /** Poll until the SOCKS5 port answers a handshake or [timeoutMs] elapses. */
    suspend fun awaitSocks(port: Int, timeoutMs: Long = 30_000, proc: CoreProcess? = null): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (proc != null && !proc.isAlive) return false
            if (withContext(Dispatchers.IO) { socks5Ready(port) }) return true
            delay(300)
        }
        return false
    }
}
