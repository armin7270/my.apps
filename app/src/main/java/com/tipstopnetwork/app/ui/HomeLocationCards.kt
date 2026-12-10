package com.tipstopnetwork.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.direct.DirectStatusStore
import com.tipstopnetwork.app.engine.pow.PowEngineStore
import com.tipstopnetwork.app.engine.pow.PowLiveExit
import com.tipstopnetwork.app.engine.tor.TorEngineStore
import com.tipstopnetwork.app.profiles.CountryMetadata
import com.tipstopnetwork.app.profiles.ProxyProfile
import com.tipstopnetwork.app.ui.theme.AppTheme
import com.tipstopnetwork.app.ui.theme.GlassSurface
import com.tipstopnetwork.app.ui.theme.TelemetryMonoFamily
import com.tipstopnetwork.app.ui.theme.UacColors
import com.tipstopnetwork.app.ui.theme.UacThemeState
import com.tipstopnetwork.app.vpn.ExitIpInfo
import com.tipstopnetwork.app.vpn.ExitIpInfoRepository
import com.tipstopnetwork.app.vpn.ExitIpInfoState
import com.tipstopnetwork.app.vpn.LivePing
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.tan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P0 home dashboard (Aurora redesign): "My Location" map card, latency card
 * and session/gateway cards, shown under the connect orb on the home screen.
 *
 * Real-traffic rule: exit IP / city / coordinates are displayed ONLY while
 * [ConnectionState.CONNECTED] — a state the app reaches solely after a real
 * request has passed through the tunnel — and the session timer starts at
 * the moment that state is first observed here.
 *
 * Map: OpenStreetMap raster tiles fetched directly (no API key, no JS tile
 * library). When tiles or coordinates are unavailable the card degrades to a
 * stylised Aurora gradient grid, so it never blocks the home screen offline.
 */

/** Orbital Glass renders telemetry (timer, exit IP, ping) in Reddit Mono. */
@Composable
private fun telemetryFont(): FontFamily? =
    if (UacThemeState.theme == AppTheme.ORBITAL) TelemetryMonoFamily else null

private fun engineDisplayName(mode: EngineMode): String = when {
    mode.isPow -> "TIP PoW"
    mode.isDirect -> "TIP Direct"
    mode.isFalcon -> "TIP Falcon"
    mode.isXray -> "Xray"
    mode.isWireGuard -> "WireGuard"
    mode.isGeph -> "Geph"
    mode.isFoxy -> "Foxy"
    mode.isTor -> "Tor + WebTunnel"
    else -> "Auto"
}

@Composable
internal fun HomeLocationDashboard(
    state: ConnectionState,
    profile: ProxyProfile,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val engineMode = rememberDisplayedEngineMode()
    val torStore = remember(context) { TorEngineStore.get(context) }
    val torSettings by torStore.settings.collectAsStateWithLifecycle()
    val powStore = remember(context) { PowEngineStore.get(context) }
    val powSettings by powStore.settings.collectAsStateWithLifecycle()
    val exitRepository = remember(context) { ExitIpInfoRepository.get(context) }
    val rawExitState by exitRepository.state.collectAsStateWithLifecycle()
    val powWarpOnly by PowLiveExit.warpOnlyState.collectAsStateWithLifecycle()
    val directStatus by DirectStatusStore.status.collectAsStateWithLifecycle()
    val lookupId = ExitIpInfoRepository.lookupId(
        profile.id,
        torEngine = engineMode.isTor,
        exitCountryCode = when {
            engineMode.isTor -> torSettings.exitCountryCode
            engineMode.isPow && powWarpOnly -> ""
            engineMode.isPow -> powSettings.exitCountryCode
            else -> ""
        },
        powEngine = engineMode.isPow,
        powWarpOnly = engineMode.isPow && powWarpOnly,
        directModeKey = directStatus.exitLookupKey.takeIf { engineMode.isDirect },
    )
    val exitState = if (rawExitState.profileId == lookupId) {
        rawExitState
    } else {
        ExitIpInfoState(profileId = lookupId, isLoading = state == ConnectionState.CONNECTED)
    }
    // Exit details are only ever shown for a live, verified connection.
    val info = if (state == ConnectionState.CONNECTED) exitState.info else null

    LaunchedEffect(state, lookupId) {
        if (state == ConnectionState.CONNECTED) {
            exitRepository.refresh(profile.id)
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MyLocationCard(
            state = state,
            info = info,
            loading = exitState.isLoading,
            engineName = engineDisplayName(engineMode),
            onRefresh = {
                if (state == ConnectionState.CONNECTED) {
                    exitRepository.refresh(profile.id, force = true)
                }
            },
        )
        LatencyCard(state = state, engineName = engineDisplayName(engineMode))
        SessionGatewayRow(state = state, info = info)
    }
}

@Composable
private fun CardHeaderIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(UacColors.GlassFill),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
    }
}

