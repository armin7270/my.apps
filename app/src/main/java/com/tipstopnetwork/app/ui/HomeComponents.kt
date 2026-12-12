package com.tipstopnetwork.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import com.tipstopnetwork.app.R
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.core.ConnectionStateStore
import com.tipstopnetwork.app.core.VpnController
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeChangeResult
import com.tipstopnetwork.app.engine.EngineModeStore
import com.tipstopnetwork.app.engine.auto.AutoModeStore
import com.tipstopnetwork.app.engine.auto.AutoProbeState
import com.tipstopnetwork.app.engine.auto.AutoRaceStore
import com.tipstopnetwork.app.engine.canChangeEngineMode
import com.tipstopnetwork.app.engine.tor.TorStatusStore
import com.tipstopnetwork.app.engine.pow.PowStatusStore
import com.tipstopnetwork.app.engine.direct.DirectStatusStore
import com.tipstopnetwork.app.engine.pow.PowStepState
import com.tipstopnetwork.app.settings.AdvancedSettingsStore
import com.tipstopnetwork.app.settings.CONNECTION_MODE_PROXY
import com.tipstopnetwork.app.settings.NetworkGuardStore
import com.tipstopnetwork.app.ui.theme.TipsTopBrandColors
import com.tipstopnetwork.app.ui.theme.UacColors
import com.tipstopnetwork.app.ui.theme.UacThemeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun HomeHeader(
    accent: Color,
    compact: Boolean,
    onMenuClick: () -> Unit,
    modifier: Modifier = Modifier,
    engineToggleEnabled: Boolean = false,
    onEngineLaidOut: ((LayoutCoordinates) -> Unit)? = null,
) {
    val context = LocalContext.current.applicationContext
    val engineStore = remember(context) { EngineModeStore.get(context) }
    val engineMode by engineStore.mode.collectAsStateWithLifecycle()
    val autoStore = remember(context) { AutoModeStore.get(context) }
    val autoEnabled by autoStore.enabled.collectAsStateWithLifecycle()
    var pendingEngine by remember { mutableStateOf<EngineMode?>(null) }
    var pendingAuto by remember { mutableStateOf(false) }
    val iconSize = if (compact) 22.dp else 24.dp
    val buttonSize = if (compact) 38.dp else 42.dp
    val menuTint = UacColors.TextPrimary
    val drawerOpen = LocalDrawerOpen.current
    val guideSession = LocalHomeGuideSession.current

    LaunchedEffect(pendingEngine) {
        val target = pendingEngine ?: return@LaunchedEffect
        if (target == engineStore.snapshot()) {
            pendingEngine = null
            return@LaunchedEffect
        }
        // Unconfigured Panel/SSH: open its setup page instead of tearing
        // down the live session and failing the reconnect with a raw error
        // (Armin's 2026-12-11 log: rail tap while connected, then the
        // auto-reconnect backoff retried the unconfigured engine).
        com.tipstopnetwork.app.core.EngineSetupGuard
            .unconfiguredEngine(context, target, respectAuto = false)
            ?.let { unconfigured ->
                // Idle: still switch the selection, so after configuring,
                // the Home disc connects this engine. Live: keep the
                // current session untouched.
                val idleState = ConnectionStateStore.state.value
                if (idleState == ConnectionState.DISCONNECTED ||
                    idleState == ConnectionState.ERROR
                ) {
                    autoStore.setEnabled(false)
                    AutoRaceStore.reset()
                    engineStore.setMode(target)
                }
                com.tipstopnetwork.app.core.EngineSetupGuard.requestSetup(unconfigured)
                pendingEngine = null
                return@LaunchedEffect
            }
        val state = ConnectionStateStore.state.value
        val reconnect = state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING
        if (reconnect) {
            ConnectionStateStore.tryBeginDisconnect()
            runCatching { VpnController.stop(context) }
            val settled = withTimeoutOrNull(15_000L) {
                ConnectionStateStore.state.first { canChangeEngineMode(it) }
            }
            if (settled == null) {
                pendingEngine = null
                return@LaunchedEffect
            }
        }
        autoStore.setEnabled(false)
        AutoRaceStore.reset()
        if (engineStore.setMode(target) == EngineModeChangeResult.APPLIED && reconnect) {
            delay(250)
            VpnController.start(context)
        }
        pendingEngine = null
    }

    LaunchedEffect(pendingAuto) {
        if (!pendingAuto) return@LaunchedEffect
        val state = ConnectionStateStore.state.value
        val reconnect = state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING
        if (reconnect) {
            ConnectionStateStore.tryBeginDisconnect()
            runCatching { VpnController.stop(context) }
            val settled = withTimeoutOrNull(15_000L) {
                ConnectionStateStore.state.first { canChangeEngineMode(it) }
            }
            if (settled == null) {
                pendingAuto = false
                return@LaunchedEffect
            }
        }
        if (autoStore.setEnabled(true) == EngineModeChangeResult.APPLIED && reconnect) {
            delay(250)
            VpnController.start(context)
        }
        pendingAuto = false
    }

    val headerHeight = if (compact) 44.dp else 48.dp
    if (!engineToggleEnabled) {
        Row(
            modifier = modifier.height(headerHeight),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RemoteIconButton(
                onClick = onMenuClick,
                modifier = Modifier
                    .size(buttonSize)
                    .focusProperties { canFocus = !drawerOpen }
                    .trackHomeSlot(HomeRemoteSlot.Menu)
                    .openDrawerOnDpadLeft(onMenuClick),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Menu,
                    contentDescription = "Open navigation menu",
                    tint = menuTint,
                    modifier = Modifier.size(iconSize),
                )
            }
            Icon(
                imageVector = Icons.Outlined.VerifiedUser,
                contentDescription = "Connection status",
                tint = accent,
                modifier = Modifier.size(iconSize),
            )
        }
        return
    }

    Box(
        modifier = modifier
            .height(headerHeight)
            .zIndex(8f),
    ) {
        RemoteIconButton(
            onClick = onMenuClick,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(buttonSize)
                .focusProperties { canFocus = !drawerOpen }
                .trackHomeSlot(HomeRemoteSlot.Menu)
                .openDrawerOnDpadLeft(onMenuClick),
        ) {
            Icon(
                imageVector = Icons.Rounded.Menu,
                contentDescription = "Open navigation menu",
                tint = menuTint,
                modifier = Modifier.size(iconSize),
            )
        }
        EngineSwitchRail(
            selected = engineMode,
            pending = pendingEngine,
            compact = compact,
            enabled = pendingEngine == null && !pendingAuto,
            autoSelected = autoEnabled,
            onSelectAuto = {
                if (pendingEngine != null || pendingAuto || autoStore.snapshot()) return@EngineSwitchRail
                if (canChangeEngineMode(ConnectionStateStore.state.value)) {
                    autoStore.setEnabled(true)
                } else {
                    pendingAuto = true
                }
            },
            onSelect = { target ->
                if (pendingEngine != null || pendingAuto) return@EngineSwitchRail
                if (!autoStore.snapshot() && target == engineStore.snapshot()) return@EngineSwitchRail
                if (canChangeEngineMode(ConnectionStateStore.state.value)) {
                    autoStore.setEnabled(false)
                    AutoRaceStore.reset()
                    engineStore.setMode(target)
                } else {
                    pendingEngine = target
                }
            },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .wrapContentHeight(unbounded = true, align = Alignment.Top)
                .then(
                    if (onEngineLaidOut != null) {
                        Modifier.onGloballyPositioned(onEngineLaidOut)
                    } else {
                        Modifier
                    },
                )
                .then(
                    if (guideSession?.step == HomeGuideStep.Engine) {
                        Modifier.guideTargetDpad(guideSession.gotIt)
                    } else {
                        Modifier
                    },
                ),
        )
    }
}

