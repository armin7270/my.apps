package com.tipstopnetwork.desktop.engine

import com.tipstopnetwork.desktop.model.DesktopEngine
import java.io.File

/**
 * One runner slot per engine. v1 implements [XrayRunner]; WireGuard / Geph /
 * Foxy / Tor runners plug into the same interface in v1.1 without UI changes.
 */
interface EngineRunner {
    val engine: DesktopEngine
    val isRunning: Boolean

    /**
     * Start the engine with the user's pasted config / share link.
     * Returns null on success, or a human-readable error message.
     */
    fun start(configInput: String): String?

    fun stop()
}

/** Placeholder for engines whose runner lands in v1.1. */
class ComingSoonRunner(override val engine: DesktopEngine) : EngineRunner {
    override val isRunning: Boolean get() = false
    override fun start(configInput: String): String =
        "${engine.displayName} arrives in v1.1 — Xray works today."

    override fun stop() = Unit
}

/** Where engine binaries (xray.exe, …) are looked for, in order. */
object EnginePaths {

    fun candidateDirs(dataDir: File): List<File> = listOfNotNull(
        System.getenv("TTN_ENGINES_DIR")?.takeIf { it.isNotBlank() }?.let { File(it) },
        // Set by Compose Desktop / jpackage for the packaged app image:
        // the workflow bundles engines under <resources>/engines.
        System.getProperty("compose.application.resources.dir")?.let { File(it, "engines") },
        File("engines"), // dev runs: ./engines next to the working dir
        File(dataDir, "engines"), // user-droppable: %APPDATA%/TipsTopNetwork/engines
    )

    fun find(dataDir: File, exeName: String): File? =
        candidateDirs(dataDir).map { File(it, exeName) }.firstOrNull { it.isFile }
}

/**
 * Xray engine: writes the generated config next to the settings, launches
 * `xray.exe run -c <config>` with output to a log file, and considers the
 * engine up when the process is still alive after a short warm-up.
 */
class XrayRunner(private val dataDir: File) : EngineRunner {

    override val engine: DesktopEngine = DesktopEngine.XRAY

    private var process: Process? = null

    override val isRunning: Boolean get() = process?.isAlive == true

    fun xrayExe(): File? = EnginePaths.find(dataDir, "xray.exe")

    override fun start(configInput: String): String? {
        stop()
        val exe = xrayExe() ?: return "xray.exe not found. Put it in an engines folder: " +
            EnginePaths.candidateDirs(dataDir).joinToString("  •  ") { it.absolutePath }
        val configJson = XrayConfigFactory.build(configInput)
            ?: return "Could not parse the config. Paste a vless://, vmess:// or trojan:// link, or a full JSON config."
        val configFile = File(dataDir, "xray-config.json")
        runCatching { configFile.writeText(configJson) }
            .onFailure { return "Could not write config: ${it.message}" }
        val logFile = File(dataDir, "xray.log")
        return try {
            process = ProcessBuilder(exe.absolutePath, "run", "-c", configFile.absolutePath)
                .directory(exe.parentFile)
                .redirectErrorStream(true)
                .redirectOutput(logFile)
                .start()
            Thread.sleep(1200)
            if (isRunning) {
                null
            } else {
                process = null
                "xray exited right away — see the log: ${logFile.absolutePath}"
            }
        } catch (e: Exception) {
            process = null
            "Could not start xray: ${e.message}"
        }
    }

    override fun stop() {
        val p = process ?: return
        process = null
        runCatching {
            p.destroy()
            if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
        }
    }
}
