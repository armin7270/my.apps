package com.tipstopnetwork.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tipstopnetwork.app.ui.theme.AppTheme
import com.tipstopnetwork.app.ui.theme.RubikFontFamily
import com.tipstopnetwork.app.ui.theme.TipsTopBrandColors
import com.tipstopnetwork.app.ui.theme.UacColors
import com.tipstopnetwork.app.ui.theme.UacThemeState
import com.tipstopnetwork.app.ui.theme.styleTokens
import com.tipstopnetwork.app.ui.theme.neonDp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeStore

internal val LocalDisplayedEngineMode = compositionLocalOf<EngineMode?> { null }

@Composable
internal fun rememberDisplayedEngineMode(): EngineMode {
    val context = LocalContext.current.applicationContext
    val engineStore = remember(context) { EngineModeStore.get(context) }
    val stored by engineStore.mode.collectAsStateWithLifecycle()
    return LocalDisplayedEngineMode.current ?: stored
}

internal fun engineSwitchTransition(): ContentTransform =
    fadeIn(tween(260, easing = FastOutSlowInEasing))
        .togetherWith(fadeOut(tween(180, easing = FastOutLinearInEasing)))

internal fun EngineMode.identityAccent(): Color {
    // HIDDIFY: every engine identity color stays inside the brand-blue
    // family (distinct sky/blue tints per engine, no multicolor accents).
    if (com.tipstopnetwork.app.ui.theme.UacThemeState.theme ==
        com.tipstopnetwork.app.ui.theme.AppTheme.HIDDIFY
    ) {
        return when (this) {
            EngineMode.XRAY_CF -> Color(0xFF7EE4FF)
            EngineMode.TOR_WEBTUNNEL -> Color(0xFF90CAF9)
            EngineMode.UAC_POW -> Color(0xFF4FC3F7)
            EngineMode.UAC_DIRECT -> Color(0xFF64B5F6)
            EngineMode.FALCON -> Color(0xFF40C4FF)
            EngineMode.FOXY_FIREFOX -> Color(0xFF42A5F5)
            EngineMode.WIREGUARD -> Color(0xFF2196F3)
            EngineMode.GEPH -> Color(0xFF29B6F6)
        }
    }
    return when (this) {
        EngineMode.XRAY_CF -> Color(0xFF7EE4FF)
        EngineMode.TOR_WEBTUNNEL -> Color(0xFFE0C4FF)
        EngineMode.UAC_POW -> Color(0xFF6FF6D0)
        EngineMode.UAC_DIRECT -> Color(0xFFFFC46B)
        EngineMode.FALCON -> Color(0xFFB388FF)
        EngineMode.FOXY_FIREFOX -> Color(0xFFFF9A5C)
        EngineMode.WIREGUARD -> Color(0xFFE85D63)
        EngineMode.GEPH -> Color(0xFF8FD16A)
    }
}

internal fun EngineMode.toHomeRemoteSlot(): HomeRemoteSlot = when (this) {
    EngineMode.XRAY_CF -> HomeRemoteSlot.EngineXray
    EngineMode.TOR_WEBTUNNEL -> HomeRemoteSlot.EngineTor
    EngineMode.UAC_POW -> HomeRemoteSlot.EnginePow
    EngineMode.UAC_DIRECT -> HomeRemoteSlot.EngineDirect
    EngineMode.FALCON -> HomeRemoteSlot.Other
    EngineMode.FOXY_FIREFOX -> HomeRemoteSlot.Other
    EngineMode.WIREGUARD -> HomeRemoteSlot.Other
    EngineMode.GEPH -> HomeRemoteSlot.Other
}

@Composable
internal fun EngineMode.switchContentDescription(): String = when (this) {
    EngineMode.XRAY_CF -> homeText("Cloudflare SNI engine", "موتور کلودفلر")
    EngineMode.TOR_WEBTUNNEL -> homeText("Tor engine", "موتور تور")
    EngineMode.UAC_POW -> homeText("PoW engine", "موتور PoW")
    EngineMode.UAC_DIRECT -> homeText("Direct engine", "موتور دایرکت")
    EngineMode.FALCON -> homeText("Falcon engine", "موتور فالکن")
    EngineMode.FOXY_FIREFOX -> homeText("Firefox VPN engine", "موتور Firefox VPN")
    EngineMode.WIREGUARD -> homeText("WireGuard engine", "موتور WireGuard")
    EngineMode.GEPH -> homeText("Geph engine", "موتور Geph")
}

