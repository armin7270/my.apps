package com.tipstopnetwork.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Page background for the single Hiddify-5-style design: a FLAT fill in
 * the palette background color (#0B1220 dark / #F6F8FB light — the
 * palette's top/middle/bottom stops are identical). The former aurora
 * gradient + animated blob layer is gone with the Aurora design.
 *
 * The signature (including the now-ignored [animate] and [vivid] flags)
 * is kept so existing callers keep compiling during the overhaul.
 */
@Composable
fun AuroraBackground(
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    vivid: Boolean = false,
) {
    Box(modifier = modifier.background(UacColors.BackgroundTop))
}
