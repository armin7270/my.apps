package com.tipstopnetwork.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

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
            .background(brush = fill, shape = shape)
            .border(width = 1.dp, brush = borderBrush, shape = shape)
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
        Text(text = text, color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}
