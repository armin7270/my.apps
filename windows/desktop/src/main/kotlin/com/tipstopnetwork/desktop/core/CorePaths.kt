package com.tipstopnetwork.desktop.core

import java.io.File
import java.security.MessageDigest

/**
 * Locates the per-user data dir and the bundled engine binaries.
 *
 * Engine binaries ship as classpath resources under /engines/… (staged by
 * the `stageEngines` Gradle task from engines-bundle/, which CI fills).
 * Executables cannot run from inside a jar, so on first use each binary is
 * extracted to <dataDir>/cores/ (verified by size + SHA-256) and run there.
 */
object CorePaths {
    val dataDir: File by lazy {
        val appData = System.getenv("APPDATA")
        val base = if (!appData.isNullOrBlank()) File(appData, "TipsTopNetwork")
        else File(System.getProperty("user.home"), ".tipstopnetwork")
        base.apply { mkdirs() }
    }

    val coresDir: File by lazy { File(dataDir, "cores").apply { mkdirs() } }
    val runDir: File by lazy { File(dataDir, "run").apply { mkdirs() } }
    val logsDir: File by lazy { File(dataDir, "logs").apply { mkdirs() } }

    /** Resource paths (relative to /engines/) known to CI's bundle layout. */
    private val knownResources = listOf(
        "xray.exe", "geoip.dat", "geosite.dat",
        "geph5-client.exe", "foxybox.exe", "ciadpi.exe",
        "uac-psiphon.exe", "pow_server_entries.txt",
        "sing-box.exe", "libcronet.dll",
        "tor/tor.exe", "tor/lyrebird.exe", "tor/geoip", "tor/geoip6",
    )

    private fun sha256(f: File): String =
        MessageDigest.getInstance("SHA-256").digest(f.readBytes())
            .joinToString("") { "%02x".format(it) }

    /** Extract one bundled resource (e.g. "tor/tor.exe") into coresDir. */
    fun extractCore(resourcePath: String): File {
        val target = File(coresDir, resourcePath)
        target.parentFile?.mkdirs()
        val stream = CorePaths::class.java.getResourceAsStream("/engines/$resourcePath")
            ?: throw IllegalStateException(
                "Core binary '$resourcePath' is not bundled in this build. " +
                    "Reinstall TipsTopNetwork (the installer from CI bundles all cores)."
            )
        val bytes = stream.readBytes()
        val needsWrite = !target.exists() || target.length() != bytes.size.toLong()
        if (needsWrite) {
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeBytes(bytes)
            if (target.exists()) target.delete()
            check(tmp.renameTo(target)) { "Could not install core binary $resourcePath" }
        }
        return target
    }

    /** Extract every bundled core; returns map of resource path -> file. */
    fun extractAllCores(): Map<String, File> =
        knownResources.mapNotNull { res ->
            runCatching { extractCore(res) }.getOrNull()?.let { res to it }
        }.toMap()

    /** All staged resource paths, from the build-generated /engines/index.txt. */
    fun bundleIndex(): List<String> = runCatching {
        CorePaths::class.java.getResourceAsStream("/engines/index.txt")
            ?.readBytes()?.decodeToString()
            ?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toList()
    }.getOrNull() ?: knownResources

    /** Extract every bundled file under [prefix] (e.g. "tor/"), DLLs included. */
    fun extractBundle(prefix: String) {
        bundleIndex().filter { it.startsWith(prefix) }.forEach { runCatching { extractCore(it) } }
    }

    fun coreFile(resourcePath: String): File = File(coresDir, resourcePath)
}
