package com.tipstopnetwork.app.core

import android.content.Context
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.UUID

/**
 * Central guard for every app-private file write (fix368).
 *
 * Root cause of the 2026-12-14 Auto failures: several engines called
 * `mkdirs()` without checking the result (or wrote into `filesDir` assuming
 * it existed), so on a fresh / cleared-data install — or when a regular file
 * sat where a directory was expected — the first `.tmp` / identity / torrc
 * write died with ENOENT and the whole engine failed.
 *
 * Rules enforced here:
 *  - [ensureDir] / [ensureParent] create the full parent chain, move a
 *    blocking regular file aside (never delete it), and verify writability.
 *  - [dir] / [file] resolve a relative path under filesDir, then
 *    noBackupFilesDir, then cacheDir (order configurable for stores that
 *    historically live in noBackupFilesDir). An already-existing file/dir
 *    in any root wins, so identities and caches are never orphaned by a
 *    root that merely became available again.
 *  - Every failure is logged with the absolute path and the reason.
 */
object AppFiles {

    enum class Root { FILES, NO_BACKUP, CACHE }

    val FILES_FIRST = listOf(Root.FILES, Root.NO_BACKUP, Root.CACHE)
    val NO_BACKUP_FIRST = listOf(Root.NO_BACKUP, Root.FILES, Root.CACHE)
    val CACHE_FIRST = listOf(Root.CACHE, Root.FILES, Root.NO_BACKUP)

    @Volatile private var selfHealLogged = false

    private fun rootFile(context: Context, root: Root): File? = runCatching {
        val app = context.applicationContext
        when (root) {
            Root.FILES -> app.filesDir
            Root.NO_BACKUP -> app.noBackupFilesDir
            Root.CACHE -> app.cacheDir
        }
    }.onFailure { error ->
        log("root $root unavailable: ${error.javaClass.simpleName}: ${error.message}")
    }.getOrNull()

    private fun candidates(context: Context, relative: String, order: List<Root>): List<File> =
        order.mapNotNull { rootFile(context, it) }
            .distinctBy { it.absolutePath }
            .map { root -> if (relative.isEmpty()) root else File(root, relative) }

    /** Creates [dir] and its parents; returns true only if it is a writable directory. */
    fun ensureDir(dir: File): Boolean {
        if (dir.isDirectory) {
            if (dir.canWrite()) return true
            runCatching { dir.setWritable(true, true); dir.setExecutable(true, true) }
            if (dir.canWrite()) return true
            log("directory not writable path=${dir.absolutePath} usableSpace=${dir.usableSpace}")
            return false
        }
        // A regular file (or dangling symlink) anywhere in the chain makes
        // mkdirs() fail silently; preserve it aside instead of deleting it.
        var cursor: File? = dir
        while (cursor != null) {
            if (cursor.exists() && !cursor.isDirectory) {
                if (!moveAside(cursor)) return false
            }
            cursor = cursor.parentFile
        }
        val created = runCatching { dir.mkdirs() }.getOrDefault(false)
        if ((created || dir.isDirectory) && dir.canWrite()) return true
        runCatching { dir.setWritable(true, true); dir.setExecutable(true, true) }
        val ok = dir.isDirectory && dir.canWrite()
        if (!ok) {
            log(
                "could not create directory path=${dir.absolutePath} exists=${dir.exists()} " +
                    "isDirectory=${dir.isDirectory} canWrite=${dir.canWrite()} " +
                    "parent=${dir.parentFile?.absolutePath} parentExists=${dir.parentFile?.exists()} " +
                    "parentCanWrite=${dir.parentFile?.canWrite()} usableSpace=${dir.usableSpace}",
            )
        }
        return ok
    }

    /** Ensures the parent directory of [file] exists and is writable. */
    fun ensureParent(file: File): Boolean {
        val parent = file.parentFile ?: return true
        if (ensureDir(parent)) return true
        log("parent directory unavailable for file path=${file.absolutePath}")
        return false
    }

    private fun moveAside(blocker: File): Boolean {
        val parent = blocker.parentFile
        val aside = File(parent, blocker.name + ".blocked-" + System.currentTimeMillis())
        val moved = runCatching { blocker.renameTo(aside) }.getOrDefault(false)
        if (moved) {
            log("moved blocking file aside from=${blocker.absolutePath} to=${aside.absolutePath}")
        } else {
            log("blocking file could not be moved path=${blocker.absolutePath}")
        }
        return moved
    }

