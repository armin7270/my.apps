package com.tipstopnetwork.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.tipstopnetwork.desktop.store.AppStore
import com.tipstopnetwork.desktop.theme.TipsTopTheme
import com.tipstopnetwork.desktop.ui.App
import com.tipstopnetwork.desktop.ui.ConnectionManager

/**
 * TipsTopNetwork for Windows — v2.
 *
 * Full-parity desktop client: all 7 Android engines run as bundled core
 * processes (xray.exe, tor.exe, geph5-client.exe, foxybox.exe) behind the
 * Windows system proxy, with the Android app's Hiddify brand-blue design.
 */
fun main() = application {
    val windowState = rememberWindowState(width = 980.dp, height = 720.dp)
    Window(
        onCloseRequest = {
            ConnectionManager.shutdown()
            exitApplication()
        },
        title = "TipsTopNetwork",
        state = windowState,
    ) {
        var darkTheme by remember { mutableStateOf(AppStore.state.darkTheme) }
        TipsTopTheme(darkTheme = darkTheme) {
            App(
                darkTheme = darkTheme,
                onToggleTheme = {
                    darkTheme = !darkTheme
                    AppStore.update { it.copy(darkTheme = darkTheme) }
                },
            )
        }
    }
}
