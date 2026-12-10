package com.tipstopnetwork.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.tipstopnetwork.app.R
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.ui.ProvideFixedFontScale

/**
 * Rubik (Google Fonts, OFL) — the Aurora design's display font, bundled
 * like Vazirmatn. Static instances instanced from the official variable
 * font. Rubik has no Arabic glyphs: Persian text keeps winning through
 * the per-text Vazirmatn overrides (homeLocalizedFont), never through
 * this family.
 */
internal val RubikFontFamily = FontFamily(
    Font(R.font.rubik_regular, FontWeight.Normal),
    Font(R.font.rubik_medium, FontWeight.Medium),
    Font(R.font.rubik_semibold, FontWeight.SemiBold),
    Font(R.font.rubik_bold, FontWeight.Bold),
)

/**
 * Reddit Mono (Google Fonts, OFL) — the Orbital Glass design's telemetry
 * face for IP addresses, session timers and ping values (tabular digits).
 * Latin/digits only; never applied to Persian text.
 */
internal val TelemetryMonoFamily = FontFamily(
    Font(R.font.reddit_mono_regular, FontWeight.Normal),
    Font(R.font.reddit_mono_semibold, FontWeight.SemiBold),
    Font(R.font.reddit_mono_semibold, FontWeight.Bold),
)

/**
 * App type scale: Rubik display/headline/title, body in the platform
 * default family (Open Sans approximated by Roboto). Letter-spacing
 * follows the design's em tracking — negative on display, positive on
 * labels. Applied unconditionally for the single HIDDIFY design;
 * label tracking must never reach Persian text (it breaks letter
 * joining), which is why body styles carry no tracking and no Rubik.
 */
private val AppTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = RubikFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.64).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = RubikFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.24).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = RubikFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = RubikFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(
        fontFamily = RubikFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.28.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = RubikFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.36.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = RubikFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.44.sp,
    ),
)

internal data class UacPalette(
    val neon: Boolean,
    val backgroundTop: Color,
    val backgroundMiddle: Color,
    val backgroundBottom: Color,
    val surface: Color,
    val disconnected: Color,
    val connecting: Color,
    val connected: Color,
    val disconnecting: Color,
    val error: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val cardBorder: Color,
    val divider: Color,
    val buttonCenter: Color,
    val buttonEdge: Color,
    val buttonInnerRing: Color,
    val neonMagenta: Color,
    val neonCyan: Color,
    val neonViolet: Color,
    val settingsSurface: Color,
    val drawerSurface: Color = Color.Unspecified,
    val surfaceOverride: Color = Color.Unspecified,
    val dividerOverride: Color = Color.Unspecified,
    /** True only for the Phase 3 light palette; drives the Material light scheme. */
    val light: Boolean = false,
    /**
     * Palette-driven translucent glass fill (Aurora). When specified,
     * [UacColors.GlassFill] returns this instead of the shared white-alpha
     * constants; every existing palette leaves it [Color.Unspecified] and
     * keeps the previous behavior.
     */
    val glassFill: Color = Color.Unspecified,
)

/**
 * TipsTopNetwork brand palette (Phase 2, from the final app icon:
 * blue peak ribbons with glowing network nodes on deep navy).
 * These constants are the single source of truth for brand colors;
 * the default (Classic) palette and the Liquid Glass components use them.
 */
object TipsTopBrandColors {
    val Blue = Color(0xFF2196F3) // primary electric blue
    val Cyan = Color(0xFF22D3EE) // gradient / connecting accent
    val Navy = Color(0xFF0A1633) // deep navy background
    val NavyMiddle = Color(0xFF0D1B3E) // background gradient middle
    val NavyBottom = Color(0xFF081226) // background gradient bottom
    val NavySurface = Color(0xFF101E42) // surface navy
    val NodeAccent = Color(0xFF67E8F9) // glowing node accent
    val Success = Color(0xFF34D399) // connected green
    val TextOnDark = Color(0xFFF1F5F9) // primary text on dark
    val TextMutedOnDark = Color(0xFF9FB3C8) // secondary text on dark
    val GlassSurface = Color(0x1AFFFFFF) // white/10 translucent glass fill

