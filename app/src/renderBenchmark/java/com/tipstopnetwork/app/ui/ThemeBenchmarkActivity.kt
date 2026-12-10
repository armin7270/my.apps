package com.tipstopnetwork.app.ui

import android.os.Bundle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableFloatStateOf
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.ui.theme.AppTheme
import com.tipstopnetwork.app.ui.theme.AppThemeStore
import com.tipstopnetwork.app.ui.theme.UacColors
import com.tipstopnetwork.app.ui.theme.TipsTopNetworkTheme
import com.tipstopnetwork.app.ui.theme.colorsFor
import com.tipstopnetwork.app.ui.theme.styleTokens

/** Debug-only render fixture: exercises the real effects without starting a VPN. */
class ThemeBenchmarkActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val theme = AppTheme.valueOf(intent.getStringExtra("theme") ?: "HIDDIFY")
        val initialState = ConnectionState.valueOf(intent.getStringExtra("state") ?: "DISCONNECTED")
        val frozen = intent.getBooleanExtra("freeze", false)
        val effect = intent.getStringExtra("effect") ?: "full"
        require(effect in setOf("full", "comet", "reference", "sharp")) {
            "Full-reference comparison uses the archived comparison-benchmark.apk"
        }
        val fixedOrbit = intent.getFloatExtra("orbit", -1f)
        val fixedSweep = intent.getFloatExtra("sweep", 125f)
        val fixedFade = intent.getFloatExtra("fade", 1f)
        val noWave = intent.getBooleanExtra("no_wave", false)
        val stopAfterMs = intent.getIntExtra("stop_after_ms", 0)
        val stress = intent.getBooleanExtra("stress", false)
        AppThemeStore.get(this).set(theme)
        setContent {
            TipsTopNetworkTheme {
                CompositionLocalProvider(LocalHomePersian provides true) {
                    var state by remember { mutableStateOf(initialState) }
                    LaunchedEffect(Unit) {
                        if (stress) {
                            repeat(8) {
                                AppThemeStore.get(this@ThemeBenchmarkActivity).set(AppTheme.HIDDIFY)
                                state = ConnectionState.CONNECTING
                                delay(450)
                                state = ConnectionState.CONNECTED
                                delay(400)
                                state = ConnectionState.DISCONNECTED
                                delay(150)
                            }
                        } else if (stopAfterMs > 0) {
                            delay(stopAfterMs.toLong())
                            state = ConnectionState.DISCONNECTED
                        }
                    }
                    val tokens = styleTokens()
                    val accent = colorsFor(state).accent
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                        tokens?.bgTop ?: UacColors.BackgroundTop,
                        tokens?.bgMid ?: UacColors.BackgroundMiddle,
                        tokens?.bgBottom ?: UacColors.BackgroundBottom,
                    )))) {
                        Box(Modifier.align(Alignment.Center)) {
                            // Single-design collapse: styleTokens() is always null now,
                            // so the fixture always renders the real ConnectButton.
                            ConnectButton(state, accent, 220.dp, {}, halo = 54.dp)
                        }
                        if (!noWave) AnimatedDottedWave(
                            accent = tokens?.waveStart ?: accent,
                            secondary = tokens?.waveEnd,
                            motionEnabled = !frozen,
                            glowBlurPx = tokens?.waveGlowBlur ?: 8f,
                            glowAlpha = tokens?.waveGlowAlpha ?: 0.72f,
                            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                .height((tokens?.waveHeight ?: 32f).dp),
                        )
                    }
                }
            }
        }
    }
}
