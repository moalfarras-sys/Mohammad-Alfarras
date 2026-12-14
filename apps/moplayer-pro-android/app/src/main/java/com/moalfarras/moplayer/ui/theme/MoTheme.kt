package com.moalfarras.moplayer.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.moalfarras.moplayer.core.Adaptive
import com.moalfarras.moplayer.domain.model.ThemePreset
import com.moalfarras.moplayer.domain.model.UiScale
import com.moalfarras.moplayerpro.R

// ─────────────────────────────────────────────────────────────────────────────
// PREMIUM FIERY GLASS — Warm Luxury Gold & Ember Palette
// ─────────────────────────────────────────────────────────────────────────────

/** Primary gold accent. */
val GlassChampagne = Color(0xFFF1CC83)
/** Default brand accent — Fiery Orange. */
val FieryOrange    = Color(0xFFFF9248)
/** Tertiary accent — Warm Amber */
val WarmAmber      = Color(0xFFFFC078)
/** Highlight accent — Ember Red/Rose */
val EmberRose      = Color(0xFFFF6B6B)
/** Luxury dark base */
val WarmEspresso   = Color(0xFF15100B)

// Legacy aliases for backward compat
val RoyalBlue   = FieryOrange
val NeonViolet  = WarmAmber
val LuxuryAmber = Color(0xFFFFD78A)

val MidnightBlack = Color(0xFF060509)
val DeepNavy      = Color(0xFF0E0C0D)
val MoSurface     = Color(0xFF12151D)
val MoSurfaceHigh = Color(0xFF202633)
val MoTextPrimary = Color(0xFFFBF9F4)
val MoTextMuted   = Color(0xFFD1D5DF)
val MoLiveRed     = Color(0xFFFF3B4D)
val MoSuccess     = Color(0xFF7FD98A)

data class AccentPreset(val value: Long, val color: Color, val label: String)

val MoAccentPresets = listOf(
    AccentPreset(0xFFFF9248L, FieryOrange, "Orange"),
    AccentPreset(0xFFF1CC83L, GlassChampagne, "Gold"),
    AccentPreset(0xFFFF3B4DL, MoLiveRed, "Red"),
    AccentPreset(0xFF34D399L, Color(0xFF34D399), "Green"),
    AccentPreset(0xFF4DA3FFL, Color(0xFF4DA3FF), "Blue"),
    AccentPreset(0xFF9B6BFFL, Color(0xFF9B6BFF), "Purple"),
)

// ─────────────────────────────────────────────────────────────────────────────
// DESIGN SYSTEM TOKENS — Spacing, Elevation, Radius, Motion
// ─────────────────────────────────────────────────────────────────────────────

/** Standardized spacing tokens for consistent padding/margins across components */
object MoSpacing {
    val xxs  = 2   // Micro gaps (between dots, inline)
    val xs   = 4   // Tight gaps (icon-to-text)
    val sm   = 8   // Small gaps (compact list items)
    val md   = 12  // Medium (standard content spacing)
    val lg   = 16  // Large (section spacing)
    val xl   = 20  // Extra (panel padding)
    val xxl  = 28  // Hero (screen edges)
    val xxxl = 40  // Maximum (TV margin)
}

/** Shadow/elevation tokens for layered depth effects */
object MoElevation {
    val none  = 0   // Flat elements
    val low   = 4   // Subtle hover/rest state
    val mid   = 12  // Cards, panels
    val high  = 24  // Modals, overlays
    val ultra = 40  // Floating control islands
}

/** Corner radius tokens for consistent rounding */
object MoRadius {
    val xs    = 6   // Tiny chips, tags
    val sm    = 10  // Buttons, input fields
    val md    = 16  // Cards, panels
    val lg    = 24  // Large panels, widgets
    val xl    = 28  // Control islands
    val pill  = 999 // Full pill shape (dock, capsules)
}

/** Motion duration/easing tokens */
object MoMotion {
    val instant   = 100  // Micro-interaction (press feedback)
    val fast      = 200  // Quick transitions (fade, slide)
    val standard  = 350  // Standard transitions (page, panel)
    val slow      = 600  // Deliberate animations (morph, expand)
    val ambient   = 3000 // Breathing/pulse ambient effects
    val stiffness = 340f // Spring stiffness for dock/button animations
    val damping   = 0.62f // Spring damping ratio
}