    // Phase 3 light-mode brand values (used by LightPalette below).
    val LightTop = Color(0xFFFFFFFF) // white background top
    val LightMiddle = Color(0xFFEEF4FB) // very light blue-grey gradient middle
    val LightBottom = Color(0xFFE2EBF7) // light blue gradient bottom
    val LightSurfaceAlt = Color(0xFFF4F8FD) // alternate light surface
    val SuccessLight = Color(0xFF10B981) // connected green on light
    val TextOnLight = Color(0xFF0A1633) // deep navy primary text on light
    val TextMutedOnLight = Color(0xFF4A6076) // secondary text on light
    val GlassSurfaceLight = Color(0x99FFFFFF) // white/60 translucent glass fill on light

    // Aurora (Stitch design export, DESIGN.md tokens + screen CSS).
    val AuroraNavy = Color(0xFF06122F) // background / surface token
    val AuroraGlassBase = Color(0xFF0C1A3E) // glass base hue, background middle
    val AuroraNavyLowest = Color(0xFF020C29) // surface-container-lowest
    val AuroraSurface = Color(0xFF131E3C) // surface-container (opaque fallback)
    val AuroraTeal = Color(0xFF00DAF3) // tertiary
    val AuroraTealDeep = Color(0xFF00A1B4) // tertiary-container (light connected)
    val AuroraViolet = Color(0xFF5203D5) // secondary-container
    val AuroraCoral = Color(0xFFFF7EB3) // coral blob (screen CSS value)
    val AuroraText = Color(0xFFDAE2FF) // on-surface
    val AuroraTextMuted = Color(0xFFBFC7D4) // on-surface-variant
    val AuroraError = Color(0xFFFFB4AB) // error token
    val AuroraGlassDark = Color(0x8F0C1A3E) // navy @ 56% (.glass-panel dark)
    val AuroraSettingsDark = Color(0xD90C1A3E) // navy @ 85%
    val AuroraLightTop = Color(0xFFF0F7FF) // light page gradient stop 0
    val AuroraLightMiddle = Color(0xFFF5F3FF) // light page gradient stop 50%
    val AuroraLightBottom = Color(0xFFECFEFF) // light page gradient stop 100%
    val AuroraTextOnLight = Color(0xFF001D36) // on-primary-fixed
    val AuroraTextMutedOnLight = Color(0xFF00497D) // on-primary-fixed-variant
    val AuroraGlassLight = Color(0x9EFFFFFF) // white @ 62% (.glass-panel light)
    val AuroraSettingsLight = Color(0xD9FFFFFF) // white @ 85%
    val AuroraErrorLight = Color(0xFFBA1A1A) // M3 light error (design ships none)
    val AuroraRose = Color(0xFFFECDD3) // light rose blob
    val AuroraVioletLight = Color(0xFF7C3AED) // light icon-well violet
}

/**
 * HIDDIFY single-design palette — DARK (Hiddify-5-style spec, 2026-12-10).
 * Flat deep-navy page (#0B1220 top/middle/bottom), flat surface cards
 * (#131C2E), one accent: brand blue #2196F3. State colors are reserved
 * for connection state only: connecting amber #F59E0B, connected green
 * #22C55E. No violet/coral anywhere; the palette's neon slots carry
 * brand-blue-family values because other code still reads them.
 */
private val HiddifyDarkPalette = UacPalette(
    neon = false,
    backgroundTop = Color(0xFF0B1220),
    backgroundMiddle = Color(0xFF0B1220),
    backgroundBottom = Color(0xFF0B1220),
    surface = Color(0xFF131C2E),
    disconnected = Color(0xFF2196F3),
    connecting = Color(0xFFF59E0B),
    connected = Color(0xFF22C55E),
    disconnecting = Color(0xFFFBBF24),
    error = Color(0xFFFF3344),
    textPrimary = Color(0xFFE8EEF7),
    textSecondary = Color(0xFF8CA3BF),
    cardBorder = Color(0x1AFFFFFF),
    divider = Color(0x14FFFFFF),
    buttonCenter = Color(0xFF131C2E),
    buttonEdge = Color(0xFF0B1220),
    buttonInnerRing = Color(0xFF33507A),
    neonMagenta = Color(0xFF2196F3),
    neonCyan = Color(0xFF42A5F5),
    neonViolet = Color(0xFF64B5F6),
    settingsSurface = Color(0xF2131C2E),
)