@Composable
internal fun AppTitle(compact: Boolean, accent: Color) {
    val engineMode = rememberDisplayedEngineMode()
    val context = LocalContext.current.applicationContext
    val autoStore = remember(context) { AutoModeStore.get(context) }
    val autoEnabled by autoStore.enabled.collectAsStateWithLifecycle()
    val race by AutoRaceStore.snapshot.collectAsStateWithLifecycle()
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .padding(horizontal = if (compact) 56.dp else 64.dp),
    ) {
        // Official brand lockup (model C white/blue premium, 2026-12-11):
        // ice-blue double peak + bold TipsTop (white on dark) / Network
        // (brand blue). The brand is always the title; the engine name
        // sits in the small subtitle below.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_brand_peak),
                contentDescription = null,
                tint = Color.Unspecified,
                modifier = Modifier.size(if (compact) 24.dp else 28.dp),
            )
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = UacColors.TextPrimary)) {
                        append("TipsTop")
                    }
                    withStyle(SpanStyle(color = Color(0xFF2196F3))) {
                        append("Network")
                    }
                },
                fontSize = if (compact) 20.sp else 23.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.3).sp,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = homeLtr(
                when {
                    autoEnabled -> when (race.winner) {
                        EngineMode.TOR_WEBTUNNEL -> "AUTO · TOR"
                        EngineMode.UAC_POW -> "AUTO · TIP PoW"
                        EngineMode.UAC_DIRECT -> "AUTO · TIP DIRECT"
                        EngineMode.GEPH -> "AUTO · GEPH"
                        EngineMode.PANEL -> "AUTO · TIP PANEL"
                        EngineMode.SSH -> "AUTO · TIP SSH"
                        EngineMode.XRAY_CF -> "AUTO · XRAY"
                        null -> "AUTO ENGINE"
                    }
                    engineMode.isTor -> "TOR BRIDGE"
                    engineMode.isPow -> "TIP PoW"
                    engineMode.isDirect -> "TIP DIRECT"
                    engineMode.isGeph -> "GEPH"
                    engineMode.isPanel -> "TIP PANEL"
                    engineMode.isSsh -> "TIP SSH"
                    else -> "XRAY ENGINE"
                },
            ),
            color = UacColors.TextSecondary,
            fontSize = if (compact) 10.sp else 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.2.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .width(if (compact) 132.dp else 154.dp)
                .height(2.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, accent.copy(alpha = 0.95f), Color.White, accent.copy(alpha = 0.95f), Color.Transparent),
                    ),
                    RoundedCornerShape(50),
                ),
        )
    }
}

