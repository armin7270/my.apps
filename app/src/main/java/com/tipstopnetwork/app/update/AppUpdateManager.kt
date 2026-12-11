package com.tipstopnetwork.app.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import com.tipstopnetwork.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.io.File
import java.net.URL
import java.security.MessageDigest
import kotlin.math.max

internal data class AppRelease(
    val version: String,
    val tagName: String,
    val title: String,
    val notes: String,
    val apkName: String,
    val apkUrl: String,
    val releaseUrl: String,
    /** Asset upload time; the `latest` tag has no version, so this is the update signal. */
    val apkUpdatedAtMs: Long = 0L,
    val apkSizeBytes: Long = 0L,
    /** GitHub asset digest (hex SHA-256, no prefix); empty when the API omits it. */
    val apkDigestSha256: String = "",
)

internal sealed interface UpdateCheckResult {
    data object Current : UpdateCheckResult
    data class Available(val release: AppRelease) : UpdateCheckResult
}

internal sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object UpToDate : UpdateUiState
    data class Available(val release: AppRelease) : UpdateUiState
    data class Downloading(val release: AppRelease, val progress: Int?) : UpdateUiState
    data class Ready(val release: AppRelease, val message: String) : UpdateUiState
    data class Error(val message: String, val release: AppRelease? = null) : UpdateUiState
}