/**
 * HIDDIFY single-design palette — LIGHT. Flat #F6F8FB page, white
 * surfaces, deep-navy text, the same brand-blue accent and state colors
 * (connected uses the darker #16A34A green for legibility on white).
 * Borders are dark-navy at ~8% alpha. Selected when the persisted
 * [ThemeMode] resolves to light (see [paletteFor]).
 */
private val HiddifyLightPalette = UacPalette(
    neon = false,
    light = true,
    backgroundTop = Color(0xFFF6F8FB),
    backgroundMiddle = Color(0xFFF6F8FB),
    backgroundBottom = Color(0xFFF6F8FB),
    surface = Color(0xFFFFFFFF),
    disconnected = Color(0xFF2196F3),
    connecting = Color(0xFFF59E0B),
    connected = Color(0xFF16A34A),
    disconnecting = Color(0xFFD97706),
    error = Color(0xFFFF3344),
    textPrimary = Color(0xFF0E1A2B),
    textSecondary = Color(0xFF5B718C),
    cardBorder = Color(0x140E1A2B),
    divider = Color(0x0F0E1A2B),
    buttonCenter = Color(0xFFFFFFFF),
    buttonEdge = Color(0xFFF6F8FB),
    buttonInnerRing = Color(0xFF7FB2E5),
    neonMagenta = Color(0xFF2196F3),
    neonCyan = Color(0xFF42A5F5),
    neonViolet = Color(0xFF64B5F6),
    settingsSurface = Color(0xF2FFFFFF),
)

internal fun Color.orDefault(default: Color): Color = if (isSpecified) this else default

/**
 * The single-design palette: [AppTheme] has exactly one entry (HIDDIFY),
 * so this only resolves the Dark/Light mode. The [theme] parameter is
 * kept for source compatibility with existing callers. Custom Neon
 * tokens no longer exist as an input — the retired saved-theme
 * machinery is dormant and can never override these palettes.
 */
internal fun paletteFor(theme: AppTheme): UacPalette =
    if (UacThemeState.isLightEffective()) HiddifyLightPalette else HiddifyDarkPalette

internal object UacThemeState {
    var theme by mutableStateOf(AppTheme.HIDDIFY)

    /** Persisted light/dark mode, mirrored from [AppThemeStore] (Phase 3). */
    var mode by mutableStateOf(ThemeMode.DARK)

    /** Whether the system is in dark mode; fed by TipsTopNetworkTheme for SYSTEM mode. */
    var systemDark by mutableStateOf(true)

    fun isLightEffective(): Boolean = when (mode) {
        ThemeMode.LIGHT -> true
        ThemeMode.DARK -> false
        ThemeMode.SYSTEM -> !systemDark
    }

    val palette by derivedStateOf(structuralEqualityPolicy()) { paletteFor(theme) }
    val isNeon: Boolean get() = palette.neon
}