@Composable
internal fun ConnectButton(
    state: ConnectionState,
    accent: Color,
    diameter: Dp,
    onClick: () -> Unit,
    halo: Dp = 54.dp,
    lowGraphics: Boolean = false,
) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val interactionDisabled = state == ConnectionState.DISCONNECTING
    val buttonLabel = when (state) {
        ConnectionState.DISCONNECTED -> homeText("CONNECT", "اتصال")
        ConnectionState.CONNECTING -> homeText("CANCEL", "لغو")
        ConnectionState.CONNECTED -> homeText("DISCONNECT", "قطع اتصال")
        ConnectionState.DISCONNECTING -> homeText("DISCONNECTING...", "در حال قطع...")
        ConnectionState.ERROR -> homeText("RETRY", "تلاش دوباره")
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "hero-press-scale",
    )
    // State-driven color choreography (all spring/tween eased):
    // glow + glyph follow the state accent — blue ready, amber
    // connecting, green connected, red on error.
    val glowGain by animateFloatAsState(
        targetValue = when (state) {
            ConnectionState.CONNECTED -> 1f
            ConnectionState.CONNECTING -> 0.85f
            ConnectionState.ERROR -> 0.7f
            ConnectionState.DISCONNECTING -> 0.6f
            else -> 0.45f
        },
        animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing),
        label = "hero-glow-gain",
    )
    val glyphTint by animateColorAsState(
        targetValue = when (state) {
            ConnectionState.CONNECTED -> UacColors.ConnectedGreen
            ConnectionState.CONNECTING, ConnectionState.DISCONNECTING -> UacColors.ConnectingCyan
            ConnectionState.ERROR -> UacColors.ErrorRed
            else -> UacColors.DisconnectedBlue
        },
        animationSpec = tween(durationMillis = 400),
        label = "hero-glyph-tint",
    )
    val lightMode = UacThemeState.palette.light
    val coreTarget = when {
        state == ConnectionState.DISCONNECTED && lightMode -> Color(0xFFF4F7FA)
        state == ConnectionState.DISCONNECTED -> Color(0xFF1B2438)
        lightMode -> Color.White
        else -> Color(0xFF26334F)
    }
    val rimTarget = when {
        state == ConnectionState.DISCONNECTED && lightMode -> Color(0xFFC3CFDE)
        state == ConnectionState.DISCONNECTED -> Color(0xFF35445F)
        lightMode -> Color(0xFFD9E4F2)
        else -> Color(0xFF4A5F8A)
    }
    val discCore by animateColorAsState(coreTarget, tween(450), label = "hero-disc-core")
    val discRim by animateColorAsState(rimTarget, tween(450), label = "hero-disc-rim")
    // Infinite motion: breathing (connected), pulse phase (connected),
    // arc rotation (connecting), rim orbit sweep (connected), disc scan
    // (connecting). Rotating elements are state-exclusive by design.
    // Light mode (low-end/32-bit): no infinite animations at all; the
    // disc keeps its static brand look so the halo never stutters.
    val heroTransition = if (lowGraphics) null else rememberInfiniteTransition(label = "hero-motion")
    val breatheState = heroTransition?.animateFloat(
        initialValue = 1f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(tween(2_000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "hero-breathe",
    )
    val pulseState = heroTransition?.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2_600, easing = LinearEasing), RepeatMode.Restart),
        label = "hero-pulse",
    )
    val arcRotationState = heroTransition?.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1_350, easing = LinearEasing), RepeatMode.Restart),
        label = "hero-arc-rotation",
    )
    val orbitRotationState = heroTransition?.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(7_000, easing = LinearEasing), RepeatMode.Restart),
        label = "hero-orbit",
    )
    val scanPhaseState = heroTransition?.animateFloat(
        initialValue = -1.25f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(tween(1_900, easing = FastOutSlowInEasing), RepeatMode.Restart),
        label = "hero-scan",
    )
    val breathe = breatheState?.value ?: 1f
    val pulse = pulseState?.value ?: 0f
    val arcRotation = arcRotationState?.value ?: -90f
    val orbitRotation = orbitRotationState?.value ?: 0f
    val scanPhase = scanPhaseState?.value ?: 0f
    val connected = state == ConnectionState.CONNECTED
    val connecting = state == ConnectionState.CONNECTING
    val discScale = (if (connected) breathe else 1f) * pressScale
    Box(
        modifier = Modifier
            .size(diameter + halo)
            .trackHomeSlot(HomeRemoteSlot.Connect)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = !interactionDisabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        // --- Ambient glow + connected pulse rings (behind the disc) ---
        Canvas(modifier = Modifier.matchParentSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension / 2f
            val discRadius = diameter.toPx() / 2f
            val breatheGain = if (connected) 0.85f + (breathe - 1f) * 5f else 1f
            // Soft ambient glow in the state color.
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accent.copy(alpha = (if (lowGraphics) 0.13f else 0.26f) * glowGain * breatheGain),
                        accent.copy(alpha = (if (lowGraphics) 0.05f else 0.10f) * glowGain * breatheGain),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = radius,
                ),
                center = center,
                radius = radius,
            )
            if (connected && !lowGraphics) {
                // Blue-green inner halo layers (soft falloff, no flat rings).
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(UacColors.ConnectedGreen.copy(alpha = 0.20f * glowGain), Color.Transparent),
                        center = center,
                        radius = radius * 0.86f,
                    ),
                    center = center,
                    radius = radius * 0.86f,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(UacColors.DisconnectedBlue.copy(alpha = 0.14f * glowGain), Color.Transparent),
                        center = center,
                        radius = radius * 0.68f,
                    ),
                    center = center,
                    radius = radius * 0.68f,
                )
                // Two expanding pulse rings, phase-offset by half a cycle.
                listOf(pulse, (pulse + 0.5f) % 1f).forEach { phase ->
                    val ringRadius = discRadius + phase * halo.toPx() * 0.52f
                    drawCircle(
                        color = UacColors.ConnectedGreen.copy(alpha = (1f - phase) * 0.24f),
                        radius = ringRadius,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
                // Orbiting light sweep travelling the rim.
                val rimRadius = discRadius + 5.dp.toPx()
                drawArc(
                    brush = Brush.sweepGradient(
                        colorStops = arrayOf(
                            0f to Color.Transparent,
                            0.78f to Color.Transparent,
                            0.94f to UacColors.ConnectedGreen.copy(alpha = 0.55f),
                            0.985f to Color.White.copy(alpha = 0.75f),
                            1f to Color.Transparent,
                        ),
                        center = center,
                    ),
                    startAngle = orbitRotation,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(center.x - rimRadius, center.y - rimRadius),
                    size = Size(rimRadius * 2f, rimRadius * 2f),
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        if (connecting) {
            // Rotating conic-style gradient arc (brand blue -> cyan)
            // with a layered glow stroke beneath it, over a faint
            // amber track (amber = connecting state color).
            Canvas(modifier = Modifier.size(diameter + 16.dp)) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val arcSize = Size(size.width - 12.dp.toPx(), size.height - 12.dp.toPx())
                val arcTopLeft = Offset(6.dp.toPx(), 6.dp.toPx())
                drawArc(
                    color = UacColors.ConnectingCyan.copy(alpha = 0.16f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                )
                if (!lowGraphics) drawArc(
                    brush = Brush.sweepGradient(
                        colorStops = arrayOf(
                            0f to UacColors.DisconnectedBlue.copy(alpha = 0.55f),
                            0.45f to UacColors.DisconnectedBlue,
                            0.75f to TipsTopBrandColors.Cyan,
                            1f to Color.White.copy(alpha = 0.9f),
                        ),
                        center = center,
                    ),
                    startAngle = arcRotation,
                    sweepAngle = 265f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = 11.dp.toPx(), cap = StrokeCap.Round),
                )
                drawArc(
                    brush = Brush.sweepGradient(
                        colorStops = arrayOf(
                            0f to UacColors.DisconnectedBlue.copy(alpha = 0.35f),
                            0.5f to UacColors.DisconnectedBlue,
                            0.8f to TipsTopBrandColors.Cyan,
                            1f to Color.White,
                        ),
                        center = center,
                    ),
                    startAngle = arcRotation,
                    sweepAngle = 265f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        // --- The pearl disc: layered radial fill, rim light, stacked shadow ---
        Box(
            modifier = Modifier
                .size(diameter)
                .graphicsLayer {
                    scaleX = discScale
                    scaleY = discScale
                }
                .shadow(if (lowGraphics) 6.dp else 28.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.45f))
                .then(if (lowGraphics) Modifier else Modifier.shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.22f), spotColor = Color.Black.copy(alpha = 0.30f)))
                .clip(CircleShape)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(discCore, discRim),
                        center = Offset.Unspecified,
                        radius = Float.POSITIVE_INFINITY,
                    ),
                    shape = CircleShape,
                )
                .border(
                    width = 1.5.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = if (lightMode) 0.95f else 0.55f),
                            accent.copy(alpha = 0.45f),
                            Color.White.copy(alpha = 0.14f),
                        ),
                    ),
                    shape = CircleShape,
                )
                .semantics { contentDescription = buttonLabel },
            contentAlignment = Alignment.Center,
        ) {
            if (connecting && !lowGraphics) {
                // Scanning light sweep travelling across the disc.
                Canvas(modifier = Modifier.matchParentSize()) {
                    val bandWidth = size.width * 0.45f
                    val bandCenter = size.width / 2f + scanPhase * size.width * 0.62f
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                UacColors.DisconnectedBlue.copy(alpha = 0.14f),
                                Color.White.copy(alpha = 0.20f),
                                Color.Transparent,
                            ),
                            startX = bandCenter - bandWidth / 2f,
                            endX = bandCenter + bandWidth / 2f,
                        ),
                    )
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.PowerSettingsNew,
                    contentDescription = null,
                    tint = glyphTint,
                    modifier = Modifier.size(diameter * 0.30f),
                )
                Spacer(Modifier.height(if (diameter < 150.dp) 4.dp else 8.dp))
                Text(
                    text = buttonLabel,
                    color = glyphTint,
                    fontSize = when {
                        isPersian && diameter < 150.dp -> 14.sp
                        isPersian -> 18.sp
                        buttonLabel.length > 11 -> 10.5.sp
                        else -> 13.sp
                    },
                    fontWeight = if (isPersian) FontWeight.Bold else FontWeight.SemiBold,
                    fontFamily = localizedFont,
                    letterSpacing = if (isPersian) 0.sp else 0.55.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        textDirection = if (isPersian) TextDirection.Rtl else TextDirection.Content,
                        shadow = Shadow(
                            color = glyphTint.copy(alpha = 0.35f),
                            offset = Offset.Zero,
                            blurRadius = if (lowGraphics) 0f else 8f,
                        ),
                    ),
                )
            }
        }
    }
}

