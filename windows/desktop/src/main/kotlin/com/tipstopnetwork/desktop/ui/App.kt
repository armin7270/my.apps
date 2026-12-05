package com.tipstopnetwork.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.tipstopnetwork.desktop.core.SystemProxy
import com.tipstopnetwork.desktop.core.TunFrontend
import com.tipstopnetwork.desktop.engines.EngineSession
import com.tipstopnetwork.desktop.engines.controllerFor
import com.tipstopnetwork.desktop.model.ConnectionStatus
import com.tipstopnetwork.desktop.model.DesktopEngine
import com.tipstopnetwork.desktop.store.AppStore
import com.tipstopnetwork.desktop.theme.BrandColors

enum class Page(val title: String) {
    HOME("Home"),
    CONFIGS("Configs"),
    WIREGUARD("WireGuard"),
    GEPH("Geph"),
    FOXY("Firefox VPN"),
    TOR("Tor"),
    TOOLS("Tools"),
    SETTINGS("Settings"),
}

/** Global connection state (single connection at a time, like Android). */
object ConnectionManager {
    var status by mutableStateOf(ConnectionStatus.DISCONNECTED)
    var message by mutableStateOf("")
    var session: EngineSession? = null
        private set
    var startedAtMs: Long = 0L
        private set

    suspend fun connect(engine: DesktopEngine) {
        disconnect()
        status = ConnectionStatus.CONNECTING
        message = "Starting ${engine.displayName}…"
        val controller = controllerFor(engine)
        // Live stage text ("Tor bootstrap 45%…", "Verifying traffic…")
        // while CONNECTING; CONNECTED is set only after the controller
        // returns, which now happens solely after end-to-end verification.
        controller.stageListener = { text ->
            if (status == ConnectionStatus.CONNECTING) message = text
        }
        try {
            val s = controller.connect()
            session = s
            val tun = AppStore.state.tunMode
            if (tun) {
                // TUN mode replaces the system proxy: sing-box captures
                // all traffic into the engine's verified SOCKS. A TUN
                // failure fails the whole connect (outer catch tears the
                // session down) — never a silent fallback.
                val bypass = AppStore.state.bypassProcesses
                    .split('\n', ',', ';').map { it.trim() }.filter { it.isNotEmpty() }
                withContext(Dispatchers.IO) { TunFrontend.start(s.socksPort, bypass) }
            } else {
                withContext(Dispatchers.IO) { SystemProxy.set(s.socksPort) }
            }
            // The elapsed timer starts at the verified connection — the
            // controller returned only after real traffic passed through.
            startedAtMs = System.currentTimeMillis()
            status = ConnectionStatus.CONNECTED
            message = if (tun) {
                "Connected via ${engine.displayName} — TUN mode (all traffic via 127.0.0.1:${s.socksPort})"
            } else {
                "Connected via ${engine.displayName} — system proxy 127.0.0.1:${s.socksPort}"
            }
        } catch (e: Exception) {
            // A failed connect must leave nothing behind: no half-started
            // session and never a system proxy pointing at a dead port.
            // (Controllers stop their own processes; the proxy is only set
            // after success above, and clear() is a no-op if never set.)
            session?.stop()
            session = null
            runCatching { TunFrontend.stop() }
            runCatching { SystemProxy.clear() }
            status = ConnectionStatus.ERROR
            message = e.message ?: "Connection failed"
        }
    }

    fun disconnect() {
        session?.stop()
        session = null
        runCatching { TunFrontend.stop() }
        // clear() restores the pre-connect proxy values and is a no-op
        // when no proxy was ever set — safe to call from every state, so
        // no failure path can strand the system proxy on a dead port.
        runCatching { SystemProxy.clear() }
        if (status != ConnectionStatus.ERROR) status = ConnectionStatus.DISCONNECTED
        if (status == ConnectionStatus.DISCONNECTED) message = ""
    }

    fun shutdown() {
        session?.stop()
        runCatching { TunFrontend.stop() }
        runCatching { SystemProxy.clear() }
    }
}