@Composable
private fun StatusPill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun MyLocationCard(
    state: ConnectionState,
    info: ExitIpInfo?,
    loading: Boolean,
    engineName: String,
    onRefresh: suspend () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val font = homeLocalizedFont()
    val connected = state == ConnectionState.CONNECTED
    val country = remember(info) {
        info?.let { CountryMetadata.resolve(it.countryCode, it.country) }
    }
    val copiedText = homeText("Exit IP copied", "IP خروجی کپی شد")
    GlassSurface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CardHeaderIcon(Icons.Outlined.Public, UacColors.NeonCyan)
                Spacer(Modifier.width(10.dp))
                Text(
                    homeText("My Location", "لوکیشن من"),
                    color = UacColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = font,
                )
                Spacer(Modifier.weight(1f))
                if (connected) {
                    IconButton(
                        onClick = { scope.launch { onRefresh() } },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = UacColors.TextSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                }
                when {
                    connected && info != null -> StatusPill(
                        homeText("Protected", "محافظت‌شده"),
                        UacColors.ConnectedGreen,
                    )
                    state == ConnectionState.CONNECTING -> StatusPill(
                        homeText("Connecting", "در حال اتصال"),
                        UacColors.ConnectingCyan,
                    )
                    else -> StatusPill(
                        homeText("Not Connected", "وصل نیست"),
                        UacColors.TextSecondary,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(172.dp)
                    .clip(RoundedCornerShape(20.dp)),
            ) {
                val hasCoords = info != null && (info.latitude != 0.0 || info.longitude != 0.0)
                if (hasCoords) {
                    OsmTileMap(
                        lat = info.latitude,
                        lon = info.longitude,
                        modifier = Modifier.fillMaxSize(),
                    )
                    // Pin with halo rings, centred on the exit point.
                    Box(modifier = Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .size(54.dp)
                                .border(1.5.dp, UacColors.NeonCyan.copy(alpha = 0.45f), CircleShape),
                        )
                        Box(
                            Modifier
                                .size(30.dp)
                                .border(2.dp, UacColors.ConnectedGreen.copy(alpha = 0.85f), CircleShape),
                        )
                        Box(
                            Modifier
                                .size(10.dp)
                                .background(UacColors.ConnectedGreen, CircleShape),
                        )
                    }
                    if (country != null) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFF04091A).copy(alpha = 0.78f))
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CountryFlagIcon(country, size = 16.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                country.countryName,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF04091A).copy(alpha = 0.78f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            homeLtr(
                                String.format(
                                    Locale.US,
                                    "%.4f° , %.4f°",
                                    info.latitude,
                                    info.longitude,
                                ),
                            ),
                            color = UacColors.ConnectedGreen,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                } else {
                    FallbackMapCanvas(modifier = Modifier.fillMaxSize())
                    if (!connected) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFF04091A).copy(alpha = 0.8f))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                homeText(
                                    "Connect to pin your live location",
                                    "برای دیدن لوکیشن زنده، وصل شو",
                                ),
                                color = UacColors.TextPrimary,
                                fontSize = 12.sp,
                                fontFamily = font,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            if (info != null && country != null) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CountryFlagIcon(country, size = 38.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            listOf(info.city, country.countryName)
                                .filter { it.isNotBlank() }
                                .joinToString(", "),
                            color = UacColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Text(
                            homeText("Active via $engineName", "فعال از طریق $engineName"),
                            color = UacColors.TextSecondary,
                            fontSize = 12.sp,
                            fontFamily = font,
                            maxLines = 1,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(UacColors.GlassFill)
                            .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            homeLtr(info.ipAddress),
                            color = UacColors.NeonCyan,
                            fontSize = 12.sp,
                            maxLines = 1,
                            fontFamily = telemetryFont(),
                        )
                        IconButton(
                            onClick = {
                                context.getSystemService(ClipboardManager::class.java)
                                    ?.setPrimaryClip(ClipData.newPlainText("exit ip", info.ipAddress))
                                Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                tint = UacColors.TextSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            } else if (connected && loading) {
                Spacer(Modifier.height(12.dp))
                Text(
                    homeText("Locating exit point…", "در حال یافتن نقطه خروجی…"),
                    color = UacColors.TextSecondary,
                    fontSize = 12.sp,
                    fontFamily = font,
                )
            }
        }
    }
}