internal class AppUpdateManager(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        // TipsTopNetwork: checks Armin's own release repo (UPDATE_REPO
        // below), pinned to the fixed `latest` tag the cloud build
        // publishes to.
        if (!UPDATE_CHECK_ENABLED) return@withContext UpdateCheckResult.Current
        val connection = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = NETWORK_TIMEOUT_MS
            readTimeout = NETWORK_TIMEOUT_MS
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "TipsTopNetwork/${BuildConfig.VERSION_NAME}")
        }
        try {
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                error("GitHub Releases returned HTTP $status")
            }
            val release = parseRelease(
                connection.inputStream.bufferedReader().use { it.readText() },
                resolveInstalledApkVariant(),
            )
            val installed = runCatching {
                appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            }.getOrNull()
            // The `latest` release name carries no version number, so the
            // signal is: asset published after this install AND not the very
            // file already installed (digest compare kills false prompts
            // when the same build is re-uploaded).
            val newerByAsset = installed != null &&
                release.apkUpdatedAtMs > installed.lastUpdateTime + ASSET_TIME_GRACE_MS &&
                (release.apkDigestSha256.isBlank() ||
                    release.apkDigestSha256 != installedApkDigest(installed.lastUpdateTime))
            if (isVersionNewer(release.version, BuildConfig.VERSION_NAME) || newerByAsset) {
                UpdateCheckResult.Available(release)
            } else {
                UpdateCheckResult.Current
            }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun downloadAndInstall(
        release: AppRelease,
        onProgress: (Int?) -> Unit,
    ) {
        require(Uri.parse(release.apkUrl).scheme.equals("https", ignoreCase = true)) {
            "The release APK does not use HTTPS"
        }
        val downloadManager = appContext.getSystemService(DownloadManager::class.java)
            ?: error("Android Download Manager is unavailable")
        val safeVersion = release.version.replace(Regex("[^0-9A-Za-z._-]"), "_")
        val fileName = "TipsTopNetwork-$safeVersion-${System.currentTimeMillis()}.apk"
        val request = DownloadManager.Request(Uri.parse(release.apkUrl))
            .setTitle("TipsTopNetwork ${release.version}")
            .setDescription("Downloading the verified GitHub release")
            .setMimeType(APK_MIME_TYPE)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(appContext, Environment.DIRECTORY_DOWNLOADS, fileName)

        val downloadId = downloadManager.enqueue(request)
        withContext(Dispatchers.Main.immediate) { onProgress(0) }

        var lastProgress: Int? = -1
        while (true) {
            val snapshot = queryDownload(downloadManager, downloadId)
            when (snapshot.status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    verifyDownloadedApk(release, fileName)
                    launchInstaller(downloadManager, downloadId)
                    return
                }
                DownloadManager.STATUS_FAILED -> error("Download failed (code ${snapshot.reason})")
                DownloadManager.STATUS_PENDING,
                DownloadManager.STATUS_PAUSED,
                DownloadManager.STATUS_RUNNING -> {
                    if (snapshot.progress != lastProgress) {
                        lastProgress = snapshot.progress
                        withContext(Dispatchers.Main.immediate) { onProgress(snapshot.progress) }
                    }
                }
                else -> error("Download stopped unexpectedly")
            }
            delay(DOWNLOAD_POLL_MS)
        }
    }

    /** SHA-256 of the installed APK, cached per install time. */
    private fun installedApkDigest(lastUpdateTime: Long): String {
        val cachedAt = preferences.getLong(KEY_INSTALLED_DIGEST_AT, 0L)
        val cached = preferences.getString(KEY_INSTALLED_DIGEST, null)
        if (cached != null && cachedAt == lastUpdateTime) return cached
        val digest = runCatching { sha256Hex(File(appContext.applicationInfo.sourceDir)) }
            .getOrDefault("")
        if (digest.isNotBlank()) {
            preferences.edit()
                .putLong(KEY_INSTALLED_DIGEST_AT, lastUpdateTime)
                .putString(KEY_INSTALLED_DIGEST, digest)
                .apply()
        }
        return digest
    }

    private fun verifyDownloadedApk(release: AppRelease, fileName: String) {
        if (release.apkDigestSha256.isBlank()) return
        val dir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: error("Downloaded APK could not be verified")
        val file = File(dir, fileName)
        if (!file.isFile || sha256Hex(file) != release.apkDigestSha256) {
            runCatching { file.delete() }
            error("Downloaded APK failed SHA-256 verification")
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // --- Auto-check throttle + snooze (manual check always runs) ---

    fun shouldAutoCheck(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - preferences.getLong(KEY_LAST_AUTO_CHECK_MS, 0L) >= AUTO_CHECK_INTERVAL_MS

    fun markAutoChecked(nowMs: Long = System.currentTimeMillis()) {
        preferences.edit().putLong(KEY_LAST_AUTO_CHECK_MS, nowMs).apply()
    }

    fun snooze(release: AppRelease, nowMs: Long = System.currentTimeMillis()) {
        preferences.edit()
            .putLong(KEY_SNOOZED_UNTIL_MS, nowMs + SNOOZE_MS)
            .putString(KEY_SNOOZED_DIGEST, release.apkDigestSha256)
            .putLong(KEY_SNOOZED_ASSET_MS, release.apkUpdatedAtMs)
            .apply()
    }

    fun isSnoozed(release: AppRelease, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (nowMs >= preferences.getLong(KEY_SNOOZED_UNTIL_MS, 0L)) return false
        val digest = preferences.getString(KEY_SNOOZED_DIGEST, null)
        return if (!digest.isNullOrBlank() && release.apkDigestSha256.isNotBlank()) {
            digest == release.apkDigestSha256
        } else {
            preferences.getLong(KEY_SNOOZED_ASSET_MS, 0L) == release.apkUpdatedAtMs
        }
    }

    private fun launchInstaller(downloadManager: DownloadManager, downloadId: Long) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !appContext.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appContext.startActivity(settingsIntent) }
            error("Allow installs from TipsTopNetwork in Settings, then tap Install again")
        }
        val uri = downloadManager.getUriForDownloadedFile(downloadId)
            ?: error("The downloaded APK is no longer available")
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME_TYPE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        appContext.startActivity(intent)
    }

    private fun resolveInstalledApkVariant(): String {
        if (BuildConfig.TV_MODE) return APK_VARIANT_TV
        val apkPath = appContext.applicationInfo.sourceDir
        val packed = runCatching { abisPackedInApk(apkPath) }.getOrDefault(emptySet())
        if (packed.isNotEmpty()) {
            val variant = variantFromPackedAbis(packed, Build.SUPPORTED_ABIS, tvMode = false)
            preferences.edit().putString(KEY_INSTALLED_APK_VARIANT, variant).apply()
            return variant
        }
        return preferences.getString(KEY_INSTALLED_APK_VARIANT, null)
            ?: variantFromPackedAbis(emptySet(), Build.SUPPORTED_ABIS, tvMode = false)
    }

    private fun parseRelease(jsonText: String, installedVariant: String): AppRelease {
        val root = JSONObject(jsonText)
        val tagName = root.getString("tag_name")
        val version = extractVersion(tagName)
            ?: extractVersion(cleanJsonString(root.optString("name")))
            ?: extractVersion(cleanJsonString(root.optString("body")))
        val assets = root.getJSONArray("assets")
        val apkAssets = buildList {
            for (index in 0 until assets.length()) {
                val asset = assets.getJSONObject(index)
                val name = asset.optString("name")
                if (!name.endsWith(".apk", ignoreCase = true)) continue
                add(
                    ReleaseApkAsset(
                        name = name,
                        url = asset.getString("browser_download_url"),
                        updatedAtMs = parseGitHubTime(asset.optString("updated_at")),
                        sizeBytes = asset.optLong("size", 0L),
                        digestSha256 = cleanJsonString(asset.optString("digest"))
                            .removePrefix("sha256:").lowercase(),
                    ),
                )
            }
        }
        val apk = selectReleaseApk(apkAssets, installedVariant)
            ?: error("Release $tagName does not include a signed APK for $installedVariant")
        // No version in the `latest` release name: label it by build date
        // instead of showing the raw tag ("latest") as a version.
        val displayVersion = version ?: java.text.SimpleDateFormat(
            "yyyy-MM-dd", java.util.Locale.US,
        ).format(java.util.Date(apk.updatedAtMs))
        return AppRelease(
            version = displayVersion,
            tagName = tagName,
            title = cleanJsonString(root.optString("name"))
                .ifBlank { "TipsTopNetwork $displayVersion" },
            notes = cleanJsonString(root.optString("body")),
            apkName = apk.name,
            apkUrl = apk.url,
            releaseUrl = root.getString("html_url"),
            apkUpdatedAtMs = apk.updatedAtMs,
            apkSizeBytes = apk.sizeBytes,
            apkDigestSha256 = apk.digestSha256,
        )
    }

    private fun parseGitHubTime(raw: String): Long = runCatching {
        val format = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        format.timeZone = java.util.TimeZone.getTimeZone("UTC")
        format.parse(raw)?.time ?: 0L
    }.getOrDefault(0L)

    private data class DownloadSnapshot(val status: Int, val reason: Int, val progress: Int?)

    private fun queryDownload(downloadManager: DownloadManager, downloadId: Long): DownloadSnapshot {
        downloadManager.query(DownloadManager.Query().setFilterById(downloadId)).use { cursor ->
            check(cursor != null && cursor.moveToFirst()) { "Downloaded file is no longer available" }
            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            val received = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val progress = if (total > 0L) ((received * 100L) / total).toInt().coerceIn(0, 100) else null
            return DownloadSnapshot(status, reason, progress)
        }
    }

    companion object {
        // Upstream project (attribution / source link only — never used for
        // update checks): UAC SNI Spoofer by Floxu1, licensed AGPLv3.
        internal const val REPOSITORY_URL = "https://github.com/Floxu1/UAC-SNI-Spoofer-Android"
        internal const val RELEASES_URL = "$REPOSITORY_URL/releases"

        // Single update source: the repo the cloud build itself publishes
        // every Android build to, under the fixed `latest` tag (asset
        // app-arm64-v8a-debug.apk). The old tipstopnetwork-releases mirror
        // was updated by hand and lagged, so the app falsely reported
        // «به‌روز هستی». No fallback to it: a stale fallback is exactly
        // that bug; failures surface as an honest error instead.
        internal const val UPDATE_REPO = "armin7270/my.apps"
        internal const val UPDATE_CHECK_ENABLED = true
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/$UPDATE_REPO/releases/tags/latest"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val PREFERENCES_NAME = "app_update_state"
        private const val KEY_INSTALLED_APK_VARIANT = "installed_apk_variant"
        private const val KEY_INSTALLED_DIGEST = "installed_apk_sha256"
        private const val KEY_INSTALLED_DIGEST_AT = "installed_apk_sha256_at"
        private const val KEY_LAST_AUTO_CHECK_MS = "last_auto_check_ms"
        private const val KEY_SNOOZED_UNTIL_MS = "update_snoozed_until_ms"
        private const val KEY_SNOOZED_DIGEST = "update_snoozed_digest"
        private const val KEY_SNOOZED_ASSET_MS = "update_snoozed_asset_ms"
        private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
        private const val SNOOZE_MS = 24L * 60L * 60L * 1000L
        private const val ASSET_TIME_GRACE_MS = 60_000L
        private const val NETWORK_TIMEOUT_MS = 12_000
        private const val DOWNLOAD_POLL_MS = 450L

    }
}

internal fun isVersionNewer(candidate: String, current: String): Boolean {
    val candidateParts = versionParts(candidate)
    val currentParts = versionParts(current)
    if (candidateParts.isEmpty() || currentParts.isEmpty()) return false
    for (index in 0 until max(candidateParts.size, currentParts.size)) {
        val candidatePart = candidateParts.getOrElse(index) { 0 }
        val currentPart = currentParts.getOrElse(index) { 0 }
        if (candidatePart != currentPart) return candidatePart > currentPart
    }
    return false
}

private fun versionParts(raw: String): List<Int> =
    extractVersion(raw)?.split('.')?.mapNotNull(String::toIntOrNull).orEmpty()

private fun extractVersion(raw: String): String? =
    Regex("\\d+(?:\\.\\d+)+").find(raw)?.value

/** org.json renders JSON null as the literal string "null"; never show it. */
internal fun cleanJsonString(raw: String?): String =
    raw?.trim()?.takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()