@Composable
fun App(darkTheme: Boolean, onToggleTheme: () -> Unit) {
    var page by remember { mutableStateOf(Page.HOME) }
    val scope = rememberCoroutineScope()
    val engine = DesktopEngine.fromId(AppStore.state.engineId)

    // Safety net: never leave the system proxy pointing at a dead port.
    LaunchedEffect(Unit) {
        Runtime.getRuntime().addShutdownHook(Thread { ConnectionManager.shutdown() })
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Row(Modifier.fillMaxSize()) {
            // ── Side navigation (desktop counterpart of Android's drawer) ──
            Column(
                modifier = Modifier.width(208.dp).fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(vertical = 16.dp, horizontal = 10.dp),
            ) {
                Text(
                    "TIPSTOPNETWORK",
                    fontSize = 16.sp, fontWeight = FontWeight.Bold,
                    color = BrandColors.Blue,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
                Text(
                    engine.displayName,
                    fontSize = 11.sp, color = BrandColors.TextMuted,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
                Spacer(Modifier.height(14.dp))
                Page.entries.forEach { p ->
                    val selected = page == p
                    Box(
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) BrandColors.Blue.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface)
                            .clickable { page = p }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Text(
                            p.title, fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            color = if (selected) BrandColors.Blue else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                }
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onToggleTheme) {
                        Icon(Icons.Filled.Brightness6, contentDescription = "Toggle theme")
                    }
                    Text(if (darkTheme) "Dark" else "Light", fontSize = 12.sp, color = BrandColors.TextMuted)
                }
                Text(
                    "v2.0 — all 7 engines",
                    fontSize = 10.sp, color = BrandColors.TextMuted,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }

            // ── Page body ──
            Box(Modifier.fillMaxSize().padding(20.dp)) {
                when (page) {
                    Page.HOME -> HomePage(
                        onConnectToggle = { eng ->
                            scope.launch {
                                if (ConnectionManager.status == ConnectionStatus.CONNECTED ||
                                    ConnectionManager.status == ConnectionStatus.CONNECTING
                                ) {
                                    ConnectionManager.disconnect()
                                    ConnectionManager.status = ConnectionStatus.DISCONNECTED
                                    ConnectionManager.message = ""
                                } else {
                                    ConnectionManager.connect(eng)
                                }
                            }
                        },
                    )
                    Page.CONFIGS -> ConfigsPage()
                    Page.WIREGUARD -> WireGuardPage()
                    Page.GEPH -> GephPage()
                    Page.FOXY -> FoxyPage()
                    Page.TOR -> TorPage()
                    Page.TOOLS -> ToolsPage()
                    Page.SETTINGS -> SettingsPage(
                        darkTheme = darkTheme,
                        onToggleTheme = onToggleTheme,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomePage(onConnectToggle: (DesktopEngine) -> Unit) {
    var selected by remember { mutableStateOf(DesktopEngine.fromId(AppStore.state.engineId)) }
    var powMode by remember { mutableStateOf(AppStore.state.powExitMode) }
    val status = ConnectionManager.status
    var elapsed by remember { mutableStateOf("--:--:--") }

    LaunchedEffect(status) {
        while (ConnectionManager.status == ConnectionStatus.CONNECTED) {
            val secs = (System.currentTimeMillis() - ConnectionManager.startedAtMs) / 1000
            elapsed = "%02d:%02d:%02d".format(secs / 3600, (secs % 3600) / 60, secs % 60)
            delay(500)
        }
        if (ConnectionManager.status != ConnectionStatus.CONNECTED) elapsed = "--:--:--"
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = when (status) {
                ConnectionStatus.CONNECTED -> "Connected"
                ConnectionStatus.CONNECTING -> "Connecting…"
                ConnectionStatus.ERROR -> "Connection failed"
                ConnectionStatus.DISCONNECTED -> "Disconnected"
            },
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            color = when (status) {
                ConnectionStatus.CONNECTED -> BrandColors.Success
                ConnectionStatus.ERROR -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onBackground
            },
        )
        Text(elapsed, fontSize = 13.sp, color = BrandColors.TextMuted)
        Spacer(Modifier.height(18.dp))

        GlassConnectButton(
            connected = status == ConnectionStatus.CONNECTED,
            connecting = status == ConnectionStatus.CONNECTING,
            accent = selected.accent,
            onClick = { onConnectToggle(selected) },
        )
        Spacer(Modifier.height(10.dp))
        if (ConnectionManager.message.isNotEmpty()) {
            Text(
                ConnectionManager.message,
                fontSize = 12.sp,
                color = if (status == ConnectionStatus.ERROR) MaterialTheme.colorScheme.error else BrandColors.TextMuted,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            )
            Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(12.dp))
        // Engine rail — every engine with its own name, icon tint and subtitle (Android parity).
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            DesktopEngine.entries.forEach { engine ->
                EngineRow(
                    engine = engine,
                    selected = engine == selected,
                    enabled = status == ConnectionStatus.DISCONNECTED || status == ConnectionStatus.ERROR,
                    onClick = {
                        selected = engine
                        AppStore.update { it.copy(engineId = engine.id) }
                    },
                )
            }
        }
        // Contextual cards (Android parity): PoW exit mode + Direct note.
        when (selected) {
            DesktopEngine.UAC_POW -> {
                Spacer(Modifier.height(12.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("PoW exit mode", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(
                            "WARP = Cloudflare WARP exit. Chain/Psiphon run the bundled Psiphon core (uac-psiphon) over — or without — the WARP hop.",
                            fontSize = 11.sp, color = BrandColors.TextMuted,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("warp" to "WARP", "chain" to "Psiphon + WARP", "psiphon" to "Psiphon").forEach { (id, label) ->
                                FilterChip(
                                    selected = powMode == id,
                                    onClick = {
                                        powMode = id
                                        AppStore.update { it.copy(powExitMode = id) }
                                    },
                                    label = { Text(label, fontSize = 11.sp) },
                                )
                            }
                        }
                    }
                }
            }
            DesktopEngine.UAC_DIRECT -> {
                Spacer(Modifier.height(12.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        "UAC Direct needs no server or config: it fragments the ClientHello (Xray finalmask, " +
                            "plus ByeDPI masks when bundled) so domestic DPI cannot classify the connection.",
                        fontSize = 11.sp, color = BrandColors.TextMuted,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            else -> Unit
        }
        if (ConnectionManager.session != null && status == ConnectionStatus.CONNECTED) {
            Spacer(Modifier.height(14.dp))
            val tail = ConnectionManager.session!!.logTail()
            if (tail.isNotBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        tail.takeLast(900),
                        fontSize = 10.sp, color = BrandColors.TextMuted,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassConnectButton(connected: Boolean, connecting: Boolean, accent: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    val ring = Brush.linearGradient(listOf(accent, BrandColors.Cyan))
    Box(
        modifier = Modifier.size(148.dp).clip(CircleShape)
            .background(BrandColors.GlassFill)
            .border(width = 2.dp, brush = ring, shape = CircleShape)
            .clickable(enabled = !connecting, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.PowerSettingsNew,
            contentDescription = if (connected) "Disconnect" else "Connect",
            modifier = Modifier.size(56.dp),
            tint = if (connected) BrandColors.Success else accent,
        )
    }
}

@Composable
private fun EngineRow(engine: DesktopEngine, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val borderColor = if (selected) engine.accent else engine.accent.copy(alpha = 0.22f)
    Card(
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(engine.accent))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    engine.displayName,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(engine.subtitle, fontSize = 11.sp, color = BrandColors.TextMuted)
            }
            Text("core: ${engine.coreBinary}", fontSize = 10.sp, color = BrandColors.TextMuted)
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Text("●", color = engine.accent, fontSize = 14.sp)
            }
        }
    }
}
