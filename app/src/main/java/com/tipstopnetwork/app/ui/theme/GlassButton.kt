package com.tipstopnetwork.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Specular glass border from the Aurora design: a 135°-style linear
 * gradient, brightest at the top edge and fading down (white 24% -> 5% ->
 * 2% on dark; a strong white 85% edge on the light palette). Used by
 * [GlassSurface] and by components that draw their own glass chrome.
 */
@Composable
internal fun glassSpecularBorder(): Brush =
    if (UacThemeState.palette.light) {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.85f),
                Color.White.copy(alpha = 0.35f),
                Color.White.copy(alpha = 0.15f),
            ),
        )
    } else {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.24f),
                Color.White.copy(alpha = 0.05f),
                Color.White.copy(alpha = 0.02f),
            ),
        )
    }

/**
 * Frosted-glass panel (Aurora): the palette's translucent [UacColors]
 * glass fill over the aurora background, a 1dp specular border and a
 * soft deep shadow. There is deliberately NO backdrop blur — the aurora
 * blobs behind the panel are already soft radial gradients, so the
 * translucent fill reads as glass at zero per-card GPU cost.
 * [innerGlow] optionally tints the top of the panel (active states).
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(32.dp),
    fill: Color = UacColors.GlassFill,
    innerGlow: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit,
) {
    val light = UacThemeState.palette.light
    val shadowColor = Color(0xFF04091A)
    Box(
        modifier = modifier
            .shadow(
                elevation = 16.dp,
                shape = shape,
                ambientColor = shadowColor.copy(alpha = if (light) 0.10f else 0.45f),
                spotColor = shadowColor.copy(alpha = if (light) 0.16f else 0.65f),
            )
            .clip(shape)
            .background(fill, shape)
            .then(
                if (innerGlow.isSpecified) {
                    Modifier.background(
                        Brush.verticalGradient(
                            listOf(innerGlow, Color.Transparent),
                        ),
                        shape,
                    )
                } else {
                    Modifier
                },
            )
            .border(width = 1.dp, brush = glassSpecularBorder(), shape = shape),
        content = content,
    )
}

/**
 * Liquid Glass design language (TipsTopNetwork, Phase 2):
 * fully rounded, translucent and glossy controls inspired by iOS Liquid Glass.
 * - Pill shape (50% corner radius)
 * - Semi-transparent gradient fill: brand blue -> cyan, with alpha so the
 *   deep-navy background subtly shows through (no backdrop-blur dependency)
 * - Subtle light gradient border (bright at the top, fading down)
 * - Soft shadow/elevation and white content
 *
 * Reusable pill button for primary actions. The circular home connect disc
 * in HomeComponents.kt applies the same glass treatment inline, because it
 * is a custom Canvas disc rather than a pill button.
 */
@Composable
fun TipsTopGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(percent = 50)
    val aurora = (UacThemeState.theme == AppTheme.AURORA || UacThemeState.theme == AppTheme.VIVID || UacThemeState.theme == AppTheme.ORBITAL)
    // Liquid Glass: translucent blue -> cyan gradient fill.
    val fill = Brush.linearGradient(
        listOf(
            TipsTopBrandColors.Blue.copy(alpha = 0.82f),
            TipsTopBrandColors.Cyan.copy(alpha = 0.82f),
        ),
    )
    // Liquid Glass: light gradient border, brightest at the top edge.
    val borderBrush = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = 0.55f),
            TipsTopBrandColors.NodeAccent.copy(alpha = 0.35f),
            Color.White.copy(alpha = 0.10f),
        ),
    )
    Box(
        modifier = modifier
            .shadow(elevation = 12.dp, shape = shape)
            .clip(shape)
            // Aurora: true glass fill + specular border instead of the
            // blue -> cyan gradient fill; other themes are unchanged.
            .then(
                if (aurora) {
                    Modifier
                        .background(color = UacColors.GlassFill, shape = shape)
                        .border(width = 1.dp, brush = glassSpecularBorder(), shape = shape)
                } else {
                    Modifier
                        .background(brush = fill, shape = shape)
                        .border(width = 1.dp, brush = borderBrush, shape = shape)
                },
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            content = content,
        )
    }
}

/** Text convenience overload of [TipsTopGlassButton]. */
@Composable
fun TipsTopGlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TipsTopGlassButton(onClick = onClick, modifier = modifier, enabled = enabled) {
        Text(
            text = text,
            // Aurora glass is light in light mode: white text would vanish,
            // so the label follows the palette text color there.
            color = if ((UacThemeState.theme == AppTheme.AURORA || UacThemeState.theme == AppTheme.VIVID || UacThemeState.theme == AppTheme.ORBITAL)) UacColors.TextPrimary else Color.White,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