    /**
     * Resolves (and creates) directory [relative] under the first usable
     * root in [order]. Existing directories win over creating a new one in
     * a higher-priority root.
     */
    fun dir(context: Context, relative: String, order: List<Root> = FILES_FIRST): File {
        val options = candidates(context, relative, order)
        options.firstOrNull { it.isDirectory && it.canWrite() }?.let { return it }
        for ((index, option) in options.withIndex()) {
            if (ensureDir(option)) {
                if (index > 0) {
                    log("directory fallback used relative=$relative path=${option.absolutePath}")
                }
                return option
            }
        }
        log("no usable root for directory relative=$relative tried=${options.map { it.absolutePath }}")
        return options.firstOrNull() ?: File(relative)
    }

    /**
     * Resolves file [relative] under the first usable root in [order],
     * creating its parent directory. An existing file in any root wins.
     */
    fun file(context: Context, relative: String, order: List<Root> = FILES_FIRST): File {
        val options = candidates(context, relative, order)
        options.firstOrNull { it.isFile }?.let { existing ->
            if (ensureParent(existing)) return existing
        }
        for ((index, option) in options.withIndex()) {
            if (ensureParent(option)) {
                if (index > 0) {
                    log("file fallback used relative=$relative path=${option.absolutePath}")
                }
                return option
            }
        }
        log("no usable root for file relative=$relative tried=${options.map { it.absolutePath }}")
        return options.firstOrNull() ?: File(relative)
    }

    /** First usable storage root itself (for geo assets / XRAY_LOCATION_ASSET). */
    fun root(context: Context, order: List<Root> = FILES_FIRST): File = dir(context, "", order)

    /**
     * `Context.getDir(name)` directory (Psiphon datastores), verified
     * writable; falls back to a same-named directory under the storage
     * roots if Android's app_<name> directory cannot be created.
     */
    fun dataDir(context: Context, name: String): File {
        val raw = runCatching { context.applicationContext.getDir(name, Context.MODE_PRIVATE) }.getOrNull()
        if (raw != null && ensureDir(raw)) return raw
        log("getDir unavailable name=$name path=${raw?.absolutePath}; using storage-root fallback")
        return dir(context, name)
    }

    /** Unique private temp directory, cache first, with root fallback. */
    fun tempDir(context: Context, prefix: String): File {
        for (root in CACHE_FIRST.mapNotNull { rootFile(context, it) }.distinctBy { it.absolutePath }) {
            if (!ensureDir(root)) continue
            val dir = File(root, prefix + UUID.randomUUID().toString().take(8))
            if (runCatching { dir.mkdir() }.getOrDefault(false) && dir.isDirectory) return dir
            log("temp directory creation failed path=${dir.absolutePath}")
        }
        throw IOException("Could not create temp directory with prefix $prefix")
    }

    fun writeText(file: File, text: String, charset: Charset = Charsets.UTF_8) {
        check(ensureParent(file)) { "Parent directory unavailable for ${file.absolutePath}" }
        try {
            file.writeText(text, charset)
        } catch (error: Throwable) {
            log("writeText failed path=${file.absolutePath} error=${error.javaClass.simpleName}: ${error.message}")
            throw error
        }
    }

    fun writeBytes(file: File, bytes: ByteArray) {
        check(ensureParent(file)) { "Parent directory unavailable for ${file.absolutePath}" }
        try {
            file.writeBytes(bytes)
        } catch (error: Throwable) {
            log("writeBytes failed path=${file.absolutePath} error=${error.javaClass.simpleName}: ${error.message}")
            throw error
        }
    }

    /**
     * Service/application-start self-heal: (re)create every known app
     * directory so a fresh or cleared-data install cannot hit ENOENT on
     * the first engine write. Never throws.
     */
    fun selfHeal(context: Context) {
        runCatching {
            val filesDirs = listOf(
                "", "auto", "direct-wireguard", "tor", "tor/data", "tor/cache", "tor/bin",
                "panel", "ssh", "uac-pow", "psiphon-tunnel2", "psiphon-ghost",
            )
            val noBackupDirs = listOf("", "geph", "geph/cache", "flux", "secrets")
            var failures = 0
            for (relative in filesDirs) {
                if (!dir(context, relative, FILES_FIRST).let { it.isDirectory && it.canWrite() }) failures++
            }
            for (relative in noBackupDirs) {
                if (!dir(context, relative, NO_BACKUP_FIRST).let { it.isDirectory && it.canWrite() }) failures++
            }
            if (!ensureDir(root(context, CACHE_FIRST))) failures++
            if (failures > 0) {
                log("selfHeal finished with $failures unavailable directorie(s)")
            } else if (!selfHealLogged) {
                selfHealLogged = true
                runCatching {
                    AppLogRepository.info(LogSource.APP, "AppFiles selfHeal: all app directories ready")
                }
            }
        }.onFailure { error ->
            log("selfHeal failed error=${error.javaClass.simpleName}: ${error.message}")
        }
    }

    private fun log(message: String) {
        runCatching { AppLogRepository.warning(LogSource.APP, "AppFiles: $message") }
    }
}