/**
 * 4-bar signal indicator for a latency value. Filled bars:
 * <=80ms -> 4, <=160 -> 3, <=300 -> 2, >300 -> 1, unknown -> 0.
 * Filled color follows the live connection state (green when connected,
 * brand blue otherwise); bar heights and colors spring-animate.
 */
@Composable
internal fun SignalBars(pingMs: Int?, modifier: Modifier = Modifier) {
    val connState by ConnectionStateStore.state.collectAsStateWithLifecycle()
    val filled = when {
        pingMs == null -> 0
        pingMs <= 80 -> 4
        pingMs <= 160 -> 3
        pingMs <= 300 -> 2
        else -> 1
    }
    val filledColor = if (connState == ConnectionState.CONNECTED) {
        UacColors.ConnectedGreen
    } else {
        UacColors.DisconnectedBlue
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf(6, 10, 14, 18).forEachIndexed { index, heightDp ->
            val isFilled = index < filled
            val barColor by animateColorAsState(
                targetValue = if (isFilled) filledColor else UacColors.TextSecondary.copy(alpha = 0.30f),
                animationSpec = tween(durationMillis = 350),
                label = "signal-bar-color",
            )
            val barHeight by animateDpAsState(
                targetValue = if (isFilled) heightDp.dp else (heightDp * 0.45f).dp,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
                label = "signal-bar-height",
            )
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(barHeight)
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor),
            )
        }
    }
}