// Static instances of the bundled OFL fonts. Labeling the same variable-font file with
// several FontWeights does not select its wght axis on older Android; Manrope then
// rendered every requested weight at its default ExtraLight 200. Static 500/600/700
// instances keep TV text readable and deterministic on our full API 23+ range.
private val LatinFamily = FontFamily(
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold),
)
private val ArabicFamily = FontFamily(
    Font(R.font.cairo_medium, FontWeight.Medium),
    Font(R.font.cairo_semibold, FontWeight.SemiBold),
    Font(R.font.cairo_bold, FontWeight.Bold),
)
private val DisplayFamily = LatinFamily
private val BodyFamily = LatinFamily
private val ArabicDisplayFamily = ArabicFamily
private val ArabicBodyFamily = ArabicFamily

private fun colors(visuals: MoVisuals): ColorScheme = darkColorScheme(
    primary            = visuals.accent,
    secondary          = visuals.surfaceHigh,
    tertiary           = Color(0xFF2A1D15),
    background         = visuals.background,
    surface            = visuals.surface,
    surfaceVariant     = Color(0x22FFFFFF),
    onPrimary          = Color(0xFF0A0908),
    onSecondary        = MoTextPrimary,
    onBackground       = MoTextPrimary,
    onSurface          = MoTextPrimary,
    onSurfaceVariant   = MoTextMuted,
    outline            = visuals.line,
    error              = Color(0xFFFF4D6D),
)

/**
 * Material type scale factor. TVs report a 540dp short side, which the phone buckets treated as a
 * small phone (0.90) — that pushed body text to ~12.6sp and labels to ~9.9sp, unreadable from the
 * sofa. TVs therefore always use at least the full scale, normalized to the 960x540dp canvas so
 * hdpi boxes (1280x720dp) render text at the same physical size.
 */
internal fun typeScaleFor(isTv: Boolean, widthDp: Int, heightDp: Int): Float {
    if (isTv) return tvCanvasScale(widthDp, heightDp)
    val shortestDp = minOf(widthDp, heightDp)
    return when {
        shortestDp < 360 -> 0.76f
        shortestDp < 400 -> 0.80f
        shortestDp < 480 -> 0.84f
        shortestDp < 600 -> 0.90f
        shortestDp < 720 -> 0.96f
        else -> 1f
    }
}

private fun appTypography(scale: Float, arabic: Boolean, isTv: Boolean): Typography {
    val display = if (arabic) ArabicDisplayFamily else DisplayFamily
    val body = if (arabic) ArabicBodyFamily else BodyFamily
    // labelSmall is the smallest style in the app (badges, metadata); keep it at the 13sp TV floor.
    val labelSmallSize = (if (isTv) TV_MIN_SECONDARY_SP else 11f) * scale
    return Typography(
        displayLarge   = TextStyle(fontFamily = display, fontWeight = FontWeight.ExtraBold, fontSize = (52 * scale).sp, lineHeight = (56 * scale).sp),
        displayMedium  = TextStyle(fontFamily = display, fontWeight = FontWeight.ExtraBold, fontSize = (42 * scale).sp, lineHeight = (46 * scale).sp),
        displaySmall   = TextStyle(fontFamily = display, fontWeight = FontWeight.Bold,      fontSize = (36 * scale).sp, lineHeight = (44 * scale).sp),
        headlineLarge  = TextStyle(fontFamily = display, fontWeight = FontWeight.Bold,      fontSize = (34 * scale).sp, lineHeight = (38 * scale).sp),
        headlineMedium = TextStyle(fontFamily = display, fontWeight = FontWeight.Bold,      fontSize = (28 * scale).sp, lineHeight = (32 * scale).sp),
        headlineSmall  = TextStyle(fontFamily = display, fontWeight = FontWeight.Bold,      fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp),
        titleLarge     = TextStyle(fontFamily = display, fontWeight = FontWeight.Bold,      fontSize = (22 * scale).sp, lineHeight = (26 * scale).sp),
        titleMedium    = TextStyle(fontFamily = body,    fontWeight = FontWeight.SemiBold,  fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp),
        titleSmall     = TextStyle(fontFamily = body,    fontWeight = FontWeight.SemiBold,  fontSize = (16 * scale).sp, lineHeight = (24 * scale).sp),
        bodyLarge      = TextStyle(fontFamily = body,    fontWeight = FontWeight.Medium,    fontSize = (16 * scale).sp, lineHeight = (24 * scale).sp),
        bodyMedium     = TextStyle(fontFamily = body,    fontWeight = FontWeight.Medium,    fontSize = (14 * scale).sp, lineHeight = (21 * scale).sp),
        bodySmall      = TextStyle(fontFamily = body,    fontWeight = FontWeight.Medium,    fontSize = ((if (isTv) 13 else 12) * scale).sp, lineHeight = (20 * scale).sp),
        labelLarge     = TextStyle(fontFamily = body,    fontWeight = FontWeight.Bold,      fontSize = (15 * scale).sp, lineHeight = (18 * scale).sp),
        labelMedium    = TextStyle(fontFamily = body,    fontWeight = FontWeight.SemiBold,  fontSize = ((if (isTv) 14 else 13) * scale).sp, lineHeight = (19 * scale).sp),
        labelSmall     = TextStyle(fontFamily = body,    fontWeight = FontWeight.SemiBold,  fontSize = labelSmallSize.sp, lineHeight = (labelSmallSize + 3 * scale).sp),
    )
}