object UacColors {
    val BackgroundTop: Color get() = UacThemeState.palette.backgroundTop
    val BackgroundMiddle: Color get() = UacThemeState.palette.backgroundMiddle
    val BackgroundBottom: Color get() = UacThemeState.palette.backgroundBottom
    val Surface: Color get() = UacThemeState.palette.surface
    /**
     * Legacy translucent overlay fill. A palette that specifies its own
     * [UacPalette.glassFill] wins; the single-design palettes leave it
     * unspecified and keep the shared constants: white/60 on light,
     * white/10 on dark.
     */
    val GlassFill: Color
        get() = UacThemeState.palette.glassFill.takeIf { it.isSpecified }
            ?: if (UacThemeState.palette.light) TipsTopBrandColors.GlassSurfaceLight else TipsTopBrandColors.GlassSurface
    val SurfaceOverride: Color get() = UacThemeState.palette.surfaceOverride
    val DividerOverride: Color get() = UacThemeState.palette.dividerOverride
    val SettingsSurface: Color get() = UacThemeState.palette.settingsSurface
    val DrawerSurface: Color get() = UacThemeState.palette.drawerSurface
    val DisconnectedBlue: Color get() = UacThemeState.palette.disconnected
    val ConnectingCyan: Color get() = UacThemeState.palette.connecting
    val ConnectedGreen: Color get() = UacThemeState.palette.connected
    val DisconnectingAmber: Color get() = UacThemeState.palette.disconnecting
    val ErrorRed: Color get() = UacThemeState.palette.error
    val TextPrimary: Color get() = UacThemeState.palette.textPrimary
    val TextSecondary: Color get() = UacThemeState.palette.textSecondary
    val CardBorder: Color get() = UacThemeState.palette.cardBorder
    val Divider: Color get() = UacThemeState.palette.divider
    val ButtonCenter: Color get() = UacThemeState.palette.buttonCenter
    val ButtonEdge: Color get() = UacThemeState.palette.buttonEdge
    val ButtonInnerRing: Color get() = UacThemeState.palette.buttonInnerRing
    val NeonMagenta: Color get() = UacThemeState.palette.neonMagenta
    val NeonCyan: Color get() = UacThemeState.palette.neonCyan
    val NeonViolet: Color get() = UacThemeState.palette.neonViolet
}

data class UiStateColors(val accent: Color)

fun colorsFor(state: ConnectionState): UiStateColors = when (state) {
    ConnectionState.DISCONNECTED -> UiStateColors(UacColors.DisconnectedBlue)
    ConnectionState.CONNECTING -> UiStateColors(UacColors.ConnectingCyan)
    ConnectionState.CONNECTED -> UiStateColors(UacColors.ConnectedGreen)
    ConnectionState.DISCONNECTING -> UiStateColors(UacColors.DisconnectingAmber)
    ConnectionState.ERROR -> UiStateColors(UacColors.ErrorRed)
}

@Composable
fun TipsTopNetworkTheme(content: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    remember(context) { AppThemeStore.get(context) }
    // Feed the system dark-mode flag so ThemeMode.SYSTEM can resolve (Phase 3).
    UacThemeState.systemDark = isSystemInDarkTheme()
    val palette = UacThemeState.palette
    // Single design: the Rubik type scale applies unconditionally.
    val typography = AppTypography
    // Phase 3: light palette -> Material light scheme with the same brand accents.
    if (palette.light) {
        val lightScheme = lightColorScheme(
            primary = palette.disconnected,
            secondary = palette.connecting,
            tertiary = palette.neonMagenta,
            background = palette.backgroundTop,
            surface = palette.surface,
            onPrimary = Color.White,
            onSecondary = Color.White,
            onTertiary = palette.textPrimary,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary,
            onSurfaceVariant = palette.textSecondary,
            surfaceVariant = palette.settingsSurface,
            surfaceContainer = TipsTopBrandColors.LightSurfaceAlt,
            surfaceContainerHigh = TipsTopBrandColors.LightSurfaceAlt,
            outline = palette.cardBorder,
            outlineVariant = palette.divider,
            error = palette.error,
        )
        ProvideFixedFontScale {
            MaterialTheme(
                colorScheme = lightScheme,
                typography = typography,
                content = content,
            )
        }
        return
    }
    // TipsTopNetwork brand scheme: primary = brand blue, secondary = cyan,
    // tertiary = glowing node accent; background/surface = deep navy family.
    val scheme = darkColorScheme(
        primary = palette.disconnected,
        secondary = palette.connecting,
        tertiary = palette.neonMagenta,
        background = palette.backgroundTop,
        surface = palette.surface,
        onPrimary = Color.White,
        onSecondary = Color.White,
        onTertiary = palette.backgroundTop,
        onBackground = palette.textPrimary,
        onSurface = palette.textPrimary,
        onSurfaceVariant = palette.textSecondary,
        surfaceVariant = palette.settingsSurface,
        surfaceContainer = palette.surface,
        surfaceContainerHigh = palette.surface,
        outline = palette.cardBorder,
        outlineVariant = palette.divider,
        error = palette.error,
    )
    ProvideFixedFontScale {
        MaterialTheme(
            colorScheme = scheme,
            typography = typography,
            content = content,
        )
    }
}
