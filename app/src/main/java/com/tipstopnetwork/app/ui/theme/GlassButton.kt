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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Flat border brush for the single Hiddify-5-style design: a solid
 * [UacColors.CardBorder] (no specular glass gradient anymore). Kept as
 * a [Brush] because existing components draw their own chrome with it.
 */
@Composable
internal fun glassSpecularBorder(): Brush =
    Brush.linearGradient(listOf(UacColors.CardBorder, UacColors.CardBorder))

/**
 * Flat panel (single design): a solid [UacColors.Surface] fill with a
 * 1dp [UacColors.CardBorder] border and a soft shadow — no glass, no
 * blur, no gradient glow. [fill] defaults to the surface color;
 * [innerGlow] is retained in the signature for caller compatibility
 * and is no longer rendered.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(32.dp),
    fill: Color = UacColors.Surface,
    innerGlow: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit,
) {
    val light = UacThemeState.palette.light
    val shadowColor = Color(0xFF04091A)
    Box(
        modifier = modifier
            .shadow(
                elevation = 8.dp,
                shape = shape,
                ambientColor = shadowColor.copy(alpha = if (light) 0.08f else 0.35f),
                spotColor = shadowColor.copy(alpha = if (light) 0.12f else 0.50f),
            )
            .clip(shape)
            .background(fill, shape)
            .border(width = 1.dp, color = UacColors.CardBorder, shape = shape),
        content = content,
    )
}

/**
 * Flat pill button (single design): fully rounded, solid
 * [UacColors.Surface] fill with a 1dp [UacColors.CardBorder] border and
 * a soft shadow. Replaces the former Liquid Glass gradient treatment;
 * the name and signatures are kept for existing callers.
 */
@Composable
fun TipsTopGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier = modifier
            .shadow(elevation = 6.dp, shape = shape)
            .clip(shape)
            .background(color = UacColors.Surface, shape = shape)
            .border(width = 1.dp, color = UacColors.CardBorder, shape = shape)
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
            color = UacColors.TextPrimary,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
