package com.tipstopnetwork.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.tipstopnetwork.desktop.engine.XrayConfigFactory
import com.tipstopnetwork.desktop.engine.XrayRunner
import com.tipstopnetwork.desktop.model.DesktopEngine
import com.tipstopnetwork.desktop.model.EngineSupport
import com.tipstopnetwork.desktop.proxy.SystemProxy
import com.tipstopnetwork.desktop.settings.AppSettings
import com.tipstopnetwork.desktop.theme.BrandColors
import com.tipstopnetwork.desktop.theme.TipsTopTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ConnState { STOPPED, CONNECTING, RUNNING, ERROR }

/**
 * Owns the live connection so the window-close handler and the JVM shutdown
 * hook can always tear it down (stop xray + restore the system proxy).
 */
private class ConnectionController(val settings: AppSettings) {
    val xray = XrayRunner(settings.dataDir)

    @Volatile
    var running: Boolean = false

    fun disconnect() {
        if (!running) return
        running = false
        SystemProxy.restore(settings)
        xray.stop()
    }
}

fun main() {
    val settings = AppSettings().apply { load() }
    val controller = ConnectionController(settings)
    // Safety net: if the process dies unexpectedly, never leave the user's
    // system proxy pointing at a dead local SOCKS port.
    Runtime.getRuntime().addShutdownHook(Thread { controller.disconnect() })

    application {
        // ONE central theme state — flipping it recomposes everything.
        // (The Android dark/light bug cannot happen here by construction.)
        var darkTheme by remember { mutableStateOf(settings.darkTheme) }
        Window(
            onCloseRequest = {
                controller.disconnect()
                exitApplication()
            },
            title = "TipsTopNetwork",
        ) {
            TipsTopTheme(darkTheme = darkTheme) {
                HomeScreen(
                    settings = settings,
                    controller = controller,
                    darkTheme = darkTheme,
                    onToggleTheme = {
                        darkTheme = !darkTheme
                        settings.darkTheme = darkTheme
                        settings.save()
                    },
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(
    settings: AppSettings,
    controller: ConnectionController,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(DesktopEngine.byId(settings.selectedEngineId)) }
    var configInput by remember { mutableStateOf(settings.configInput) }
    var connState by remember { mutableStateOf(ConnState.STOPPED) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var elapsedSeconds by remember { mutableStateOf(0) }
    val xrayFound = remember { controller.xray.xrayExe() != null }

    LaunchedEffect(connState) {
        if (connState == ConnState.RUNNING) {
            elapsedSeconds = 0
            while (true) {
                delay(1000)
                elapsedSeconds++
            }
        }
    }

    fun connect() {
        if (!selected.connectable) {
            statusMessage = when (selected.support) {
                EngineSupport.COMING_SOON -> "${selected.displayName} arrives in v1.1 — Xray works today."
                EngineSupport.ANDROID_ONLY -> "${selected.displayName} is Android only."
                EngineSupport.READY -> null
            }
            return
        }
        connState = ConnState.CONNECTING
        statusMessage = "Starting ${selected.displayName}…"
        scope.launch(Dispatchers.IO) {
            val error = controller.xray.start(configInput)
            if (error != null) {
                connState = ConnState.ERROR
                statusMessage = error
            } else {
                SystemProxy.enable(settings, XrayConfigFactory.SOCKS_ADDRESS)
                controller.running = true
                connState = ConnState.RUNNING
                statusMessage = "System proxy → ${XrayConfigFactory.SOCKS_ADDRESS}"
            }
        }
    }

    fun disconnect() {
        scope.launch(Dispatchers.IO) { controller.disconnect() }
        connState = ConnState.STOPPED
        statusMessage = "Disconnected. System proxy restored."
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "TIPSTOPNETWORK",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = BrandColors.Blue,
                )
                IconButton(onClick = onToggleTheme) {
                    Icon(
                        imageVector = Icons.Filled.Brightness6,
                        contentDescription = "Toggle dark / light theme",
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Text(
                text = when (connState) {
                    ConnState.RUNNING -> "Connected — ${selected.displayName}"
                    ConnState.CONNECTING -> "Connecting…"
                    ConnState.ERROR -> "Connection failed"
                    ConnState.STOPPED -> "Disconnected"
                },
                color = when (connState) {
                    ConnState.RUNNING -> BrandColors.Success
                    ConnState.ERROR -> BrandColors.Error
                    else -> MaterialTheme.colorScheme.onBackground
                },
                fontSize = 15.sp,
            )
            Text(
                text = if (connState == ConnState.RUNNING) formatElapsed(elapsedSeconds) else "--:--:--",
                fontSize = 13.sp,
                color = BrandColors.TextMuted,
            )

            Spacer(Modifier.height(16.dp))

            GlassConnectButton(
                active = connState == ConnState.RUNNING,
                busy = connState == ConnState.CONNECTING,
                onClick = { if (connState == ConnState.RUNNING) disconnect() else connect() },
            )

            statusMessage?.let {
                Spacer(Modifier.height(10.dp))
                Text(text = it, fontSize = 12.sp, color = BrandColors.TextMuted)
            }
            if (selected == DesktopEngine.XRAY && !xrayFound) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "xray.exe not found yet — the installer bundles it; for dev runs drop it into an engines/ folder.",
                    fontSize = 12.sp,
                    color = BrandColors.Error,
                )
            }

            Spacer(Modifier.height(20.dp))

            OutlinedTextField(
                value = configInput,
                onValueChange = {
                    configInput = it
                    settings.configInput = it
                    settings.save()
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Config — paste a vless:// / vmess:// / trojan:// link or full JSON") },
                minLines = 3,
                maxLines = 5,
                enabled = connState != ConnState.RUNNING && connState != ConnState.CONNECTING,
            )

            Spacer(Modifier.height(16.dp))

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(DesktopEngine.entries) { engine ->
                    EngineRow(
                        engine = engine,
                        selected = engine == selected,
                        onClick = {
                            selected = engine
                            settings.selectedEngineId = engine.id
                            settings.save()
                        },
                    )
                }
            }
        }
    }
}

private fun formatElapsed(totalSeconds: Int): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return "%02d:%02d:%02d".format(h, m, s)
}

@Composable
private fun GlassConnectButton(active: Boolean, busy: Boolean, onClick: () -> Unit) {
    val ring = Brush.linearGradient(listOf(BrandColors.Blue, BrandColors.Cyan))
    Box(
        modifier = Modifier
            .size(148.dp)
            .clip(CircleShape)
            .background(BrandColors.GlassFill)
            .border(width = 2.dp, brush = ring, shape = CircleShape)
            .clickable(enabled = !busy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.PowerSettingsNew,
            contentDescription = if (active) "Disconnect" else "Connect",
            modifier = Modifier.size(56.dp),
            tint = if (active) BrandColors.Success else BrandColors.Blue,
        )
    }
}

@Composable
private fun EngineRow(engine: DesktopEngine, selected: Boolean, onClick: () -> Unit) {
    val borderColor = if (selected) BrandColors.Blue else BrandColors.Blue.copy(alpha = 0.25f)
    val badge = when (engine.support) {
        EngineSupport.READY -> null
        EngineSupport.COMING_SOON -> "v1.1"
        EngineSupport.ANDROID_ONLY -> "Android only"
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(enabled = engine.availableOnWindows, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = engine.displayName,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface.copy(
                        alpha = if (engine.availableOnWindows) 1f else 0.45f,
                    ),
                )
                Text(
                    text = engine.subtitle,
                    fontSize = 12.sp,
                    color = BrandColors.TextMuted,
                )
            }
            if (badge != null) {
                Text(text = badge, fontSize = 11.sp, color = BrandColors.TextMuted)
            } else if (selected) {
                Text(text = "●", color = BrandColors.Blue, fontSize = 14.sp)
            }
        }
    }
}