/** Stylised offline map placeholder: Aurora gradient with a soft grid. */
@Composable
private fun FallbackMapCanvas(modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier.background(
            Brush.verticalGradient(
                listOf(Color(0xFF0A1E46), Color(0xFF06122F)),
            ),
        ),
    ) {
        val step = 34.dp.toPx()
        var x = step
        while (x < size.width) {
            drawLine(Color.White.copy(alpha = 0.05f), Offset(x, 0f), Offset(x, size.height), 1f)
            x += step
        }
        var y = step
        while (y < size.height) {
            drawLine(Color.White.copy(alpha = 0.05f), Offset(0f, y), Offset(size.width, y), 1f)
            y += step
        }
    }
}

/**
 * Fetches the OpenStreetMap raster tiles around ([lat], [lon]) at [zoom].
 * Plain HTTPS image GETs — no API key and no tile JS library involved.
 * Any failure simply yields fewer tiles; the caller degrades gracefully.
 */
private fun fetchOsmTiles(lat: Double, lon: Double, zoom: Int): Map<Pair<Int, Int>, ImageBitmap> {
    val result = mutableMapOf<Pair<Int, Int>, ImageBitmap>()
    val scale = 256.0 * (1 shl zoom)
    val xPx = (lon + 180.0) / 360.0 * scale
    val latRad = Math.toRadians(lat)
    val yPx = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / Math.PI) / 2.0 * scale
    val cx = floor(xPx / 256).toInt()
    val cy = floor(yPx / 256).toInt()
    val maxTile = (1 shl zoom) - 1
    for (dx in -2..2) {
        for (dy in -1..1) {
            val tx = cx + dx
            val ty = cy + dy
            if (tx !in 0..maxTile || ty !in 0..maxTile) continue
            runCatching {
                val connection =
                    URL("https://tile.openstreetmap.org/$zoom/$tx/$ty.png").openConnection()
                        as HttpURLConnection
                try {
                    connection.connectTimeout = 4_000
                    connection.readTimeout = 4_000
                    connection.setRequestProperty("User-Agent", "TipsTopNetwork/1.0 (Android)")
                    connection.inputStream.use { input -> BitmapFactory.decodeStream(input) }
                        ?.let { result[tx to ty] = it.asImageBitmap() }
                } finally {
                    connection.disconnect()
                }
            }
        }
    }
    return result
}

