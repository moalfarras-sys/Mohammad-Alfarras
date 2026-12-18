package com.mo.moplayer.ui.common.design

import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import com.mo.moplayer.R

/**
 * A complete look: palette, surface shape (corner radius, edge strength, accent tint) and how
 * much of the living environment it shows. Panels, cards, focus states, the player dock, Home
 * and Login all read these values, so each theme differs in color and in form, not only in
 * accent. Behaviour is expressed as properties ([showsSky], [livingSky], [decorative]) instead
 * of checks for one named theme, so a new theme needs no special cases elsewhere.
 */
/** Home's presentation for a look. */
enum class HomeStyle {
    /** The focused title's backdrop fills the screen behind large poster rows (cinema). */
    BILLBOARD,
    /** The living sky over large 2:3 poster rows. */
    POSTER,
    /** Dense rows of small cards; the most titles at once. */
    COMPACT;

    val tallCards: Boolean get() = this != COMPACT
}

enum class ClassicAppearance(
    @StringRes val title: Int,
    @StringRes val description: Int,
    @ColorInt val background: Int,
    @ColorInt val surface: Int,
    val photoShade: Float,
    val atmosphere: Float,
    @ColorInt val panelBackground: Int,
    @ColorInt val cardBackground: Int,
    val panelBorderAlpha: Float,
    val panelCornerDp: Float,
    val accentTintStrength: Float,
    /** Home and Login show the weather sky. */
    val showsSky: Boolean,
    /** The sky may move (SkyQualityPolicy still decides per device). */
    val livingSky: Boolean,
    /** Home shows its spotlight card and decorative motion. */
    val decorative: Boolean,
    /** Share of Home's top area taken by the spotlight. */
    val spotlightWeight: Float,
    /** Warm or cool glow used by theme previews and to grade the sky. */
    @ColorInt val glow: Int,
    /** How strongly the weather sky is graded toward [glow] (0 = true sky colors). */
    val skyGrade: Float,
    /** How Home lays out its library: each look has its own way of presenting titles. */
    val homeStyle: HomeStyle,
) {
    CINEMA(
        R.string.appearance_cinema, R.string.appearance_cinema_desc,
        background = 0xff0D0D16.toInt(), surface = 0xff292636.toInt(), photoShade = 0.54f, atmosphere = 0.32f,
        panelBackground = 0xDA0E111B.toInt(), cardBackground = 0xAD191D2B.toInt(),
        panelBorderAlpha = 0.24f, panelCornerDp = 14f, accentTintStrength = 0.05f,
        showsSky = true, livingSky = false, decorative = true, spotlightWeight = 0.56f, glow = 0xFFFFD095.toInt(), skyGrade = 0.14f, homeStyle = HomeStyle.BILLBOARD,
    ),
    LIVING(
        R.string.appearance_living, R.string.appearance_living_desc,
        background = 0xff050F1F.toInt(), surface = 0xff162F4B.toInt(), photoShade = 0.38f, atmosphere = 0.68f,
        panelBackground = 0xE00A1C33.toInt(), cardBackground = 0xCB102843.toInt(),
        panelBorderAlpha = 0.28f, panelCornerDp = 18f, accentTintStrength = 0.08f,
        showsSky = true, livingSky = true, decorative = true, spotlightWeight = 0.34f, glow = 0xFF65D5FF.toInt(), skyGrade = 0f, homeStyle = HomeStyle.POSTER,
    ),
    GLASS(
        R.string.appearance_glass, R.string.appearance_glass_desc,
        background = 0xff061D20.toInt(), surface = 0xff123D40.toInt(), photoShade = 0.28f, atmosphere = 0.58f,
        panelBackground = 0xCC0B3037.toInt(), cardBackground = 0x8F1E423E.toInt(),
        panelBorderAlpha = 0.42f, panelCornerDp = 20f, accentTintStrength = 0.12f,
        showsSky = true, livingSky = true, decorative = true, spotlightWeight = 0.42f, glow = 0xFF69F4D5.toInt(), skyGrade = 0.16f, homeStyle = HomeStyle.COMPACT,
    ),
    PURE(
        R.string.appearance_pure, R.string.appearance_pure_desc,
        background = 0xff101217.toInt(), surface = 0xff212329.toInt(), photoShade = 0.58f, atmosphere = 0f,
        panelBackground = 0xE8161920.toInt(), cardBackground = 0xC420242C.toInt(),
        panelBorderAlpha = 0.18f, panelCornerDp = 12f, accentTintStrength = 0.03f,
        showsSky = false, livingSky = false, decorative = false, spotlightWeight = 0.34f, glow = 0xFFE8EAF0.toInt(), skyGrade = 0f, homeStyle = HomeStyle.COMPACT,
    ),

    /** True black for OLED TVs and dark rooms: no sky, crisp white edges, tight corners. */
    NOIR(
        R.string.appearance_noir, R.string.appearance_noir_desc,
        background = 0xff000000.toInt(), surface = 0xff151517.toInt(), photoShade = 0.72f, atmosphere = 0f,
        panelBackground = 0xF2050506.toInt(), cardBackground = 0xCC121214.toInt(),
        panelBorderAlpha = 0.16f, panelCornerDp = 10f, accentTintStrength = 0.02f,
        showsSky = false, livingSky = false, decorative = true, spotlightWeight = 0.46f, glow = 0xFFFFFFFF.toInt(), skyGrade = 0f, homeStyle = HomeStyle.BILLBOARD,
    ),

    /** Warm amber and wood tones with soft, generous corners and a living sky. */
    SUNSET(
        R.string.appearance_sunset, R.string.appearance_sunset_desc,
        background = 0xff1B0E18.toInt(), surface = 0xff452438.toInt(), photoShade = 0.42f, atmosphere = 0.62f,
        panelBackground = 0xDE2A1321.toInt(), cardBackground = 0xC93D1D28.toInt(),
        panelBorderAlpha = 0.30f, panelCornerDp = 24f, accentTintStrength = 0.11f,
        showsSky = true, livingSky = true, decorative = true, spotlightWeight = 0.40f, glow = 0xFFFFB874.toInt(), skyGrade = 0.58f, homeStyle = HomeStyle.POSTER,
    ),

    /** Deep violet with sharp corners and glowing accent edges. */
    NEON(
        R.string.appearance_neon, R.string.appearance_neon_desc,
        background = 0xff09081C.toInt(), surface = 0xff281B4C.toInt(), photoShade = 0.50f, atmosphere = 0.50f,
        panelBackground = 0xD1130B26.toInt(), cardBackground = 0xAD1D1032.toInt(),
        panelBorderAlpha = 0.58f, panelCornerDp = 8f, accentTintStrength = 0.18f,
        showsSky = true, livingSky = true, decorative = true, spotlightWeight = 0.42f, glow = 0xFFDE79FF.toInt(), skyGrade = 0.62f, homeStyle = HomeStyle.POSTER,
    );

    companion object {
        fun fromStorage(value: String?): ClassicAppearance = entries.firstOrNull { it.name == value } ?: LIVING
    }
}

/** Retain the selected accent while giving each look its own light temperature. */
internal fun ClassicAppearance.highlight(accent: Int): Int =
    androidx.core.graphics.ColorUtils.blendARGB(accent, glow, when (this) {
        ClassicAppearance.NOIR -> 0.88f
        ClassicAppearance.PURE -> 0.62f
        ClassicAppearance.LIVING -> 0.46f
        ClassicAppearance.GLASS, ClassicAppearance.SUNSET -> 0.72f
        ClassicAppearance.CINEMA, ClassicAppearance.NEON -> 0.58f
    })
