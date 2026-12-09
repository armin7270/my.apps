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
 * Aurora type scale (DESIGN.md): Rubik display/headline/title, body in
 * the platform default family (Open Sans approximated by Roboto).
 * Letter-spacing follows the design's em tracking — negative on
 * display, positive on labels. Applied ONLY when the style is AURORA;
 * label tracking must never reach Persian text (it breaks letter
 * joining), which is why body styles carry no tracking and no Rubik.
 */
private val AuroraTypography = Typography(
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

private val ClassicPalette = UacPalette(
    neon = false,
    backgroundTop = TipsTopBrandColors.Navy,
    backgroundMiddle = TipsTopBrandColors.NavyMiddle,
    backgroundBottom = TipsTopBrandColors.NavyBottom,
    surface = TipsTopBrandColors.NavySurface,
    disconnected = TipsTopBrandColors.Blue,
    connecting = TipsTopBrandColors.Cyan,
    connected = TipsTopBrandColors.Success,
    disconnecting = Color(0xFFFFB44A),
    error = Color(0xFFFF3344),
    textPrimary = TipsTopBrandColors.TextOnDark,
    textSecondary = TipsTopBrandColors.TextMutedOnDark,
    cardBorder = Color(0x20FFFFFF),
    divider = Color(0x24FFFFFF),
    buttonCenter = Color(0xFF16294D),
    buttonEdge = TipsTopBrandColors.Navy,
    buttonInnerRing = Color(0xFF3D6E99),
    neonMagenta = TipsTopBrandColors.NodeAccent,
    neonCyan = TipsTopBrandColors.Cyan,
    neonViolet = TipsTopBrandColors.Blue,
    settingsSurface = Color(0xE6101E42),
)

/**
 * HIDDIFY palette: Hiddify/v2rayNG-clean minimal dark style on the brand
 * palette. Near-solid deep navy (#0A1633) page, flat navy card surfaces with
 * subtle blue borders, and a single accent family — brand blue #2196F3 with
 * sky/cyan-blue tints for the other states. No pink, violet or lavender
 * anywhere. Dark variant; light mode uses [HiddifyLightPalette].
 */
private val HiddifyPalette = ClassicPalette.copy(
    backgroundTop = TipsTopBrandColors.Navy,
    backgroundMiddle = Color(0xFF0B1836),
    backgroundBottom = TipsTopBrandColors.NavyBottom,
    surface = TipsTopBrandColors.NavySurface,
    disconnected = TipsTopBrandColors.Blue,
    connecting = TipsTopBrandColors.Cyan,
    connected = TipsTopBrandColors.NodeAccent,
    disconnecting = Color(0xFF7FB2E5),
    textPrimary = TipsTopBrandColors.TextOnDark,
    textSecondary = TipsTopBrandColors.TextMutedOnDark,
    cardBorder = Color(0x2E42A5F5),
    divider = Color(0x1F42A5F5),
    buttonCenter = Color(0xFF14305C),
    buttonEdge = TipsTopBrandColors.Navy,
    buttonInnerRing = Color(0xFF3D6E99),
    neonMagenta = TipsTopBrandColors.NodeAccent,
    neonCyan = TipsTopBrandColors.Cyan,
    neonViolet = TipsTopBrandColors.Blue,
    settingsSurface = Color(0xE6101E42),
)

/**
 * HIDDIFY light palette: the light-mode counterpart of [HiddifyPalette].
 * Same clean, flat Hiddify look and single brand-blue accent family
 * (#2196F3), re-skinned on the brand light surfaces (white / light
 * blue-grey) with deep-navy text and brand-blue borders. Selected when the
 * persisted [ThemeMode] resolves to light and the style is HIDDIFY
 * (see [paletteFor]).
 */
private val HiddifyLightPalette = UacPalette(
    neon = false,
    light = true,
    backgroundTop = TipsTopBrandColors.LightTop,
    backgroundMiddle = TipsTopBrandColors.LightMiddle,
    backgroundBottom = TipsTopBrandColors.LightBottom,
    surface = TipsTopBrandColors.LightTop,
    disconnected = TipsTopBrandColors.Blue,
    connecting = TipsTopBrandColors.Cyan,
    connected = TipsTopBrandColors.SuccessLight,
    disconnecting = Color(0xFFFFB44A),
    error = Color(0xFFFF3344),
    textPrimary = TipsTopBrandColors.TextOnLight,
    textSecondary = TipsTopBrandColors.TextMutedOnLight,
    cardBorder = Color(0x2E2196F3),
    divider = Color(0x1F2196F3),
    buttonCenter = Color(0xFFFFFFFF),
    buttonEdge = TipsTopBrandColors.LightBottom,
    buttonInnerRing = Color(0xFF7FB2E5),
    neonMagenta = TipsTopBrandColors.Blue,
    neonCyan = TipsTopBrandColors.Cyan,
    neonViolet = TipsTopBrandColors.Blue,
    settingsSurface = Color(0xF2FFFFFF),
)

/**
 * Phase 3 light palette: the CLASSIC brand style re-skinned for light mode.
 * Same brand blue/cyan accents on white and light blue-grey surfaces, with
 * deep-navy text. Selected only when the persisted [ThemeMode] resolves to
 * light and the base style is CLASSIC (see [paletteFor]).
 */
private val LightPalette = UacPalette(
    neon = false,
    light = true,
    backgroundTop = TipsTopBrandColors.LightTop,
    backgroundMiddle = TipsTopBrandColors.LightMiddle,
    backgroundBottom = TipsTopBrandColors.LightBottom,
    surface = TipsTopBrandColors.LightTop,
    disconnected = TipsTopBrandColors.Blue,
    connecting = TipsTopBrandColors.Cyan,
    connected = TipsTopBrandColors.SuccessLight,
    disconnecting = Color(0xFFFFB44A),
    error = Color(0xFFFF3344),
    textPrimary = TipsTopBrandColors.TextOnLight,
    textSecondary = TipsTopBrandColors.TextMutedOnLight,
    cardBorder = Color(0x1F0A1633),
    divider = Color(0x140A1633),
    buttonCenter = Color(0xFFFFFFFF),
    buttonEdge = TipsTopBrandColors.LightBottom,
    buttonInnerRing = Color(0xFF7FB2E5),
    neonMagenta = TipsTopBrandColors.NodeAccent,
    neonCyan = TipsTopBrandColors.Cyan,
    neonViolet = TipsTopBrandColors.Blue,
    settingsSurface = Color(0xF2FFFFFF),
)

/**
 * VIVID palette (redesign): colorful, youthful gradient style.
 * A soft lavender -> sky -> pink gradient page over white surfaces, with
 * saturated indigo/violet/cyan accents. It is a light palette (dark text),
 * selected as the default style; it stays light in every mode.
 */
private val VividPalette = UacPalette(
    neon = false,
    light = true,
    backgroundTop = Color(0xFFF5F3FF),
    backgroundMiddle = Color(0xFFE0F2FE),
    backgroundBottom = Color(0xFFFCE7F3),
    surface = Color(0xFFFFFFFF),
    disconnected = Color(0xFF4F46E5),
    connecting = Color(0xFF06B6D4),
    connected = Color(0xFF10B981),
    disconnecting = Color(0xFFF59E0B),
    error = Color(0xFFF43F5E),
    textPrimary = Color(0xFF1E1B4B),
    textSecondary = Color(0xFF5B5B7A),
    cardBorder = Color(0x2E8B5CF6),
    divider = Color(0x1A4F46E5),
    buttonCenter = Color(0xFFFFFFFF),
    buttonEdge = Color(0xFFEDE9FE),
    buttonInnerRing = Color(0xFFA78BFA),
    neonMagenta = Color(0xFFEC4899),
    neonCyan = Color(0xFF06B6D4),
    neonViolet = Color(0xFF8B5CF6),
    settingsSurface = Color(0xF2FFFFFF),
)

/**
 * AURORA palette (Stitch design): Liquid-Glass + Material 3 fusion.
 * Deep-navy page with soft aurora blobs behind translucent navy glass
 * panels; brand blue #2196F3 anchor with violet/teal/coral accents.
 * Note: the connected state glows teal (#00DAF3) in this design, not
 * green — scoped to this palette only. Light mode uses
 * [AuroraLightPalette]; both are returned early from [paletteFor] so
 * custom Neon tokens can never override the glass alpha fills.
 */
private val AuroraPalette = UacPalette(
    neon = false,
    backgroundTop = TipsTopBrandColors.AuroraNavy,
    backgroundMiddle = TipsTopBrandColors.AuroraGlassBase,
    backgroundBottom = TipsTopBrandColors.AuroraNavyLowest,
    surface = TipsTopBrandColors.AuroraSurface,
    disconnected = TipsTopBrandColors.Blue,
    connecting = TipsTopBrandColors.AuroraTeal,
    connected = TipsTopBrandColors.AuroraTeal,
    disconnecting = Color(0xFFFFB44A),
    error = TipsTopBrandColors.AuroraError,
    textPrimary = TipsTopBrandColors.AuroraText,
    textSecondary = TipsTopBrandColors.AuroraTextMuted,
    cardBorder = Color(0x3DFFFFFF),
    divider = Color(0xFF404752),
    buttonCenter = TipsTopBrandColors.AuroraGlassDark,
    buttonEdge = TipsTopBrandColors.AuroraNavyLowest,
    buttonInnerRing = Color(0xFF9ECAFF),
    neonMagenta = TipsTopBrandColors.AuroraCoral,
    neonCyan = TipsTopBrandColors.AuroraTeal,
    neonViolet = TipsTopBrandColors.AuroraViolet,
    settingsSurface = TipsTopBrandColors.AuroraSettingsDark,
    glassFill = TipsTopBrandColors.AuroraGlassDark,
)

/**
 * AURORA light palette: white frosted glass over a pale pastel aurora
 * gradient (#F0F7FF -> #F5F3FF -> #ECFEFF). Text is deep navy
 * (on-primary-fixed family); the bright teal is kept for glow only and
 * the connected state uses the darker tertiary-container teal so it
 * stays legible on white.
 */
private val AuroraLightPalette = UacPalette(
    neon = false,
    light = true,
    backgroundTop = TipsTopBrandColors.AuroraLightTop,
    backgroundMiddle = TipsTopBrandColors.AuroraLightMiddle,
    backgroundBottom = TipsTopBrandColors.AuroraLightBottom,
    surface = Color.White,
    disconnected = TipsTopBrandColors.Blue,
    connecting = TipsTopBrandColors.AuroraTeal,
    connected = TipsTopBrandColors.AuroraTealDeep,
    disconnecting = Color(0xFFFFB44A),
    error = TipsTopBrandColors.AuroraErrorLight,
    textPrimary = TipsTopBrandColors.AuroraTextOnLight,
    textSecondary = TipsTopBrandColors.AuroraTextMutedOnLight,
    cardBorder = Color(0xD9FFFFFF),
    divider = Color(0x1F001D36),
    buttonCenter = Color(0xBFFFFFFF),
    buttonEdge = TipsTopBrandColors.AuroraLightBottom,
    buttonInnerRing = TipsTopBrandColors.Blue,
    neonMagenta = TipsTopBrandColors.AuroraRose,
    neonCyan = TipsTopBrandColors.AuroraTeal,
    neonViolet = TipsTopBrandColors.AuroraVioletLight,
    settingsSurface = TipsTopBrandColors.AuroraSettingsLight,
    glassFill = TipsTopBrandColors.AuroraGlassLight,
)

/**
 * ORBITAL GLASS palettes (Stitch Concept A, chosen 2026-12-09): the Liquid
 * Glass design system tokens verbatim — state colors connected #00E0B4,
 * connecting #FFBA4B, disconnected #9A7B86; glass fills white 8% (dark) /
 * 68% (light); navy containers #0F1A37 / #1B284B.
 */
private val OrbitalPalette = UacPalette(
    neon = false,
    backgroundTop = Color(0xFF06122F),
    backgroundMiddle = Color(0xFF0F1A37),
    backgroundBottom = Color(0xFF040C22),
    surface = Color(0xFF0F1A37),
    disconnected = Color(0xFF9A7B86),
    connecting = Color(0xFFFFBA4B),
    connected = Color(0xFF00E0B4),
    disconnecting = Color(0xFFFFBA4B),
    error = Color(0xFFFF897D),
    textPrimary = Color(0xFFEEF0FF),
    textSecondary = Color(0xFFBBC5EB),
    cardBorder = Color(0x47FFFFFF),
    divider = Color(0xFF3B4665),
    buttonCenter = Color(0xFF0F1A37),
    buttonEdge = Color(0xFF040C22),
    buttonInnerRing = Color(0xFF63B0FF),
    neonMagenta = Color(0xFFFF7EB3),
    neonCyan = Color(0xFF00DAF3),
    neonViolet = Color(0xFFB39CFF),
    settingsSurface = Color(0xF20F1A37),
    glassFill = Color(0x14FFFFFF),
)

private val OrbitalLightPalette = UacPalette(
    neon = false,
    light = true,
    backgroundTop = Color(0xFFEFF5FF),
    backgroundMiddle = Color(0xFFF5F9FF),
    backgroundBottom = Color(0xFFDCE6F8),
    surface = Color.White,
    disconnected = Color(0xFF9A7B86),
    connecting = Color(0xFFDD8A00),
    connected = Color(0xFF009E7E),
    disconnecting = Color(0xFFDD8A00),
    error = Color(0xFFBA1A1A),
    textPrimary = Color(0xFF0F1A37),
    textSecondary = Color(0xFF3B4665),
    cardBorder = Color(0xD9FFFFFF),
    divider = Color(0xFFBBC5EB),
    buttonCenter = Color(0xBFFFFFFF),
    buttonEdge = Color(0xFFDCE6F8),
    buttonInnerRing = Color(0xFF0061A4),
    neonMagenta = Color(0xFFFF7EB3),
    neonCyan = Color(0xFF00DAF3),
    neonViolet = Color(0xFF4F00D0),
    settingsSurface = Color(0xF2FFFFFF),
    glassFill = Color(0xADFFFFFF),
)

private val NeonPalette = UacPalette(
    neon = true,
    backgroundTop = Color(0xFF07010F),
    backgroundMiddle = Color(0xFF0E0420),
    backgroundBottom = Color(0xFF160628),
    surface = Color(0xFF1A0B2E),
    disconnected = Color(0xFF8B7CFF),
    connecting = Color(0xFF22E7FF),
    connected = Color(0xFFFF2BD6),
    disconnecting = Color(0xFFC084FC),
    error = Color(0xFFFF4D6A),
    textPrimary = Color(0xFFFFFFFF),
    textSecondary = Color(0xFFA894C4),
    cardBorder = Color(0x8CFF2BD6),
    divider = Color(0x33FFFFFF),
    buttonCenter = Color(0xFF12081C),
    buttonEdge = Color(0xFF07010F),
    buttonInnerRing = Color(0xFF3A2458),
    neonMagenta = Color(0xFFFF2BD6),
    neonCyan = Color(0xFF22E7FF),
    neonViolet = Color(0xFF9B5CFF),
    settingsSurface = Color(0xE6140824),
)

private val SolarisPalette = NeonPalette.copy(
    backgroundTop = Color(0xF7050217),
    backgroundMiddle = Color(0xFF070F33),
    backgroundBottom = Color(0xFF0D0E15),
    surface = Color(0xFF10142E),
    disconnected = Color(0xFF90C8F8),
    connecting = Color(0xFF90C8F8),
    connected = Color(0xFFF06808),
    disconnecting = Color(0xFFE86810),
    textSecondary = Color(0xFFA894C4),
    cardBorder = Color(0x66F06808),
    buttonCenter = Color(0xFF12081C),
    buttonEdge = Color(0xFF070F33),
    neonMagenta = Color(0xFFF06808),
    neonCyan = Color(0xFF90C8F8),
    neonViolet = Color(0xFF90C8F8),
    settingsSurface = Color(0xE610142E),
)

internal fun Color.orDefault(default: Color): Color = if (isSpecified) this else default

internal fun paletteFor(theme: AppTheme, tokens: NeonTokens? = styleTokens(theme)): UacPalette {
    // Phase 3: light mode re-skins the CLASSIC style and the default HIDDIFY
    // style. Custom tokens never apply to either, so the light palettes are
    // returned as-is.
    if (theme == AppTheme.CLASSIC && UacThemeState.isLightEffective()) return LightPalette
    if (theme == AppTheme.HIDDIFY && UacThemeState.isLightEffective()) return HiddifyLightPalette
    // AURORA: early return in BOTH modes (before the custom-token block),
    // so user-saved Neon page colors can never replace the glass fills.
    if (theme == AppTheme.AURORA && UacThemeState.isLightEffective()) return AuroraLightPalette
    if (theme == AppTheme.AURORA) return AuroraPalette
    if (theme == AppTheme.ORBITAL && UacThemeState.isLightEffective()) return OrbitalLightPalette
    if (theme == AppTheme.ORBITAL) return OrbitalPalette
    // Aurora Vivid fusion: Vivid's own lavender -> sky -> pink colors,
    // with the matching Aurora palette's glass fill so every panel gets
    // the Aurora glass treatment. Early return like AURORA, so custom
    // Neon tokens can never touch it either.
    if (theme == AppTheme.VIVID) {
        val glass = if (UacThemeState.isLightEffective()) AuroraLightPalette.glassFill
        else AuroraPalette.glassFill
        return VividPalette.copy(glassFill = glass)
    }
    if (theme == AppTheme.HIDDIFY) return HiddifyPalette
    val base = when (theme) {
        AppTheme.CLASSIC -> ClassicPalette
        AppTheme.HIDDIFY -> HiddifyPalette
        AppTheme.NEON -> NeonPalette
        AppTheme.SOLARIS -> SolarisPalette
        AppTheme.VIVID -> VividPalette
        AppTheme.AURORA -> AuroraPalette
        AppTheme.ORBITAL -> OrbitalPalette
    }
    val custom = tokens?.pageColors ?: return base
    return base.copy(
        backgroundTop = custom.pageTop.orDefault(base.backgroundTop),
        backgroundMiddle = custom.pageMiddle.orDefault(base.backgroundMiddle),
        backgroundBottom = custom.pageBottom.orDefault(base.backgroundBottom),
        surface = custom.pageSurface.orDefault(base.surface),
        surfaceOverride = custom.pageSurface,
        settingsSurface = custom.settingsSurface.orDefault(base.settingsSurface),
        drawerSurface = custom.drawerSurface,
        textPrimary = custom.pageText.orDefault(base.textPrimary),
        textSecondary = custom.pageMutedText.orDefault(base.textSecondary),
        cardBorder = custom.pageBorder.orDefault(base.cardBorder),
        divider = custom.pageDivider.orDefault(base.divider),
        dividerOverride = custom.pageDivider,
        disconnected = custom.idleAccent.orDefault(base.disconnected),
        connecting = custom.connectingAccent.orDefault(base.connecting),
        connected = custom.connectedAccent.orDefault(base.connected),
        disconnecting = custom.disconnectingAccent.orDefault(base.disconnecting),
        error = custom.errorAccent.orDefault(base.error),
        neonMagenta = custom.pageAccent.orDefault(base.neonMagenta),
        neonCyan = custom.secondaryAccent.orDefault(base.neonCyan),
        neonViolet = custom.tertiaryAccent.orDefault(base.neonViolet),
    )
}

internal object UacThemeState {
    var theme by mutableStateOf(AppTheme.CLASSIC)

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
     * Liquid Glass overlay fill. A palette that specifies its own
     * [UacPalette.glassFill] (Aurora dark/light) wins; every other palette
     * keeps the shared constants: white/60 on light, white/10 on dark.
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
    // Aurora-only typography; every other style keeps the M3 default.
    val typography = if ((UacThemeState.theme == AppTheme.AURORA || UacThemeState.theme == AppTheme.VIVID || UacThemeState.theme == AppTheme.ORBITAL)) AuroraTypography else Typography()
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