private fun EngineMode.identityIcon(): ImageVector = when (this) {
    EngineMode.XRAY_CF -> XrayBoltIcon
    EngineMode.TOR_WEBTUNNEL -> TorOnionIcon
    EngineMode.UAC_POW -> PowHexIcon
    EngineMode.UAC_DIRECT -> DirectArrowIcon
    EngineMode.FALCON -> FalconBirdIcon
    EngineMode.FOXY_FIREFOX -> FoxyFoxIcon
    EngineMode.WIREGUARD -> WgKeyIcon
    EngineMode.GEPH -> GephGlobeIcon
}

private fun EngineMode.shortName(): String = when (this) {
    EngineMode.XRAY_CF -> "Xray"
    EngineMode.TOR_WEBTUNNEL -> "Tor"
    EngineMode.UAC_POW -> "PoW"
    EngineMode.UAC_DIRECT -> "Direct"
    EngineMode.FALCON -> "Falcon"
    EngineMode.FOXY_FIREFOX -> "Firefox"
    EngineMode.WIREGUARD -> "WireGuard"
    EngineMode.GEPH -> "Geph"
}

/**
 * Glassy vertical segmented control. A spring-driven indicator slides behind the active
 * engine, which grows to show icon + name; the others show only their icon.
 */
@Composable
internal fun EngineSwitchRail(
    selected: EngineMode,
    pending: EngineMode?,
    compact: Boolean,
    enabled: Boolean,
    onSelect: (EngineMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = pending ?: selected
    val visibleModes = EngineMode.entries
    val tuned = styleTokens()
    // Non-tuned (Classic/Vivid) rail widened from 46dp: at the old width the selected
    // engine's name — the only place the rail shows a name — was ellipsized
    // ("WireGua…"), so the engines could not be told apart by name.
    val width: Dp = if (tuned != null) neonDp(compact, 46f, 42f, tuned.railWidth) else if (compact) 52.dp else 56.dp
    val small: Dp = if (tuned != null) neonDp(compact, 38f, 34f, tuned.railItem) else if (compact) 34.dp else 38.dp
    val big: Dp = if (tuned != null) neonDp(compact, 56f, 50f, tuned.railItemOn) else if (compact) 50.dp else 56.dp
    val gap = tuned?.railGap?.dp ?: 4.dp
    val pad = tuned?.railPad?.dp ?: 4.dp
    val activeIndex = visibleModes.indexOf(active).coerceAtLeast(0)
    val spring = spring<Dp>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
    val indicatorY by animateDpAsState((small + gap) * activeIndex, spring, label = "engine-indicator-y")
    val accent by animateColorAsState(
        tuned?.railSelected ?: active.identityAccent(),
        tween(320),
        label = "engine-indicator-color",
    )
    val railShape = RoundedCornerShape(percent = tuned?.railCorner ?: 50)
    // Liquid Glass (TipsTopNetwork): the non-tuned (Classic) rail uses
    // translucent palette surfaces so it follows the light palette too;
    // tuned Neon/Solaris token fills are unchanged.
    // Aurora: the rail becomes true glass (palette glass fill) with a
    // specular top edge instead of the translucent surface fills.
    val auroraRail = tuned == null && (UacThemeState.theme == AppTheme.AURORA || UacThemeState.theme == AppTheme.VIVID)
    val railTop = tuned?.railFillTop ?: if (auroraRail) UacColors.GlassFill else UacColors.Surface.copy(alpha = 0.88f)
    val railBottom = tuned?.railFillBottom ?: if (auroraRail) UacColors.GlassFill else UacColors.BackgroundBottom.copy(alpha = 0.92f)
    val railEdge = tuned?.railBorderColor ?: if (auroraRail) {
        Color.White.copy(alpha = if (UacThemeState.palette.light) 0.85f else 0.24f)
    } else {
        UacColors.TextPrimary.copy(alpha = 0.28f)
    }
    Box(
        modifier = modifier
            .then(if (tuned != null && tuned.railAlpha != 1f) Modifier.graphicsLayer { alpha = tuned.railAlpha } else Modifier)
            .shadow(tuned?.railShadow?.dp ?: 16.dp, railShape, ambientColor = accent.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.4f))
            .clip(railShape)
            .background(Brush.verticalGradient(listOf(railTop, railBottom)))
            .border(
                tuned?.railBorder?.dp ?: 1.dp,
                Brush.verticalGradient(listOf(railEdge, accent.copy(alpha = 0.18f), Color.White.copy(alpha = 0.05f))),
                railShape,
            )
            .padding(pad),
    ) {
        // sliding indicator
        Box(
            modifier = Modifier
                .offset(y = indicatorY)
                .size(width - pad * 2, big)
                .drawBehind {
                    drawRoundRect(
                        brush = Brush.radialGradient(
                            listOf(accent.copy(alpha = 0.42f), accent.copy(alpha = 0.10f), Color.Transparent),
                            center = Offset(size.width / 2f, size.height * 0.38f),
                            radius = size.maxDimension * 0.75f,
                        ),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width / 2f),
                    )
                }
                .clip(RoundedCornerShape(percent = 50))
                .background(
                    if (auroraRail) {
                        // Aurora selected chip: brand-blue tinted glass.
                        Brush.verticalGradient(
                            listOf(
                                TipsTopBrandColors.Blue.copy(alpha = 0.32f),
                                TipsTopBrandColors.Blue.copy(alpha = 0.14f),
                            ),
                        )
                    } else {
                        Brush.verticalGradient(listOf(accent.copy(alpha = 0.30f), accent.copy(alpha = 0.12f)))
                    },
                )
                .then(
                    if (auroraRail) {
                        // Aurora selected chip: glowing gradient border
                        // (brand blue -> violet -> teal).
                        Modifier.border(
                            1.dp,
                            Brush.linearGradient(
                                listOf(
                                    TipsTopBrandColors.Blue,
                                    UacColors.NeonViolet,
                                    UacColors.NeonCyan,
                                ),
                            ),
                            RoundedCornerShape(percent = 50),
                        )
                    } else {
                        Modifier.border(1.dp, Color.White.copy(alpha = 0.30f), RoundedCornerShape(percent = 50))
                    },
                ),
        )
        Column(verticalArrangement = Arrangement.spacedBy(gap), horizontalAlignment = Alignment.CenterHorizontally) {
            visibleModes.forEach { mode ->
                EngineSwitchItem(
                    mode = mode,
                    selected = active == mode,
                    spinning = pending == mode,
                    enabled = enabled,
                    width = width - pad * 2,
                    height = if (active == mode) big else small,
                    onClick = { onSelect(mode) },
                )
            }
        }
    }
}

