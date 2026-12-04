package com.tipstopnetwork.app.update

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import com.tipstopnetwork.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max

internal data class AppRelease(
    val version: String,
    val tagName: String,
    val title: String,
    val notes: String,
    val apkName: String,
    val apkUrl: String,
    val releaseUrl: String,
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
        // TipsTopNetwork: update checks stay OFF until Armin's own release
        // repository exists (see UPDATE_REPO below). While disabled this
        // performs no network request at all and reports "current".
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
            if (isVersionNewer(release.version, BuildConfig.VERSION_NAME)) {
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
                DownloadManager.STATUS_SUCCESSFUL -> return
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
            ?: extractVersion(root.optString("name"))
            ?: error("The latest release has no readable version")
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
                    ),
                )
            }
        }
        val apk = selectReleaseApk(apkAssets, installedVariant)
            ?: error("Release $tagName does not include a signed APK for $installedVariant")
        return AppRelease(
            version = version,
            tagName = tagName,
            title = root.optString("name").ifBlank { "TipsTopNetwork $version" },
            notes = root.optString("body"),
            apkName = apk.name,
            apkUrl = apk.url,
            releaseUrl = root.getString("html_url"),
        )
    }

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

        // TipsTopNetwork release repository (placeholder). Create this repo
        // under Armin's own GitHub account, publish releases there, and only
        // then set UPDATE_CHECK_ENABLED = true.
        internal const val UPDATE_REPO = "TipsTopNetwork/TipsTopNetwork"
        internal const val UPDATE_CHECK_ENABLED = false
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/$UPDATE_REPO/releases/latest"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val PREFERENCES_NAME = "app_update_state"
        private const val KEY_INSTALLED_APK_VARIANT = "installed_apk_variant"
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
