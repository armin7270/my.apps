package com.tipstopnetwork.app.ui.theme

import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Modifier

class ThemeTokenCodecTest {
    @Test
    fun storesAllThemeValuesAndRestoresBothBaseStyles() {
        val fieldNames = NeonTokens::class.java.declaredFields
            .filterNot { Modifier.isStatic(it.modifiers) }
            .map { it.name }.toSet()
        for (base in listOf(NeonTokens(), SolarisTokens)) {
            val custom = base.copy(
                bgTop = Color(0x804B326D),
                buttonScale = 1.175426f,
                titleWeight = 700,
                bgGlowFollowState = false,
            )
            val json = ThemeTokenCodec.encode(custom)
            assertEquals(fieldNames, json.keys().asSequence().toSet())
            assertEquals(custom, ThemeTokenCodec.decode(JSONObject(json.toString()), base))
        }
    }

    @Test
    fun missingValuesUseTheSavedThemesBaseDefaults() {
        val json = JSONObject().put("titleSize", 25.75)
        assertEquals(SolarisTokens.copy(titleSize = 25.75f), ThemeTokenCodec.decode(json, SolarisTokens))
    }

    @Test
    fun singleDesignPaletteIgnoresSavedPageColors() {
        // Single-design collapse: saved Neon page colors still round-trip
        // through the (dormant) codec, but paletteFor has exactly one
        // design and never applies them.
        val colors = PageThemeColors(
            pageSurface = Color(0xFF124A63),
            settingsSurface = Color(0x80452165),
            drawerSurface = Color.Transparent,
            connectedAccent = Color(0xFFFFAA33),
        )
        val custom = SolarisTokens.copy(pageColors = colors)
        val reopened = ThemeTokenCodec.decode(JSONObject(ThemeTokenCodec.encode(custom).toString()), SolarisTokens)
        assertEquals(colors, reopened.pageColors)
        UacThemeState.mode = ThemeMode.DARK
        val palette = paletteFor(AppTheme.HIDDIFY)
        assertEquals(Color(0xFF0B1220), palette.backgroundTop)
        assertEquals(Color(0xFF0B1220), palette.backgroundMiddle)
        assertEquals(Color(0xFF0B1220), palette.backgroundBottom)
        assertEquals(Color(0xFF131C2E), palette.surface)
        assertEquals(Color(0xFF2196F3), palette.disconnected)
        assertEquals(Color(0xFF22C55E), palette.connected)
        assertEquals(Color(0xFFE8EEF7), palette.textPrimary)
        assertEquals(Color(0xFF8CA3BF), palette.textSecondary)
    }
}