@Composable
private fun EngineSwitchItem(
    mode: EngineMode,
    selected: Boolean,
    spinning: Boolean,
    enabled: Boolean,
    width: Dp,
    height: Dp,
    onClick: () -> Unit,
) {
    val identity = mode.identityAccent()
    val h by animateDpAsState(height, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), label = "engine-item-h")
    val tint by animateColorAsState(
        when {
            selected -> Color.White
            com.tipstopnetwork.app.ui.theme.UacThemeState.isNeon ->
                styleTokens()!!.railSelected.copy(alpha = styleTokens()!!.railIdleAlpha)
            else -> identity.copy(alpha = 0.55f)
        },
        tween(260),
        label = "engine-item-tint",
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        if (pressed) 0.86f else 1f,
        spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium),
        label = "engine-item-press",
    )
    val scaling by remember(scale) { derivedStateOf { scale.value != 1f } }
    // Idle engine icons have no visible motion, so do not keep four clocks running.
    val spinDeg = if (spinning) {
        rememberInfiniteTransition(label = "engine-item-spin").animateFloat(
            0f, 360f, infiniteRepeatable(tween(1_100, easing = LinearEasing), RepeatMode.Restart),
            label = "engine-item-spin-deg",
        )
    } else null
    val description = mode.switchContentDescription()
    Column(
        modifier = Modifier
            .size(width, h)
            .then(if (scaling) Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value } else Modifier)
            .clip(RoundedCornerShape(percent = 50))
            .trackHomeSlot(mode.toHomeRemoteSlot())
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Tab, onClick = onClick)
            .keyboardFocusRing()
            .semantics(mergeDescendants = true) {
                contentDescription = description
                this.selected = selected
            },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Crossfade(targetState = selected, animationSpec = tween(260), label = "engine-item-icon") { sel ->
            Icon(
                imageVector = mode.identityIcon(),
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .size(
                        if (com.tipstopnetwork.app.ui.theme.UacThemeState.isNeon) {
                            neonDp(!sel, 22f, 20f, styleTokens()!!.railIcon)
                        } else if (sel) {
                            22.dp
                        } else {
                            20.dp
                        },
                    )
                    .then(if (spinDeg != null) Modifier.graphicsLayer { rotationZ = spinDeg.value } else Modifier),
            )
        }
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn(tween(220, delayMillis = 60)) + expandVertically(),
            exit = fadeOut(tween(120)) + shrinkVertically(),
        ) {
            Text(
                text = mode.shortName(),
                color = Color.White,
                // Engine names are Latin brand names in every locale, so
                // Rubik is safe here even in Persian UI.
                fontFamily = if ((UacThemeState.theme == AppTheme.AURORA || UacThemeState.theme == AppTheme.VIVID)) RubikFontFamily else null,
                fontSize = if (com.tipstopnetwork.app.ui.theme.UacThemeState.isNeon) styleTokens()!!.railLabelSize.sp else 9.5.sp,
                fontWeight = if (com.tipstopnetwork.app.ui.theme.UacThemeState.isNeon) {
                    FontWeight(styleTokens()!!.railLabelWeight)
                } else {
                    FontWeight.SemiBold
                },
                maxLines = 1,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

private fun strokeIcon(name: String, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit, vararg more: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        (listOf(block) + more).forEach { b ->
            path(
                fill = null,
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = b,
            )
        }
    }.build()

private val XrayBoltIcon: ImageVector by lazy {
    strokeIcon("Engine.XrayBolt", {
        moveTo(13.2f, 2.5f); lineTo(5f, 13.4f); lineTo(11.2f, 13.4f); lineTo(10.6f, 21.5f); lineTo(19f, 10.4f); lineTo(12.8f, 10.4f); close()
    }, {
        moveTo(3f, 6.5f); lineTo(5.2f, 7.4f)
    }, {
        moveTo(21f, 17.5f); lineTo(18.8f, 16.6f)
    })
}

private val TorOnionIcon: ImageVector by lazy {
    strokeIcon("Engine.TorOnion", {
        moveTo(12f, 6.2f)
        curveTo(17f, 7.6f, 19.6f, 11f, 19.6f, 14.5f)
        curveTo(19.6f, 18.6f, 16.2f, 21.5f, 12f, 21.5f)
        curveTo(7.8f, 21.5f, 4.4f, 18.6f, 4.4f, 14.5f)
        curveTo(4.4f, 11f, 7f, 7.6f, 12f, 6.2f)
        close()
    }, {
        moveTo(12f, 9.4f)
        curveTo(14.6f, 10.7f, 15.9f, 12.6f, 15.9f, 14.7f)
        curveTo(15.9f, 16.9f, 14.2f, 18.4f, 12f, 18.4f)
        curveTo(9.8f, 18.4f, 8.1f, 16.9f, 8.1f, 14.7f)
        curveTo(8.1f, 12.6f, 9.4f, 10.7f, 12f, 9.4f)
        close()
    }, {
        moveTo(12f, 12.6f); lineTo(12f, 15.4f)
    }, {
        moveTo(12f, 6.2f); curveTo(12f, 4.5f, 12.9f, 3.1f, 14.8f, 2.5f)
    })
}

private val PowHexIcon: ImageVector by lazy {
    strokeIcon("Engine.PowHex", {
        moveTo(12f, 2.5f); lineTo(20.2f, 7.2f); lineTo(20.2f, 16.8f); lineTo(12f, 21.5f); lineTo(3.8f, 16.8f); lineTo(3.8f, 7.2f); close()
    }, {
        moveTo(8.6f, 12.2f); lineTo(11f, 14.6f); lineTo(15.6f, 9.8f)
    })
}

private val WgKeyIcon: ImageVector by lazy {
    strokeIcon("Engine.WgKey", {
        moveTo(8.2f, 15.8f)
        curveTo(5.4f, 15.8f, 3.2f, 13.6f, 3.2f, 10.8f)
        curveTo(3.2f, 8f, 5.4f, 5.8f, 8.2f, 5.8f)
        curveTo(11f, 5.8f, 13.2f, 8f, 13.2f, 10.8f)
        curveTo(13.2f, 12.2f, 12.6f, 13.5f, 11.6f, 14.4f)
        lineTo(20.5f, 20.5f)
        close()
    }, {
        moveTo(16.8f, 16.8f); lineTo(19.8f, 13.8f)
    }, {
        moveTo(14.8f, 14.8f); lineTo(17.4f, 12.2f)
    }, {
        moveTo(8.2f, 10.8f); lineTo(8.2f, 10.9f)
    })
}

private val GephGlobeIcon: ImageVector by lazy {
    strokeIcon("Engine.GephGlobe", {
        moveTo(12f, 3f)
        curveTo(16.9f, 3f, 21f, 7.1f, 21f, 12f)
        curveTo(21f, 16.9f, 16.9f, 21f, 12f, 21f)
        curveTo(7.1f, 21f, 3f, 16.9f, 3f, 12f)
        curveTo(3f, 7.1f, 7.1f, 3f, 12f, 3f)
        close()
    }, {
        moveTo(3.2f, 12f); lineTo(20.8f, 12f)
    }, {
        moveTo(12f, 3f)
        curveTo(14.2f, 5.4f, 15.4f, 8.6f, 15.4f, 12f)
        curveTo(15.4f, 15.4f, 14.2f, 18.6f, 12f, 21f)
        curveTo(9.8f, 18.6f, 8.6f, 15.4f, 8.6f, 12f)
        curveTo(8.6f, 8.6f, 9.8f, 5.4f, 12f, 3f)
        close()
    })
}

private val FoxyFoxIcon: ImageVector by lazy {
    strokeIcon("Engine.FoxyFox", {
        // Fox head: two pointed ears, cheeks tapering to the chin.
        moveTo(4.5f, 3.5f); lineTo(9f, 6.5f); lineTo(15f, 6.5f); lineTo(19.5f, 3.5f)
        lineTo(19f, 11f); curveTo(18.6f, 15.5f, 15.8f, 18.6f, 12f, 20.5f)
        curveTo(8.2f, 18.6f, 5.4f, 15.5f, 5f, 11f); close()
    }, {
        moveTo(9.3f, 11.5f); lineTo(9.3f, 11.6f)
    }, {
        moveTo(14.7f, 11.5f); lineTo(14.7f, 11.6f)
    }, {
        moveTo(10.6f, 15.2f); lineTo(13.4f, 15.2f); lineTo(12f, 16.8f); close()
    })
}

private val FalconBirdIcon: ImageVector by lazy {
    strokeIcon("Engine.FalconBird", {
        // Falcon in a dive: swept-back wing, body tapering to the tail.
        moveTo(3f, 4f); curveTo(8f, 5.5f, 12.5f, 8.5f, 15.5f, 13f)
        curveTo(17f, 15.2f, 18.5f, 17.5f, 21f, 19f)
        curveTo(17.5f, 19.6f, 13.5f, 19.8f, 10f, 17.5f)
        curveTo(6.5f, 15.2f, 4f, 10.5f, 3f, 4f)
        close()
    }, {
        moveTo(10f, 17.5f); curveTo(9f, 19f, 8.6f, 20.2f, 8.5f, 21.5f)
    }, {
        moveTo(13.5f, 15.5f); lineTo(13.5f, 15.6f)
    })
}

private val DirectArrowIcon: ImageVector by lazy {
    strokeIcon("Engine.DirectArrow", {
        moveTo(4f, 12f); lineTo(19f, 12f)
    }, {
        moveTo(14f, 7f); lineTo(19f, 12f); lineTo(14f, 17f)
    }, {
        moveTo(7f, 8.5f); lineTo(9.5f, 8.5f)
    }, {
        moveTo(7f, 15.5f); lineTo(9.5f, 15.5f)
    })
}
