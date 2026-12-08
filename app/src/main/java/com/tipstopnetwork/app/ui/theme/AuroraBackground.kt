package com.tipstopnetwork.app.ui.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * Aurora page background (Stitch design): the palette's 3-stop vertical
 * gradient with four soft radial-gradient blobs floating over it —
 * brand blue top, violet upper-right, teal lower-left, coral bottom.
 *
 * The blobs are drawn once in a single [drawBehind] pass (they are
 * already soft gradients, which is what makes the translucent glass
 * panels above them read as frosted glass without any backdrop blur).
 * The slow 24s drift animates ONLY a [graphicsLayer] translation of the
 * blob layer, so it never triggers recomposition; with [animate] off
 * the layer is fully static.
 *
 * Blob colors come from the palette's neon slots on the dark palette
 * (coral/teal/violet design values); the light palette uses the
 * design's fixed pastel blob colors instead, because the palette's
 * light neon slots hold saturated icon-well tints.
 */
@Composable
fun AuroraBackground(
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    vivid: Boolean = false,
) {
    val light = UacThemeState.palette.light
    val blue = TipsTopBrandColors.Blue
    // Aurora Vivid fusion: the blobs take Vivid's lavender / sky / pink
    // hues (saturated forms of its page gradient) over the Vivid palette.
    val violet = if (vivid) Color(0xFFC4B5FD) else if (light) Color(0xFFDDD6FE) else UacColors.NeonViolet
    val teal = if (vivid) Color(0xFF7DD3FC) else if (light) Color(0xFFA7F3D0) else UacColors.NeonCyan
    val coral = if (vivid) Color(0xFFF9A8D4) else if (light) Color(0xFFFECDD3) else UacColors.NeonMagenta
    val sky = if (vivid) Color(0xFFA78BFA) else if (light) Color(0xFFBAE6FD) else blue
    val blueAlpha = if (light) 0.85f else 0.50f
    val violetAlpha = if (light) 0.80f else 0.45f
    val tealAlpha = if (light) 0.70f else 0.35f
    val coralAlpha = if (light) 0.55f else 0.30f

    val transition = if (animate) rememberInfiniteTransition(label = "aurora-drift") else null
    val still = remember { mutableFloatStateOf(0f) }
    val drift by transition?.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 24_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "aurora-drift-value",
    ) ?: still
    val density = LocalDensity.current
    val driftX = with(density) { 18.dp.toPx() }
    val driftY = with(density) { 12.dp.toPx() }

    Box(
        modifier = modifier.background(
            Brush.verticalGradient(
                listOf(
                    UacColors.BackgroundTop,
                    UacColors.BackgroundMiddle,
                    UacColors.BackgroundBottom,
                ),
            ),
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = drift * driftX
                    translationY = drift * driftY
                }
                .drawBehind {
                    val w = size.width
                    val h = size.height
                    fun blob(color: Color, alpha: Float, cx: Float, cy: Float, radius: Float) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(color.copy(alpha = alpha), color.copy(alpha = 0f)),
                                center = Offset(cx, cy),
                                radius = radius,
                            ),
                            center = Offset(cx, cy),
                            radius = radius,
                        )
                    }
                    // Blue Ø340 top, violet Ø320 @22% height, teal Ø300
                    // @bottom 18%, coral Ø220 bottom (design sizes scaled
                    // to the actual width).
                    blob(sky, blueAlpha, w * 0.25f, h * 0.05f, w * 0.44f)
                    blob(violet, violetAlpha, w * 0.85f, h * 0.24f, w * 0.41f)
                    blob(teal, tealAlpha, w * 0.15f, h * 0.80f, w * 0.38f)
                    blob(coral, coralAlpha, w * 0.85f, h * 0.97f, w * 0.28f)
                },
        )
    }
}
