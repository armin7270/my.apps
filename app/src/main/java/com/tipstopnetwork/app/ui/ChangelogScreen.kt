package com.tipstopnetwork.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tipstopnetwork.app.BuildConfig
import com.tipstopnetwork.app.ui.theme.GlassSurface
import com.tipstopnetwork.app.ui.theme.UacColors
import com.tipstopnetwork.app.update.UpdateUiState
import com.tipstopnetwork.app.update.cleanJsonString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/**
 * Changelog tab (design spec §2 / §7-6): release notes loaded live from this
 * project's own GitHub Releases (`armin7270/my.apps` — the repo this app is
 * built from). When the feed cannot be read (offline, or the repo not being
 * publicly readable), the tab falls back to the bundled copy of the repo's
 * CHANGELOG.md (`assets/changelog.md`) and labels it as the offline copy.
 */
private const val RELEASES_API =
    "https://api.github.com/repos/armin7270/my.apps/releases?per_page=15"

private data class ChangelogEntry(
    val title: String,
    val date: String,
    val body: String,
)

private sealed interface ChangelogLoad {
    data object Loading : ChangelogLoad
    data class Ready(val entries: List<ChangelogEntry>, val live: Boolean) : ChangelogLoad
}

@Composable
internal fun ChangelogScreen(
    onMenuClick: () -> Unit,
    updateState: UpdateUiState,
    onCheckForUpdate: () -> Unit,
) {
    val context = LocalContext.current
    var load by remember { mutableStateOf<ChangelogLoad>(ChangelogLoad.Loading) }

    LaunchedEffect(Unit) {
        load = withContext(Dispatchers.IO) {
            runCatching { fetchReleaseEntries() }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { ChangelogLoad.Ready(it, live = true) }
                ?: ChangelogLoad.Ready(readBundledChangelog(context), live = false)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(UacColors.BackgroundTop, UacColors.BackgroundMiddle, UacColors.BackgroundBottom),
                ),
            )
            .padding(WindowInsets.safeDrawing.asPaddingValues()),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RemoteIconButton(
                    onClick = onMenuClick,
                    modifier = Modifier.openDrawerOnDpadLeft(onMenuClick),
                ) {
                    Icon(Icons.Rounded.Menu, "Open navigation menu", tint = UacColors.TextPrimary)
                }
            }
            Text(
                text = homeText("Changelog", "تغییرات"),
                color = UacColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = homeLocalizedFont(),
            )
            Text(
                text = homeText(
                    "Release notes from the project's GitHub Releases",
                    "یادداشت نسخه‌ها از ریلیزهای گیت‌هاب پروژه",
                ),
                color = UacColors.TextSecondary,
                fontSize = 12.sp,
                fontFamily = homeLocalizedFont(),
                modifier = Modifier.padding(top = 3.dp),
            )
            Spacer(Modifier.height(14.dp))
            CurrentVersionCard(updateState = updateState, onCheckForUpdate = onCheckForUpdate)
            Spacer(Modifier.height(12.dp))
            when (val current = load) {
                ChangelogLoad.Loading -> Text(
                    text = homeText("Loading release notes…", "در حال بارگذاری یادداشت نسخه‌ها…"),
                    color = UacColors.TextSecondary,
                    fontSize = 13.sp,
                    fontFamily = homeLocalizedFont(),
                )
                is ChangelogLoad.Ready -> {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(current.entries) { entry ->
                            GlassSurface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(20.dp),
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = entry.title,
                                            color = UacColors.TextPrimary,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (entry.date.isNotBlank()) {
                                            Text(
                                                text = entry.date,
                                                color = UacColors.TextSecondary,
                                                fontSize = 11.sp,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text = entry.body.ifBlank {
                                                homeText(
                                                    "No release notes for this build.",
                                                    "برای این بیلد یادداشتی ثبت نشده.",
                                                )
                                        },
                                        color = UacColors.TextSecondary,
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp,
                                        fontFamily = homeLocalizedFont(),
                                    )
                                }
                            }
                        }
                        item {
                            Text(
                                text = if (current.live) {
                                    homeText(
                                        "Source: GitHub Releases (live)",
                                        "منبع: ریلیزهای گیت‌هاب (زنده)",
                                    )
                                } else {
                                    homeText(
                                        "Source: changelog bundled with the app (offline copy)",
                                        "منبع: فایل تغییرات داخل اپ (نسخه آفلاین)",
                                    )
                                },
                                color = UacColors.TextSecondary.copy(alpha = 0.72f),
                                fontSize = 10.5.sp,
                                fontFamily = homeLocalizedFont(),
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            // Room for the floating bottom bar.
                            Spacer(Modifier.height(96.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CurrentVersionCard(
    updateState: UpdateUiState,
    onCheckForUpdate: () -> Unit,
) {
    val statusText = when (updateState) {
        UpdateUiState.Idle -> homeText("Not checked yet", "هنوز بررسی نشده")
        UpdateUiState.Checking -> homeText("Checking…", "در حال بررسی…")
        UpdateUiState.UpToDate -> homeText("You're up to date", "به‌روز هستی")
        is UpdateUiState.Available -> homeText(
            "Update available: ${updateState.release.version}",
            "نسخه جدید هست: ${updateState.release.version}",
        )
        is UpdateUiState.Downloading -> homeText("Downloading update…", "در حال دانلود نسخه جدید…")
        is UpdateUiState.Ready -> homeText("Update downloaded", "نسخه جدید دانلود شد")
        is UpdateUiState.Error -> updateState.message
    }
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = homeText("Current version", "نسخه فعلی"),
                    color = UacColors.TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = homeLocalizedFont(),
                )
                Text(
                    text = BuildConfig.VERSION_NAME,
                    color = UacColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = statusText,
                    color = UacColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontFamily = homeLocalizedFont(),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(UacColors.DisconnectedBlue)
                    .clickable { onCheckForUpdate() }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = homeText("Check", "بررسی"),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = homeLocalizedFont(),
                    )
                }
            }
        }
    }
}