@Immutable
data class MoVisuals(
    /** Primary accent — adapts to poster palette or defaults to GlassChampagne */
    val accent : Color = GlassChampagne,
    /** Deep glass background */
    val glass  : Color = Color(0x66221C1B),
    /** Frosted highlight layer */
    val frosted: Color = Color(0x0DFFFFFF),
    /** Border line color */
    val line   : Color = Color(0x33F1CC83),
    /** Glow for shadows/focus */
    val glow   : Color = Color(0x88F1CC83),
    /** Secondary accent (Fiery Orange) */
    val accentB: Color = FieryOrange,
    /** Tertiary accent (Warm Amber) */
    val accentC: Color = WarmAmber,
    /** Highlight warm */
    val accentWarm: Color = LuxuryAmber,
    val background: Color = MidnightBlack,
    val surface: Color = MoSurface,
    val surfaceHigh: Color = MoSurfaceHigh,
    val textPrimary: Color = MoTextPrimary,
    val textMuted: Color = MoTextMuted,
    val live: Color = MoLiveRed,
    val success: Color = MoSuccess,
    val error: Color = EmberRose,
)

val LocalMoVisuals = staticCompositionLocalOf { MoVisuals() }

@Composable
fun MoTheme(
    accent: Color = GlassChampagne,
    uiScale: UiScale = UiScale.STANDARD,
    preset: ThemePreset = ThemePreset.CINEMATIC_AUTO,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val isTv = remember(context) { Adaptive.isTv(context) }
    // First the TV grid, so the type scale below reads the normalized configuration.
    TvDisplayScale(isTv, uiScale) {
        MoThemeContent(accent, isTv, preset, content)
    }
}

@Composable
private fun MoThemeContent(
    accent: Color,
    isTv: Boolean,
    preset: ThemePreset,
    content: @Composable () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val widthDp = configuration.screenWidthDp
    val heightDp = configuration.screenHeightDp
    val typeScale = remember(isTv, widthDp, heightDp) { typeScaleFor(isTv, widthDp, heightDp) }

    val visuals = remember(accent, preset) { themedVisuals(accent, preset) }
    val arabic = LocalLayoutDirection.current == LayoutDirection.Rtl
    val typography = remember(typeScale, arabic, isTv) { appTypography(typeScale, arabic, isTv) }
    androidx.compose.runtime.CompositionLocalProvider(LocalMoVisuals provides visuals) {
        MaterialTheme(colorScheme = colors(visuals), typography = typography, content = content)
    }
}

/** Presets style surfaces independently of the viewer’s chosen highlight color. */
internal fun themedVisuals(accent: Color, preset: ThemePreset): MoVisuals {
    val base = MoVisuals(
        accent = accent,
        line = accent.copy(alpha = 0.26f),
        glow = accent.copy(alpha = 0.50f),
    )
    return when (preset) {
        ThemePreset.CINEMATIC_AUTO -> base
        ThemePreset.CITY -> base.copy(
            background = Color(0xFF060C1B), surface = Color(0xFF101F39),
            surfaceHigh = Color(0xFF213959), accentB = Color(0xFF78BFFF),
        )
        ThemePreset.CALM -> base.copy(
            background = Color(0xFF051412), surface = Color(0xFF102824),
            surfaceHigh = Color(0xFF21413A), accentB = Color(0xFF7BDCC1),
        )
    }
}

/**
 * Clamps extracted palette colors to the warm luxury range.
 * Prevents cold blues/greens from breaking the fiery glass identity.
 */
private fun Color.clampToWarmPalette(): Color {
    val r = red; val g = green; val b = blue
    val luminance = 0.2126f * r + 0.7152f * g + 0.0722f * b
    // Too dark — fallback to champagne gold
    if (luminance < 0.1f) return GlassChampagne
    // Too blue/cyan — redirect to warm palette
    if (b > 0.6f && b > r * 1.5f && b > g * 1.5f) return GlassChampagne
    // Too green — redirect to warm palette
    if (g > 0.6f && g > r * 1.5f && g > b * 1.5f) return GlassChampagne
    return this
}