@Composable
internal fun ConnectionStatus(state: ConnectionState, accent: Color) {
    val isPersian = LocalHomePersian.current
    val localizedFont = homeLocalizedFont()
    val context = LocalContext.current
    val panelStore = remember(context) { ConnectPanelStore.get(context) }
    val engineMode = rememberDisplayedEngineMode()
    val statusPanel by (if (engineMode.isDirect) panelStore.directStatus else panelStore.status)
        .collectAsStateWithLifecycle()
    val stepsPanel by (if (engineMode.isDirect) panelStore.directSteps else panelStore.steps)
        .collectAsStateWithLifecycle()
    val advancedStore = remember(context) { AdvancedSettingsStore(context) }
    val advanced by advancedStore.state.collectAsStateWithLifecycle()
    val torStatus by TorStatusStore.status.collectAsStateWithLifecycle()
    val powStatus by PowStatusStore.status.collectAsStateWithLifecycle()
    val directStatus by DirectStatusStore.status.collectAsStateWithLifecycle()
    val panelStatus by com.tipstopnetwork.app.engine.panel.PanelStatusStore.status.collectAsStateWithLifecycle()
    val sshStatus by com.tipstopnetwork.app.engine.ssh.SshStatusStore.status.collectAsStateWithLifecycle()
    val routeProgress by ConnectionStateStore.routeProgress.collectAsStateWithLifecycle()
    val autoStore = remember(context) { AutoModeStore.get(context) }
    val autoEnabled by autoStore.enabled.collectAsStateWithLifecycle()
    val race by AutoRaceStore.snapshot.collectAsStateWithLifecycle()
    val killSwitchBlocking by NetworkGuardStore.blocking.collectAsStateWithLifecycle()
    var showRouteProgress by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state != ConnectionState.CONNECTING) {
            showRouteProgress = false
            return@LaunchedEffect
        }
        showRouteProgress = false
        delay(CONNECTING_ROUTE_HINT_DELAY_MS)
        showRouteProgress = true
    }
    val status = when {
        killSwitchBlocking && state == ConnectionState.ERROR ->
            homeText("Internet blocked", "اینترنت مسدود است")
        else -> when (state) {
            ConnectionState.DISCONNECTED -> homeText("Disconnected", "وصل نیست")
            ConnectionState.CONNECTING -> {
                val detail = powStatus.detail.trim()
                when {
                    engineMode.isPow && detail.startsWith("SIM changed") ->
                        homeText("SIM changed…", "سیم‌کارت عوض شد…")
                    else -> homeText("Connecting...", "در حال اتصال…")
                }
            }
            ConnectionState.CONNECTED -> homeText("Connected", "وصل شد")
            ConnectionState.DISCONNECTING -> homeText("Disconnecting...", "در حال قطع...")
            ConnectionState.ERROR -> homeText("Connection failed", "اتصال برقرار نشد")
        }
    }
    val connectingHint = when {
        // Auto race: name the engine being probed right now, never the
        // fallback engine underneath (Armin saw «سرور SSH شما» while
        // Auto was still racing).
        autoEnabled -> {
            val probing = race.entries
                .firstOrNull { it.state == AutoProbeState.PROBING }?.engine
            val label = when {
                probing == null -> null
                probing.isPow -> "TIP PoW"
                probing.isDirect -> "TIP Direct"
                probing.isGeph -> "Geph"
                probing.isPanel -> "TIP Panel"
                probing.isSsh -> "TIP SSH"
                probing.isTor -> "Tor"
                else -> "Xray"
            }
            if (label == null) {
                homeText(
                    "Finding the best engine…",
                    "در حال پیدا کردن بهترین موتور…",
                )
            } else {
                homeText(
                    "Testing $label…",
                    "در حال تست $label…",
                )
            }
        }
        engineMode.isTor -> homeText(
            TorStatusCopy.connectingHint(
                persian = false,
                percent = torStatus.bootstrapPercent,
                phase = torStatus.phase,
                detail = torStatus.detail,
                showRouteProgress = showRouteProgress,
            ),
            TorStatusCopy.connectingHint(
                persian = true,
                percent = torStatus.bootstrapPercent,
                phase = torStatus.phase,
                detail = torStatus.detail,
                showRouteProgress = showRouteProgress,
            ),
        )
        engineMode.isPow -> homeText(
            PowStatusCopy.connectingHint(
                persian = false,
                percent = powStatus.progressPercent,
                phase = powStatus.phase,
                detail = powStatus.detail,
                showRouteProgress = showRouteProgress,
            ),
            PowStatusCopy.connectingHint(
                persian = true,
                percent = powStatus.progressPercent,
                phase = powStatus.phase,
                detail = powStatus.detail,
                showRouteProgress = showRouteProgress,
            ),
        )
        engineMode.isDirect -> homeText(
            "Starting Direct ${directStatus.progressPercent}%",
            "در حال راه‌اندازی Direct ${directStatus.progressPercent}٪",
        )
        engineMode.isPanel -> homeText(
            "Connecting to panel config",
            "در حال اتصال به کانفیگ پنل",
        )
        engineMode.isSsh -> homeText(
            "Connecting to your SSH server",
            "در حال اتصال به سرور SSH شما",
        )
        engineMode.isGeph -> homeText(
            "Connecting to Geph",
            "در حال اتصال به Geph",
        )
        else -> when {
            showRouteProgress && routeProgress.isActive -> homeText(
                "Connecting with route ${routeProgress.current}/${routeProgress.total}",
                "اتصال با مسیر ${routeProgress.current}/${routeProgress.total}",
            )
            else -> homeText("Establishing a secure tunnel", "در حال ساخت اتصال امن")
        }
    }
    val hint = when {
        killSwitchBlocking && state == ConnectionState.ERROR -> homeText(
            "Kill switch is on · tap to reconnect",
            "کلید قطع اضطراری روشن است · برای وصل دوباره بزن",
        )
        else -> when (state) {
        ConnectionState.DISCONNECTED -> homeText("Tap the button to connect", "برای وصل شدن، دکمه رو بزن")
        ConnectionState.CONNECTING -> connectingHint
        ConnectionState.CONNECTED -> when {
            engineMode.isTor -> if (advanced.connectionMode == CONNECTION_MODE_PROXY) {
                homeText("Local Tor SOCKS only · no device VPN", "فقط SOCKS محلی Tor · بدون VPN دستگاه")
            } else {
                homeText("Device VPN is routing through Tor", "VPN دستگاه از Tor می‌گذره")
            }
            engineMode.isPow -> if (advanced.connectionMode == CONNECTION_MODE_PROXY) {
                homeText("Local TIP PoW SOCKS only · no device VPN", "فقط SOCKS محلی TIP PoW · بدون VPN دستگاه")
            } else {
                homeText("Device VPN is routing through TIP PoW", "VPN دستگاه از TIP PoW می‌گذره")
            }
            engineMode.isDirect && directStatus.usingWireGuard -> homeText(
                "Connected · TIP Direct",
                "اتصال برقرار است · TIP Direct",
            )
            engineMode.isPanel -> if (advanced.connectionMode == CONNECTION_MODE_PROXY) {
                homeText("Local Panel SOCKS only · no device VPN", "فقط SOCKS محلی پنل · بدون VPN دستگاه")
            } else {
                homeText(
                    "Device VPN is routing through TIP Panel",
                    "VPN دستگاه از پنل می‌گذره",
                )
            }
            engineMode.isSsh -> if (advanced.connectionMode == CONNECTION_MODE_PROXY) {
                homeText("Local SSH SOCKS only · no device VPN", "فقط SOCKS محلی SSH · بدون VPN دستگاه")
            } else {
                homeText(
                    "Device VPN is routing through TIP SSH · TCP only",
                    "VPN دستگاه از SSH می‌گذره · فقط TCP",
                )
            }
            engineMode.isGeph -> homeText(
                "Device VPN is routing through Geph",
                "VPN دستگاه از Geph می‌گذره",
            )
            engineMode.isDirect -> if (advanced.connectionMode == CONNECTION_MODE_PROXY) {
                homeText("Local SOCKS only · no device VPN", "فقط SOCKS محلی · بدون VPN دستگاه")
            } else {
                homeText(
                    "Direct, no server · IP-blocked sites stay unreachable",
                    "مستقیم و بدون سرور · سایت‌هایی که IPشون بسته‌ست باز نمی‌شن",
                )
            }
            else -> if (advanced.connectionMode == CONNECTION_MODE_PROXY) {
                homeText("Local SOCKS only · no device VPN", "فقط SOCKS محلی · بدون VPN دستگاه")
            } else {
                homeText("Your connection is secure", "اتصال شما امنه")
            }
        }
        ConnectionState.DISCONNECTING -> homeText("Closing the secure tunnel", "در حال بستن اتصال امن")
        ConnectionState.ERROR -> when {
            engineMode.isTor && torStatus.detail.isNotBlank() -> homeText(
                torStatus.detail,
                TorStatusCopy.errorHint(true, torStatus.detail) ?: torStatus.detail,
            )
            engineMode.isPow && powStatus.detail.isNotBlank() -> homeText(
                powStatus.detail,
                PowStatusCopy.errorHint(true, powStatus.detail) ?: powStatus.detail,
            )
            engineMode.isDirect && directStatus.detail.isNotBlank() -> homeText(
                directStatus.detail,
                "اتصال مستقیم راه نیفتاد: ${directStatus.detail}",
            )
            engineMode.isPanel && panelStatus.detail.isNotBlank() -> homeText(
                panelStatus.detail,
                panelStatus.detail,
            )
            engineMode.isSsh && sshStatus.detail.isNotBlank() -> homeText(
                sshStatus.detail,
                sshStatus.detail,
            )
            else -> homeText("Tap retry to try again", "دوباره امتحان کن")
        }
        }
    }

    val statusColor = accent
    val showProgressInfo = (state == ConnectionState.CONNECTING || state == ConnectionState.ERROR) &&
        (statusPanel == ConnectPanelMode.CLOSED ||
            ((engineMode.isPow || engineMode.isDirect) && stepsPanel == ConnectPanelMode.CLOSED))
    val reopen = connectPanelText(R.string.connect_panel_reopen)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AnimatedContent(
                targetState = status,
                transitionSpec = {
                    fadeIn(tween(250, easing = FastOutSlowInEasing)) togetherWith
                        fadeOut(tween(180, easing = FastOutSlowInEasing))
                },
                label = "status-crossfade",
            ) { currentStatus ->
            Text(
                text = currentStatus,
                color = statusColor,
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = localizedFont,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    textDirection = if (isPersian) TextDirection.Rtl else TextDirection.Content,
                ),
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 48.dp),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = hint,
                color = UacColors.TextSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Normal,
                fontFamily = localizedFont,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    textDirection = if (isPersian) TextDirection.Rtl else TextDirection.Content,
                ),
                modifier = Modifier.padding(horizontal = 28.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // The overlay is measured after the text so the icon cannot resize the status area.
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 320.dp).fillMaxWidth()) {
                AnimatedVisibility(
                    visible = showProgressInfo,
                    modifier = Modifier.align(Alignment.TopEnd).offset(y = (-8).dp),
                    enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.8f, animationSpec = tween(200)),
                    exit = fadeOut(tween(200)) + scaleOut(targetScale = 0.8f, animationSpec = tween(200)),
                ) {
                    ReopenPanelsButton(
                        label = reopen,
                        onClick = {
                            if (statusPanel == ConnectPanelMode.CLOSED) {
                                panelStore.setStatus(ConnectPanelMode.COLLAPSED, direct = engineMode.isDirect)
                            }
                            if (stepsPanel == ConnectPanelMode.CLOSED) {
                                panelStore.setSteps(ConnectPanelMode.COLLAPSED, direct = engineMode.isDirect)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReopenPanelsButton(label: String, onClick: () -> Unit) {
    val accent = UacColors.ConnectingCyan
    val shape = RoundedCornerShape(8.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .sizeIn(minWidth = 40.dp, minHeight = 40.dp)
            .semantics { contentDescription = label }
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = false, radius = 18.dp, color = accent.copy(alpha = 0.22f)),
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(24.dp)
                .background(accent.copy(alpha = if (pressed) 0.20f else 0.08f), shape)
                .border(1.dp, accent.copy(alpha = 0.42f), shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Rounded.ListAlt,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

private const val CONNECTING_ROUTE_HINT_DELAY_MS = 2_000L

@Composable
internal fun PowConnectSheet(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val panelStore = remember(context) { ConnectPanelStore.get(context) }
    val panelMode by panelStore.steps.collectAsStateWithLifecycle()
    val engineMode = rememberDisplayedEngineMode()
    val status by PowStatusStore.status.collectAsStateWithLifecycle()
    val connection by ConnectionStateStore.state.collectAsStateWithLifecycle()
    val previousConnection = remember { mutableStateOf(connection) }
    LaunchedEffect(connection, engineMode.isPow) {
        val enteredError = connection == ConnectionState.ERROR &&
            previousConnection.value != ConnectionState.ERROR
        previousConnection.value = connection
        if (engineMode.isPow && enteredError) {
            panelStore.setSteps(ConnectPanelMode.OPEN)
        }
    }
    if (!engineMode.isPow) return
    val visible = connection == ConnectionState.CONNECTING || connection == ConnectionState.ERROR
    if (!visible || status.steps.isEmpty() || panelMode == ConnectPanelMode.CLOSED) return
    val persian = LocalHomePersian.current
    val font = homeLocalizedFont()
    val rows = remember(status.steps, persian) { powStepRows(status.steps, persian) }
    val scroll = rememberScrollState()
    LaunchedEffect(rows.size, rows.lastOrNull()) {
        scroll.animateScrollTo(scroll.maxValue)
    }
    val shape = RoundedCornerShape(18.dp)
    val paint = connectPanelPaint(primary = true)
    val done = rows.count { it.state == PowStepState.DONE }
    val current = rows.firstOrNull { it.state == PowStepState.RUNNING }
        ?: rows.firstOrNull { it.state == PowStepState.FAILED }
        ?: rows.lastOrNull()
    var dragDown by remember { mutableFloatStateOf(0f) }
    CompositionLocalProvider(
        LocalLayoutDirection provides if (persian) LayoutDirection.Rtl else LayoutDirection.Ltr,
    ) {
        Box(
            modifier
                .fillMaxWidth()
                .animateContentSize(tween(250, easing = FastOutSlowInEasing)),
            contentAlignment = Alignment.BottomCenter,
        ) {
        AnimatedContent(
            targetState = panelMode == ConnectPanelMode.OPEN,
            transitionSpec = {
                ContentTransform(
                    fadeIn(tween(250)),
                    fadeOut(tween(250)),
                    sizeTransform = null,
                )
            },
            label = "steps-panel-fold",
        ) { expanded ->
        if (!expanded) {
            CollapsedConnectSteps(
                title = current?.title.orEmpty(),
                state = when (current?.state) {
                    PowStepState.DONE -> MiniStepState.DONE
                    PowStepState.FAILED -> MiniStepState.FAILED
                    PowStepState.RUNNING -> MiniStepState.RUNNING
                    null -> null
                },
                done = done,
                total = rows.size,
                paint = paint,
                onExpand = { panelStore.setSteps(ConnectPanelMode.OPEN) },
            )
        } else Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(paint.background)
                .border(1.dp, paint.border.copy(alpha = 0.75f), shape)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { dragDown = 0f },
                            onVerticalDrag = { _, dy -> if (dy > 0f) dragDown += dy },
                            onDragEnd = {
                                if (dragDown > 48.dp.toPx()) panelStore.setSteps(ConnectPanelMode.COLLAPSED)
                                dragDown = 0f
                            },
                            onDragCancel = { dragDown = 0f },
                        )
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = homeText("Connection steps", "مراحل اتصال"),
                    color = UacColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = font,
                    textAlign = TextAlign.Start,
                    style = TextStyle(textDirection = if (persian) TextDirection.Rtl else TextDirection.Ltr),
                )
                ConnectPanelCount(done, rows.size, paint.border)
                Spacer(Modifier.weight(1f))
                ConnectPanelActions(
                    onCollapse = { panelStore.setSteps(ConnectPanelMode.COLLAPSED) },
                    onClose = { panelStore.setSteps(ConnectPanelMode.CLOSED) },
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(UacColors.Divider),
            )
            Column(
                modifier = Modifier
                    .heightIn(max = 220.dp)
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rows.forEach { row -> PowStepLine(row, persian, font) }
            }
        }
        }
        }
    }
}

@Composable
internal fun CollapsedConnectSteps(
    title: String,
    state: MiniStepState?,
    done: Int,
    total: Int,
    paint: ConnectPanelPaint,
    onExpand: () -> Unit,
) {
    val fraction = if (total == 0) 0f else done.toFloat() / total.toFloat()
    val expandLabel = connectPanelText(R.string.connect_panel_expand)
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(paint.background)
            .border(1.dp, paint.border.copy(alpha = 0.75f), shape)
            .clickable(role = Role.Button, onClickLabel = expandLabel, onClick = onExpand),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state != null && state != MiniStepState.PENDING && state != MiniStepState.SKIPPED) {
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    when (state) {
                        MiniStepState.DONE -> Icon(
                            Icons.Rounded.Check, null, tint = UacColors.ConnectedGreen, modifier = Modifier.size(14.dp),
                        )
                        MiniStepState.FAILED -> Icon(
                            Icons.Rounded.Close, null, tint = UacColors.ErrorRed, modifier = Modifier.size(14.dp),
                        )
                        MiniStepState.RUNNING -> CircularProgressIndicator(
                            color = paint.border,
                            trackColor = paint.border.copy(alpha = 0.15f),
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp),
                        )
                        else -> Unit
                    }
                }
            }
            Text(
                text = title,
                color = UacColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = homeLocalizedFont(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(textDirection = if (LocalHomePersian.current) TextDirection.Rtl else TextDirection.Ltr),
                modifier = Modifier.weight(1f),
            )
            ConnectPanelCount(done, total, paint.border)
            Icon(
                Icons.Rounded.ExpandLess,
                null,
                tint = UacColors.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
        Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.08f))) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(3.dp)
                    .background(paint.border),
            )
        }
    }
}