private fun fetchReleaseEntries(): List<ChangelogEntry> {
    val connection = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 10_000
        requestMethod = "GET"
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("User-Agent", "TipsTopNetwork/${BuildConfig.VERSION_NAME}")
    }
    try {
        if (connection.responseCode != HttpURLConnection.HTTP_OK) {
            error("GitHub Releases returned HTTP ${connection.responseCode}")
        }
        val array = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val tag = cleanJsonString(item.optString("tag_name"))
                // Android builds only: windows-latest / companion-latest
                // releases of the same repo are not this app's changelog.
                if (tag != "latest") continue
                val name = cleanJsonString(item.optString("name")).ifBlank { tag }
                // The `latest` release was created long ago; the APK asset's
                // updated_at is the actual build date.
                val assets = item.optJSONArray("assets")
                var assetDate = ""
                if (assets != null) {
                    for (a in 0 until assets.length()) {
                        val asset = assets.getJSONObject(a)
                        if (cleanJsonString(asset.optString("name"))
                                .endsWith(".apk", ignoreCase = true)
                        ) {
                            assetDate = cleanJsonString(asset.optString("updated_at")).take(10)
                            break
                        }
                    }
                }
                val date = assetDate.ifBlank {
                    cleanJsonString(item.optString("published_at")).take(10)
                }
                val body = cleanJsonString(item.optString("body"))
                add(ChangelogEntry(title = name, date = date, body = body))
            }
        }
    } finally {
        connection.disconnect()
    }
}

/** Parses the bundled CHANGELOG.md: `## ` headings start a new entry. */
private fun readBundledChangelog(context: android.content.Context): List<ChangelogEntry> {
    val text = runCatching {
        context.assets.open("changelog.md").bufferedReader().use { it.readText() }
    }.getOrDefault("")
    val entries = mutableListOf<ChangelogEntry>()
    var title: String? = null
    val body = StringBuilder()
    fun flush() {
        val currentTitle = title ?: return
        entries += ChangelogEntry(title = currentTitle, date = "", body = body.toString().trim())
        body.clear()
    }
    text.lineSequence().forEach { line ->
        when {
            line.startsWith("## ") -> {
                flush()
                title = line.removePrefix("## ").trim()
            }
            line.startsWith("# ") -> Unit // document title, not an entry
            title != null -> body.appendLine(line)
        }
    }
    flush()
    return entries
}
