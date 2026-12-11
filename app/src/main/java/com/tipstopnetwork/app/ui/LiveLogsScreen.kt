package com.tipstopnetwork.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.IosShare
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.core.ConnectionStateStore
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeStore
import com.tipstopnetwork.app.logging.AppLogEntry
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogLevel
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.ui.theme.UacColors

private enum class LogTab { ALL, CORE, PROBLEMS }

private val CoreLogSources = setOf(
    LogSource.APP,
    LogSource.SERVICE,
    LogSource.ADAPTIVE,
    LogSource.XRAY,
    LogSource.PROXY,
    LogSource.TUN,
)

// UI-skill tokens (getters: palette flips with dark/light).
private val LogSurface: Color get() = UacColors.Surface
private val LogBorder: Color get() = UacColors.CardBorder
private val LogBlue: Color get() = UacColors.DisconnectedBlue

@Composable
internal fun LiveLogsScreen(onMenuClick: () -> Unit) {
    val context = LocalContext.current
    val logs by AppLogRepository.entries.collectAsStateWithLifecycle()
    val connectionState by ConnectionStateStore.state.collectAsStateWithLifecycle()
    val engineStore = remember(context) { EngineModeStore.get(context) }
    val engineMode by engineStore.mode.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    var autoScroll by remember { mutableStateOf(true) }
    var exportVisible by remember { mutableStateOf(false) }
    var selectedSource by remember { mutableStateOf<LogSource?>(null) }
    var selectedTab by remember { mutableStateOf(LogTab.ALL) }
    var query by remember { mutableStateOf("") }
    val copiedMessage = homeText("Activity copied to clipboard", "فعالیت در کلیپ‌بورد کپی شد")
    val visibleLogs = remember(logs, selectedSource, selectedTab, query) {
        val trimmedQuery = query.trim()
        logs.filter { entry ->
            (selectedSource == null || entry.source == selectedSource) &&
                when (selectedTab) {
                    LogTab.ALL -> true
                    LogTab.CORE -> entry.source in CoreLogSources
                    LogTab.PROBLEMS -> entry.level == LogLevel.WARNING || entry.level == LogLevel.ERROR
                } &&
                (trimmedQuery.isEmpty() ||
                    entry.message.contains(trimmedQuery, ignoreCase = true) ||
                    entry.source.label.contains(trimmedQuery, ignoreCase = true))
        }
    }
    val errorCount = remember(logs) { logs.count { it.level == LogLevel.ERROR } }
    val warningCount = remember(logs) { logs.count { it.level == LogLevel.WARNING } }

    LaunchedEffect(visibleLogs.lastOrNull()?.id, autoScroll) {
        if (autoScroll && visibleLogs.isNotEmpty()) {
            listState.animateScrollToItem(visibleLogs.lastIndex)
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
        WideSplitColumn(
            headerPadding = 18.dp,
            header = {
                Spacer(Modifier.height(8.dp))
                LogsHeader(onMenuClick = onMenuClick)
            },
        ) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = homeText("Activity", "فعالیت"),
                color = UacColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = homeLocalizedFont(),
            )
            Text(
                text = homeText("Live diagnostics & logs", "تشخیص و لاگ زنده"),
                color = UacColors.TextSecondary,
                fontSize = 12.sp,
                fontFamily = homeLocalizedFont(),
                modifier = Modifier.padding(top = 3.dp),
            )
            Spacer(Modifier.height(14.dp))
            LogStatCards(
                engineMode = engineMode,
                connectionState = connectionState,
                errorCount = errorCount,
                warningCount = warningCount,
                linesShown = visibleLogs.size,
            )
            Spacer(Modifier.height(10.dp))
            LogTabFilters(selectedTab = selectedTab, onSelect = { selectedTab = it })
            Spacer(Modifier.height(8.dp))
            LogSearchField(query = query, onQueryChange = { query = it })
            Spacer(Modifier.height(10.dp))
            LogSummaryBar(
                count = visibleLogs.size,
                autoScroll = autoScroll,
                onAutoScroll = { autoScroll = !autoScroll },
                onCopy = {
                    clipboard.setText(AnnotatedString(AppLogRepository.snapshotText()))
                    AppLogRepository.info(LogSource.APP, "Log snapshot copied")
                    Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
                },
                onClear = { AppLogRepository.clear() },
                onExport = { exportVisible = true },
            )
            Spacer(Modifier.height(10.dp))
            SourceFilters(selectedSource = selectedSource, onSelect = { selectedSource = it })
            Spacer(Modifier.height(10.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(LogSurface)
                    .border(1.dp, LogBorder, RoundedCornerShape(18.dp)),
            ) {
                if (visibleLogs.isEmpty()) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ListAlt,
                            contentDescription = null,
                            tint = UacColors.TextSecondary.copy(alpha = 0.55f),
                            modifier = Modifier.size(34.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("No log entries", color = UacColors.TextSecondary, fontSize = 13.sp)
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        items(visibleLogs, key = { it.id }) { entry -> LogRow(entry) }
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
            Text(
                text = "Memory buffer • newest ${logs.size}/2000 entries",
                color = UacColors.TextSecondary.copy(alpha = 0.72f),
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            // Room for the floating bottom bar.
            Spacer(Modifier.height(84.dp))
        }
    }
    if (exportVisible) {
        LogExportSheet(onDismiss = { exportVisible = false })
    }
}

@Composable
private fun LogsHeader(onMenuClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        RemoteIconButton(
            onClick = onMenuClick,
            modifier = Modifier.openDrawerOnDpadLeft(onMenuClick),
        ) {
            Icon(Icons.Rounded.Menu, "Open navigation menu", tint = UacColors.TextPrimary)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(UacColors.ConnectedGreen, CircleShape),
            )
            Spacer(Modifier.size(7.dp))
            Text("LIVE", color = UacColors.ConnectedGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun LogSummaryBar(
    count: Int,
    autoScroll: Boolean,
    onAutoScroll: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit,
    onExport: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(UacColors.Surface)
            .border(1.dp, LogBorder, RoundedCornerShape(16.dp))
            .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("EVENT STREAM", color = LogBlue, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text("$count entries", color = UacColors.TextSecondary, fontSize = 11.sp)
        }
        LogActionButton(
            icon = if (autoScroll) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            description = if (autoScroll) "Pause auto-scroll" else "Resume auto-scroll",
            active = autoScroll,
            onClick = onAutoScroll,
        )
        LogActionButton(Icons.Rounded.IosShare, "Export log file", onClick = onExport)
        LogActionButton(Icons.Rounded.ContentCopy, "Copy logs", onClick = onCopy)
        LogActionButton(Icons.Rounded.DeleteSweep, "Clear logs", onClick = onClear)
    }
}

@Composable
private fun LogActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    RemoteIconButton(onClick = onClick, modifier = Modifier.size(38.dp)) {
        Icon(
            icon,
            description,
            tint = if (active) LogBlue else UacColors.TextSecondary,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun SourceFilters(selectedSource: LogSource?, onSelect: (LogSource?) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LogFilterChip("ALL", selectedSource == null, { onSelect(null) }, Modifier.weight(1f))
        LogSource.entries.forEach { source ->
            LogFilterChip(source.label, selectedSource == source, { onSelect(source) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun LogFilterChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    androidx.compose.material3.Surface(
        onClick = onClick,
        modifier = modifier.height(30.dp),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) LogBlue.copy(alpha = 0.18f) else UacColors.Surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (selected) LogBlue.copy(alpha = 0.65f) else LogBorder,
        ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                label,
                color = if (selected) LogBlue else UacColors.TextSecondary,
                fontSize = 9.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LogRow(entry: AppLogEntry) {
    val levelColor = when (entry.level) {
        LogLevel.DEBUG -> UacColors.TextSecondary
        LogLevel.INFO -> UacColors.DisconnectedBlue
        LogLevel.SUCCESS -> UacColors.ConnectedGreen
        LogLevel.WARNING -> UacColors.ConnectingCyan
        LogLevel.ERROR -> UacColors.ErrorRed
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(UacColors.TextPrimary.copy(alpha = 0.03f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .size(5.dp)
                .background(levelColor, CircleShape),
        )
        Spacer(Modifier.size(7.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    entry.timestamp,
                    color = UacColors.TextSecondary.copy(alpha = 0.78f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                )
                Spacer(Modifier.size(7.dp))
                Text(
                    entry.source.label,
                    color = levelColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                entry.message,
                color = UacColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
                maxLines = 8,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun activityEngineName(mode: EngineMode): String = when {
    mode.isPow -> "TIP PoW"
    mode.isDirect -> "TIP Direct"
    mode.isXray -> "Xray"
    mode.isGeph -> "Geph"
    mode.isPanel -> "TIP Panel"
    mode.isSsh -> "TIP SSH"
    mode.isTor -> "Tor + WebTunnel"
    else -> mode.id
}

@Composable
private fun activityStateLabel(state: ConnectionState): String = when (state) {
    ConnectionState.CONNECTED -> homeText("Connected", "متصل")
    ConnectionState.CONNECTING -> homeText("Connecting", "در حال اتصال")
    ConnectionState.DISCONNECTING -> homeText("Disconnecting", "در حال قطع")
    ConnectionState.ERROR -> homeText("Error", "خطا")
    ConnectionState.DISCONNECTED -> homeText("Disconnected", "قطع")
}

@Composable
private fun LogStatCards(
    engineMode: EngineMode,
    connectionState: ConnectionState,
    errorCount: Int,
    warningCount: Int,
    linesShown: Int,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LogStatCard(
                label = homeText("ENGINE", "موتور"),
                value = activityEngineName(engineMode),
                detail = activityStateLabel(connectionState),
                modifier = Modifier.weight(1f),
            )
            LogStatCard(
                label = homeText("LINES SHOWN", "خطوط نمایش"),
                value = linesShown.toString(),
                detail = homeText("after filters", "بعد از فیلترها"),
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LogStatCard(
                label = homeText("ERRORS", "خطاها"),
                value = errorCount.toString(),
                detail = homeText("in buffer", "در بافر"),
                valueColor = if (errorCount > 0) UacColors.ErrorRed else UacColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            LogStatCard(
                label = homeText("WARNINGS", "هشدارها"),
                value = warningCount.toString(),
                detail = homeText("in buffer", "در بافر"),
                valueColor = if (warningCount > 0) UacColors.ConnectingCyan else UacColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LogStatCard(
    label: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
    valueColor: Color = UacColors.TextPrimary,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(UacColors.Surface)
            .border(1.dp, LogBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(label, color = LogBlue, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(
            value,
            color = valueColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )
        Text(
            detail,
            color = UacColors.TextSecondary,
            fontSize = 10.sp,
            fontFamily = homeLocalizedFont(),
            maxLines = 1,
        )
    }
}

@Composable
private fun LogTabFilters(selectedTab: LogTab, onSelect: (LogTab) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LogFilterChip(homeText("ALL", "همه"), selectedTab == LogTab.ALL, { onSelect(LogTab.ALL) }, Modifier.weight(1f))
        LogFilterChip(homeText("CORE", "هسته"), selectedTab == LogTab.CORE, { onSelect(LogTab.CORE) }, Modifier.weight(1f))
        LogFilterChip(homeText("PROBLEMS", "مشکلات"), selectedTab == LogTab.PROBLEMS, { onSelect(LogTab.PROBLEMS) }, Modifier.weight(1f))
    }
}

@Composable
private fun LogSearchField(query: String, onQueryChange: (String) -> Unit) {
    val placeholder = homeText(
        "Filter logs (e.g. xray, error, ping)…",
        "فیلتر لاگ (مثلاً xray، error، ping)…",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(UacColors.Surface)
            .border(1.dp, LogBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Search,
            contentDescription = null,
            tint = UacColors.TextSecondary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.size(8.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = TextStyle(
                color = UacColors.TextPrimary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
            ),
            cursorBrush = SolidColor(LogBlue),
            modifier = Modifier.weight(1f),
            decorationBox = { innerTextField ->
                Box {
                    if (query.isEmpty()) {
                        Text(
                            placeholder,
                            color = UacColors.TextSecondary.copy(alpha = 0.6f),
                            fontSize = 12.sp,
                            fontFamily = homeLocalizedFont(),
                            maxLines = 1,
                        )
                    }
                    innerTextField()
                }
            },
        )
    }
}