@Composable
private fun OsmTileMap(lat: Double, lon: Double, modifier: Modifier = Modifier) {
    val zoom = 11
    var tiles by remember(lat, lon) {
        mutableStateOf<Map<Pair<Int, Int>, ImageBitmap>>(emptyMap())
    }
    LaunchedEffect(lat, lon) {
        tiles = withContext(Dispatchers.IO) { fetchOsmTiles(lat, lon, zoom) }
    }
    if (tiles.isEmpty()) {
        // Tiles still loading (or offline): show the stylised fallback.
        FallbackMapCanvas(modifier = modifier)
        return
    }
    Canvas(modifier = modifier.background(Color(0xFF0A1A38))) {
        val scale = 256.0 * (1 shl zoom)
        val xPx = (lon + 180.0) / 360.0 * scale
        val latRad = Math.toRadians(lat)
        val yPx = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / Math.PI) / 2.0 * scale
        tiles.forEach { (coord, bitmap) ->
            val left = size.width / 2f + (coord.first * 256.0 - xPx).toFloat()
            val top = size.height / 2f + (coord.second * 256.0 - yPx).toFloat()
            drawImage(
                bitmap,
                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                dstSize = IntSize(256, 256),
            )
        }
    }
}

@Composable
private fun LatencyCard(state: ConnectionState, engineName: String) {
    val context = LocalContext.current.applicationContext
    val font = homeLocalizedFont()
    val scope = rememberCoroutineScope()
    val connected = state == ConnectionState.CONNECTED
    var samples by remember { mutableStateOf<List<Long>>(emptyList()) }
    var measuring by remember { mutableStateOf(false) }

    suspend fun measureOnce() {
        if (measuring) return
        measuring = true
        try {
            if (!LivePing.shouldDefer(context)) {
                val ms = withContext(Dispatchers.IO) { LivePing.measure(context) }
                if (ms != null) samples = (samples + ms).takeLast(24)
            }
        } finally {
            measuring = false
        }
    }

    LaunchedEffect(state) {
        if (connected) {
            samples = emptyList()
            while (true) {
                measureOnce()
                delay(LivePing.INTERVAL_MS)
            }
        } else {
            samples = emptyList()
        }
    }

    val last = samples.lastOrNull()
    val min = samples.minOrNull()
    val avg = if (samples.isEmpty()) null else samples.average().roundToLong()
    val jitter = if (samples.size >= 2) {
        samples.zipWithNext().map { abs(it.second - it.first) }.average().roundToLong()
    } else {
        null
    }
    val quality = when {
        last == null -> null
        last < 150L -> 4
        last < 300L -> 3
        else -> 2
    }
    val qualityColor = when (quality) {
        4 -> UacColors.ConnectedGreen
        3 -> UacColors.ConnectingCyan
        2 -> Color(0xFFFFA726)
        else -> UacColors.TextSecondary
    }
    val qualityText = when (quality) {
        4 -> homeText("Excellent", "عالی")
        3 -> homeText("Good", "خوب")
        2 -> homeText("Poor", "ضعیف")
        else -> homeText("Offline", "آفلاین")
    }

    GlassSurface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CardHeaderIcon(Icons.Rounded.Speed, UacColors.ConnectedGreen)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        homeText("Latency", "تأخیر"),
                        color = UacColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = font,
                    )
                    Text(
                        homeText("Route · $engineName", "مسیر · $engineName"),
                        color = UacColors.TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = font,
                        maxLines = 1,
                    )
                }
                StatusPill(qualityText, qualityColor)
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    listOf(6, 9, 12, 15).forEachIndexed { index, heightDp ->
                        Box(
                            Modifier
                                .width(4.dp)
                                .height(heightDp.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    if (quality != null && index < quality) {
                                        qualityColor
                                    } else {
                                        Color.White.copy(alpha = 0.15f)
                                    },
                                ),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    homeLtr(if (last != null) "$last ms" else "— ms"),
                    color = if (last != null) qualityColor else UacColors.TextSecondary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = telemetryFont(),
                )
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { if (connected) scope.launch { measureOnce() } },
                    enabled = connected && !measuring,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = UacColors.DisconnectedBlue,
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(homeText("Ping", "پینگ"), fontSize = 13.sp, fontFamily = font)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatChip("MIN", min, Modifier.weight(1f))
                StatChip("AVG", avg, Modifier.weight(1f))
                StatChip("JITTER", jitter, Modifier.weight(1f), prefix = "±")
            }
            Spacer(Modifier.height(10.dp))
            Text(
                homeText("Latency history", "تاریخچه تأخیر"),
                color = UacColors.TextSecondary,
                fontSize = 11.sp,
                fontFamily = font,
            )
            Spacer(Modifier.height(4.dp))
            Canvas(modifier = Modifier.fillMaxWidth().height(30.dp)) {
                if (samples.size >= 2) {
                    val minV = samples.min().toFloat()
                    val maxV = samples.max().toFloat()
                    val range = (maxV - minV).coerceAtLeast(20f)
                    val path = Path()
                    samples.forEachIndexed { index, value ->
                        val x = size.width * index / (samples.size - 1)
                        val y = size.height - ((value - minV) / range) * (size.height - 6f) - 3f
                        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, color = UacColors.NeonCyan, style = Stroke(width = 2f))
                } else {
                    drawLine(
                        UacColors.TextSecondary.copy(alpha = 0.3f),
                        Offset(0f, size.height / 2f),
                        Offset(size.width, size.height / 2f),
                        1.5f,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatChip(label: String, valueMs: Long?, modifier: Modifier = Modifier, prefix: String = "") {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(UacColors.GlassFill)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Column {
            Text(label, color = UacColors.TextSecondary, fontSize = 9.sp, maxLines = 1)
            Text(
                homeLtr(if (valueMs != null) "$prefix$valueMs ms" else "—"),
                color = UacColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SessionGatewayRow(state: ConnectionState, info: ExitIpInfo?) {
    val font = homeLocalizedFont()
    val connected = state == ConnectionState.CONNECTED
    var sessionStartMs by remember { mutableLongStateOf(0L) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state) {
        if (connected) {
            // The timer starts when the verified-connected state is observed;
            // ConnectionState.CONNECTED is only set after real traffic passes.
            if (sessionStartMs == 0L) sessionStartMs = System.currentTimeMillis()
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000)
            }
        } else {
            sessionStartMs = 0L
        }
    }
    val elapsedSec = if (sessionStartMs > 0L) {
        ((nowMs - sessionStartMs) / 1000L).coerceAtLeast(0L)
    } else {
        0L
    }
    val timerText = String.format(
        Locale.US,
        "%02d:%02d:%02d",
        elapsedSec / 3600,
        (elapsedSec % 3600) / 60,
        elapsedSec % 60,
    )
    val country = remember(info) {
        info?.let { CountryMetadata.resolve(it.countryCode, it.country) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassSurface(modifier = Modifier.weight(1f), shape = RoundedCornerShape(24.dp)) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = UacColors.NeonCyan,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        homeText("Session", "نشست"),
                        color = UacColors.TextSecondary,
                        fontSize = 13.sp,
                        fontFamily = font,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    homeLtr(timerText),
                    color = UacColors.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = telemetryFont(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (connected) {
                        homeText("Whole-device VPN active", "VPN کل دستگاه فعال است")
                    } else {
                        homeText("Not connected", "وصل نیست")
                    },
                    color = UacColors.TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = font,
                    maxLines = 1,
                )
            }
        }
        GlassSurface(modifier = Modifier.weight(1f), shape = RoundedCornerShape(24.dp)) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        homeText("Gateway", "گیت‌وی"),
                        color = UacColors.TextSecondary,
                        fontSize = 13.sp,
                        fontFamily = font,
                        modifier = Modifier.weight(1f),
                    )
                    if (country != null) {
                        CountryFlagIcon(country, size = 22.dp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    homeLtr(info?.ipAddress ?: "—"),
                    color = UacColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (info != null && info.countryCode.isNotBlank()) {
                        homeText(
                            "Connected to ${info.countryCode}",
                            "متصل به ${info.countryCode}",
                        )
                    } else {
                        homeText("No gateway yet", "هنوز گیت‌وی ندارد")
                    },
                    color = UacColors.TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = font,
                    maxLines = 1,
                )
            }
        }
    }
}