private data class PowStepCopy(val title: String, val detail: String = "")

private data class PowStepRow(
    val title: String,
    val detail: String,
    val state: PowStepState,
    val repeats: Int = 1,
)

/** Maps raw engine steps to display rows and folds back-to-back repeats into one row. */
private fun powStepRows(steps: List<com.tipstopnetwork.app.engine.pow.PowStep>, persian: Boolean): List<PowStepRow> {
    val rows = mutableListOf<PowStepRow>()
    steps.forEach { step ->
        val copy = stageLabel(step.text, persian)
        val last = rows.lastOrNull()
        if (last != null && last.title == copy.title && last.detail == copy.detail) {
            rows[rows.lastIndex] = last.copy(state = step.state, repeats = last.repeats + 1)
        } else {
            rows += PowStepRow(copy.title, copy.detail, step.state)
        }
    }
    return rows
}

@Composable
private fun PowStepLine(row: PowStepRow, persian: Boolean, font: androidx.compose.ui.text.font.FontFamily?) {
    val titleColor = when (row.state) {
        PowStepState.DONE -> UacColors.TextPrimary.copy(alpha = 0.88f)
        PowStepState.FAILED -> UacColors.TextPrimary.copy(alpha = 0.88f)
        PowStepState.RUNNING -> UacColors.TextPrimary
    }
    val direction = TextStyle(textDirection = if (persian) TextDirection.Rtl else TextDirection.Ltr)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
                .background(
                    when (row.state) {
                        PowStepState.DONE -> UacColors.ConnectedGreen.copy(alpha = 0.14f)
                        PowStepState.FAILED -> UacColors.ErrorRed.copy(alpha = 0.14f)
                        PowStepState.RUNNING -> Color.Transparent
                    },
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            when (row.state) {
                PowStepState.DONE -> Icon(
                    Icons.Rounded.Check,
                    contentDescription = null,
                    tint = UacColors.ConnectedGreen,
                    modifier = Modifier.size(13.dp),
                )
                PowStepState.FAILED -> Icon(
                    Icons.Rounded.Close,
                    contentDescription = null,
                    tint = UacColors.ErrorRed,
                    modifier = Modifier.size(13.dp),
                )
                PowStepState.RUNNING -> CircularProgressIndicator(
                    color = UacColors.ConnectingCyan,
                    trackColor = UacColors.ConnectingCyan.copy(alpha = 0.15f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            val title = if (row.repeats > 1) {
                row.title + " " + homeLtr("×${row.repeats}")
            } else {
                row.title
            }
            Text(
                text = homeLatinDigits(if (persian) localizePersian(title) else title),
                color = titleColor,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                fontWeight = if (row.state == PowStepState.RUNNING) FontWeight.Medium else FontWeight.Normal,
                fontFamily = font,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start,
                style = direction,
            )
            if (row.detail.isNotBlank()) {
                Text(
                    text = homeLtr(row.detail),
                    color = if (row.state == PowStepState.FAILED) {
                        UacColors.ErrorRed.copy(alpha = 0.8f)
                    } else {
                        UacColors.TextSecondary
                    },
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    style = direction,
                )
            }
        }
    }
}

private fun lastWord(text: String): String = text.trim().substringAfterLast(" ").trimEnd('.')

private fun scanLabel(body: String): PowStepCopy {
    val parts = body.split(' ')
    val address = parts.firstOrNull().orEmpty()
    val reason = when (parts.getOrNull(1)) {
        "trying" -> return PowStepCopy("اسکن آدرس", address)
        "400" -> "این آدرس دروازه MASQUE نیست"
        "access-denied" -> "گواهی دستگاه پذیرفته نشد"
        "certificate" -> "گواهی ناشناخته"
        "timeout" -> "پاسخی نیامد"
        "reset" -> "اتصال وسط دست‌دهی قطع شد"
        "eof" -> "دست‌دهی TLS نیمه‌کاره ماند"
        else -> "آدرس رد شد"
    }
    return PowStepCopy("رد شد: $reason", address)
}

private fun psiphonRoute(label: String): String = when {
    label.startsWith("domain-fronted") -> "Psiphon · CDN"
    label.startsWith("direct through WARP") -> "Psiphon · WARP"
    else -> label
}

private fun stageLabel(text: String, persian: Boolean): PowStepCopy {
    PowStatusCopy.h3ScanStage(persian, text)?.let { return PowStepCopy(it) }
    if (!persian) {
        return when {
            text.startsWith("Key account key won via ") || text.startsWith("Key account key saved via ") -> {
                val route = text.substringAfter(" via ").substringBefore(" ").trim().trimEnd(')')
                PowStepCopy("Key saved", route)
            }
            text.startsWith("Key racing ") -> PowStepCopy("Getting key", "ECH · split · current network")
            text.startsWith("MASQUE accepted") -> PowStepCopy("MASQUE connected", lastWord(text))
            text.startsWith("Trying saved clean address") -> PowStepCopy("Trying saved address", lastWord(text))
            text.startsWith("Saved clean address accepted") -> PowStepCopy("Saved address answered", lastWord(text))
            text.startsWith("Saved clean HTTP/2 address") -> PowStepCopy("New clean address saved", lastWord(text))
            text.startsWith("MASQUE start via") -> PowStepCopy(
                "Starting MASQUE over " + text.removePrefix("MASQUE start via ").substringBefore(" with"),
            )
            text.startsWith("Scan ") && !text.startsWith("Scan finished") -> {
                val parts = text.removePrefix("Scan ").split(' ')
                val title = if (parts.getOrNull(1) == "trying") "Scanning address" else "Rejected: ${parts.drop(1).joinToString(" ")}"
                PowStepCopy(title, parts.firstOrNull().orEmpty())
            }
            else -> PowStepCopy(text)
        }
    }
    return when {
        text.startsWith("Starting UAC PoW") -> PowStepCopy("راه‌اندازی UAC PoW")
        text.startsWith("Reconnecting for country") -> PowStepCopy("اتصال دوباره برای کشور انتخاب‌شده", lastWord(text))
        text.startsWith("Connecting MASQUE") -> PowStepCopy("اتصال به MASQUE")
        text.startsWith("Connecting WireGuard") -> PowStepCopy("اتصال به WireGuard")
        text.startsWith("Connecting WoW") -> PowStepCopy("اتصال به WARP-in-WARP")
        text.startsWith("Starting Psiphon directly") -> PowStepCopy("راه‌اندازی تونل امن", "Psiphon")
        text.startsWith("Starting Psiphon through") ->
            PowStepCopy("راه‌اندازی تونل امن", "Psiphon · " + text.removePrefix("Starting Psiphon through ").trim())
        text.startsWith("Starting Psiphon") -> PowStepCopy("راه‌اندازی تونل امن")
        text.startsWith("Trying UDP/1701") -> PowStepCopy("امتحان UDP/1701")
        text.startsWith("Trying saved clean address") -> PowStepCopy("امتحان آی‌پی ذخیره‌شده", lastWord(text))
        text.startsWith("Trying ") -> PowStepCopy("امتحان مسیر بعدی", psiphonRoute(text.removePrefix("Trying ").trim()))
        text.startsWith("Creating device") -> PowStepCopy("ساخت VPN دستگاه")
        text.startsWith("Routing device") -> PowStepCopy("هدایت ترافیک به تونل")
        text.startsWith("UAC PoW ready") -> PowStepCopy("اتصال برقرار شد")
        text.startsWith("Key account key won via ") || text.startsWith("Key account key saved via ") -> {
            val route = text.substringAfter(" via ").substringBefore(" ").trim().trimEnd(')')
            val label = when (route) {
                "ech" -> "ECH"
                "fragment" -> "تکه‌کردن ClientHello"
                "external" -> "از شبکه فعلی"
                else -> route
            }
            PowStepCopy("کلید گرفته شد", label)
        }
        text.startsWith("Key racing ") -> PowStepCopy("گرفتن کلید", "ECH · تکه‌کردن · شبکه فعلی")
        text.startsWith("Key ") || text.startsWith("Key:") -> PowStepCopy(
            "کلید حساب",
            text.removePrefix("Key:").removePrefix("Key ").trim().take(80),
        )
        text.startsWith("Clean HTTP/2 list:") -> PowStepCopy("آی‌پی‌های تمیز HTTP/2", text.substringAfter(":").trim())
        text.startsWith("Clean list empty") -> PowStepCopy("آی‌پی تمیزی نیست؛ شروع اسکن HTTP/2")
        text.startsWith("Every saved address failed. Scan was not started") ->
            PowStepCopy("همه آی‌پی‌های ذخیره‌شده رد شدند (این حالت اسکن ندارد)")
        text.startsWith("Saved addresses failed") -> PowStepCopy("آی‌پی‌های ذخیره‌شده جواب ندادند؛ شروع اسکن HTTP/2")
        text.startsWith("Saved clean address accepted") -> PowStepCopy("آی‌پی ذخیره‌شده جواب داد", lastWord(text))
        text.startsWith("Saved clean address rejected") -> PowStepCopy("آی‌پی ذخیره‌شده جواب نداد")
        text.startsWith("Scanning HTTP/2") -> PowStepCopy("اسکن HTTP/2 برای آی‌پی جدید")
        text.startsWith("Saved clean HTTP/2 address") -> PowStepCopy("آی‌پی تمیز جدید ذخیره شد", lastWord(text))
        text.startsWith("HTTP/2 started") -> PowStepCopy("انتخاب HTTP/2")
        text.startsWith("Scan finished") -> PowStepCopy("اسکن تمام شد؛ همین روش ادامه دارد")
        text.startsWith("Scan ") -> scanLabel(text.removePrefix("Scan "))
        text.startsWith("MASQUE accepted") -> PowStepCopy("اتصال MASQUE برقرار شد", lastWord(text))
        text.startsWith("MASQUE start via") ->
            PowStepCopy("شروع MASQUE روی " + text.removePrefix("MASQUE start via ").substringBefore(" with").trim())
        text.startsWith("MASQUE start") -> PowStepCopy("شروع MASQUE")
        text.startsWith("No usable MASQUE") ->
            PowStepCopy("هیچ دروازه MASQUE جواب نداد", text.substringAfter("(", "").substringBefore(")"))
        text.startsWith("Certificate refused during") || text.startsWith("This certificate was refused") ->
            PowStepCopy("گواهی وسط اسکن رد شد؛ گرفتن گواهی جدید")
        text.startsWith("Certificate refused") -> PowStepCopy("گواهی رد شد؛ گرفتن گواهی جدید")
        text.startsWith("Certificate ") -> PowStepCopy("این گواهی هم رد شد؛ گرفتن گواهی بعدی")
        text.startsWith("New certificate saved") -> PowStepCopy("گواهی جدید ذخیره شد؛ ادامه جستجو")
        text.startsWith("New certificate issued") -> PowStepCopy("گواهی جدید صادر شد؛ امتحان دوباره دروازه‌ها")
        text.startsWith("Could not refresh the MASQUE certificate") -> PowStepCopy("تمدید گواهی MASQUE نشد")
        text.startsWith("Tunnel did not stay up") -> PowStepCopy(
            "تونل روی این آدرس پایدار نماند؛ اسکن دوباره",
            text.removePrefix("Tunnel did not stay up on ").substringBefore(". "),
        )
        text.startsWith("UDP/1701 did not answer, trying TCP") -> PowStepCopy("UDP/1701 جواب نداد؛ امتحان TCP")
        text.startsWith("UDP/1701 did not answer") -> PowStepCopy("UDP/1701 جواب نداد")
        else -> PowStepCopy(PowStatusCopy.errorHint(true, text) ?: text)
    }
}

@Composable
internal fun FeatureCard(accent: Color, compact: Boolean, modifier: Modifier = Modifier) {
    // Liquid Glass (TipsTopNetwork): large 24-26dp corners, translucent
    // glass fill over the palette surface and a light gradient border.
    // Colors come from palette tokens, so Neon/Solaris degrade gracefully.
    val shape = RoundedCornerShape(if (compact) 24.dp else 26.dp)
    // Single design: feature icons are one uniform brand blue.
    val secureTint = TipsTopBrandColors.Blue
    val fastTint = TipsTopBrandColors.Blue
    val stableTint = TipsTopBrandColors.Blue
    Row(
        modifier = modifier
            .height(if (compact) 92.dp else 102.dp)
            .shadow(
                elevation = 12.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.45f),
                spotColor = Color.Black.copy(alpha = 0.55f),
            )
            .background(UacColors.Surface.copy(alpha = 0.77f), shape)
            .background(UacColors.GlassFill, shape)
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        UacColors.TextPrimary.copy(alpha = 0.32f),
                        UacColors.DisconnectedBlue.copy(alpha = 0.26f),
                        UacColors.CardBorder,
                    ),
                ),
                shape,
            )
            .padding(horizontal = 5.dp, vertical = if (compact) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FeatureItem(
            Icons.Outlined.VerifiedUser,
            homeText("Secure", "امن"),
            homeText("Encrypted", "رمزگذاری‌شده"),
            secureTint,
            compact,
            Modifier.weight(1f),
        )
        FeatureDivider()
        FeatureItem(
            Icons.Rounded.Bolt,
            homeText("Fast", "سریع"),
            homeText("Optimized", "بهینه"),
            fastTint,
            compact,
            Modifier.weight(1f),
        )
        FeatureDivider()
        FeatureItem(
            Icons.Rounded.Wifi,
            homeText("Stable", "پایدار"),
            homeText("Reliable", "قابل‌اعتماد"),
            stableTint,
            compact,
            Modifier.weight(1f),
        )
    }
}

@Composable
private fun FeatureItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    compact: Boolean,
    modifier: Modifier,
) {
    val localizedFont = homeLocalizedFont()
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(if (compact) 21.dp else 23.dp),
        )
        Spacer(Modifier.height(if (compact) 3.dp else 4.dp))
        Text(
            text = title,
            color = UacColors.TextPrimary,
            fontSize = if (compact) 12.sp else 12.5.sp,
            lineHeight = if (compact) 16.sp else 17.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = localizedFont,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            color = UacColors.TextSecondary,
            fontSize = if (compact) 10.5.sp else 11.sp,
            lineHeight = if (compact) 15.sp else 16.sp,
            fontWeight = FontWeight.Normal,
            fontFamily = localizedFont,
        )
    }
}

@Composable
private fun FeatureDivider() {
    Box(
        modifier = Modifier
            .fillMaxHeight(0.68f)
            .width(1.dp)
            .background(UacColors.Divider),
    )
}
