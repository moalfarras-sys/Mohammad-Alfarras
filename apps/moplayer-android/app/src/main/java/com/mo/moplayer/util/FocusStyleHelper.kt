package com.mo.moplayer.util

import android.content.Context
import android.graphics.Color
import com.mo.moplayer.ui.common.design.highlight
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import androidx.core.graphics.ColorUtils
import com.mo.moplayer.R
import com.mo.moplayer.ui.common.design.ClassicAppearance

/**
 * Utility object for creating dynamic focus borders, glows, and indicators
 * that adapt to the current theme accent color.
 * 
 * This replaces static XML drawables with programmatically generated drawables
 * that use the user's selected accent color in real-time.
 */
object FocusStyleHelper {
    
    private const val CARD_CORNER_RADIUS = 16f
    private const val FOCUS_BORDER_WIDTH = 2f
    private const val OUTER_GLOW_WIDTH = 4f

    fun readableForegroundColor(accentColor: Int): Int {
        val whiteContrast = ColorUtils.calculateContrast(Color.WHITE, accentColor)
        val blackContrast = ColorUtils.calculateContrast(Color.BLACK, accentColor)
        return if (blackContrast >= whiteContrast) Color.BLACK else Color.WHITE
    }

    fun createGlassIconButton(
        context: Context,
        accentColor: Int,
        appearance: ClassicAppearance = ClassicAppearance.LIVING
    ): StateListDrawable {
        val density = context.resources.displayMetrics.density
        val strokeWidth = (2f * density).toInt().coerceAtLeast(1)
        val thinStroke = (1f * density).toInt().coerceAtLeast(1)
        val baseSurface = ColorUtils.setAlphaComponent(appearance.surface, 178)
        val outlineFocused = ColorUtils.blendARGB(accentColor, Color.WHITE, 0.35f)
        val outlineNormal = ColorUtils.setAlphaComponent(Color.WHITE, 46)

        fun oval(fill: Int, stroke: Int, strokeW: Int) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            setStroke(strokeW, stroke)
        }
        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                oval(ColorUtils.blendARGB(baseSurface, accentColor, 0.42f), accentColor, strokeWidth)
            )
            addState(
                intArrayOf(android.R.attr.state_focused),
                oval(ColorUtils.blendARGB(baseSurface, accentColor, 0.28f), outlineFocused, strokeWidth)
            )
            addState(
                intArrayOf(android.R.attr.state_selected),
                oval(ColorUtils.blendARGB(baseSurface, accentColor, 0.24f), accentColor, thinStroke)
            )
            addState(intArrayOf(), oval(baseSurface, outlineNormal, thinStroke))
        }
    }

    fun createCirclePlayButton(context: Context, accentColor: Int): StateListDrawable {
        val density = context.resources.displayMetrics.density
        val focusRing = (2.5f * density).toInt().coerceAtLeast(2)
        val darker = ColorUtils.blendARGB(accentColor, Color.BLACK, 0.22f)
        val lighter = ColorUtils.blendARGB(accentColor, Color.WHITE, 0.16f)

        fun circle(start: Int, end: Int, strokeColor: Int = Color.TRANSPARENT, strokeW: Int = 0) =
            GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(start, end)).apply {
                shape = GradientDrawable.OVAL
                if (strokeW > 0) setStroke(strokeW, strokeColor)
            }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), circle(darker, darker, Color.WHITE, focusRing))
            addState(intArrayOf(android.R.attr.state_focused), circle(lighter, accentColor, Color.WHITE, focusRing))
            addState(intArrayOf(), circle(accentColor, darker))
        }
    }

    fun createSeekBarProgressDrawable(context: Context, accentColor: Int): LayerDrawable {
        val density = context.resources.displayMetrics.density
        val radius = 999f * density
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(ColorUtils.setAlphaComponent(Color.WHITE, 64))
        }
        val secondary = ClipDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radius
                setColor(ColorUtils.setAlphaComponent(Color.WHITE, 52))
            },
            Gravity.START,
            ClipDrawable.HORIZONTAL
        )
        val progress = ClipDrawable(
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    ColorUtils.blendARGB(accentColor, Color.BLACK, 0.25f),
                    ColorUtils.blendARGB(accentColor, Color.WHITE, 0.12f)
                )
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radius
            },
            Gravity.START,
            ClipDrawable.HORIZONTAL
        )
        return LayerDrawable(arrayOf(bg, secondary, progress)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.secondaryProgress)
            setId(2, android.R.id.progress)
        }
    }

    fun createSeekBarThumbDrawable(context: Context, accentColor: Int): LayerDrawable {
        val density = context.resources.displayMetrics.density
        val outerSize = (28f * density).toInt()
        val innerSize = (18f * density).toInt()
        val outer = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(outerSize, outerSize)
            setColor(ColorUtils.setAlphaComponent(accentColor, 82))
        }
        val inner = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(innerSize, innerSize)
            setColor(Color.WHITE)
            setStroke((2.5f * density).toInt().coerceAtLeast(2), accentColor)
        }
        return LayerDrawable(arrayOf(outer, inner)).apply {
            setLayerGravity(0, Gravity.CENTER)
            setLayerGravity(1, Gravity.CENTER)
        }
    }

    fun createChipBackground(
        context: Context,
        accentColor: Int,
        appearance: ClassicAppearance = ClassicAppearance.LIVING
    ): StateListDrawable {
        val density = context.resources.displayMetrics.density
        val radius = 999f * density
        val focusStroke = (2f * density).toInt().coerceAtLeast(1)
        val normalStroke = (1f * density).toInt().coerceAtLeast(1)
        val baseFill = ColorUtils.setAlphaComponent(appearance.surface, 175)
        val focusOutline = ColorUtils.blendARGB(accentColor, Color.WHITE, 0.35f)

        fun pill(fill: Int, stroke: Int, strokeW: Int) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fill)
            setStroke(strokeW, stroke)
        }
        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_selected, android.R.attr.state_focused),
                pill(ColorUtils.blendARGB(accentColor, Color.WHITE, 0.14f), Color.WHITE, focusStroke)
            )
            addState(
                intArrayOf(android.R.attr.state_selected),
                pill(accentColor, focusOutline, normalStroke)
            )
            addState(
                intArrayOf(android.R.attr.state_pressed),
                pill(ColorUtils.blendARGB(baseFill, accentColor, 0.45f), accentColor, focusStroke)
            )
            addState(
                intArrayOf(android.R.attr.state_focused),
                pill(ColorUtils.blendARGB(baseFill, accentColor, 0.24f), focusOutline, focusStroke)
            )
            addState(
                intArrayOf(),
                pill(baseFill, ColorUtils.setAlphaComponent(Color.WHITE, 46), normalStroke)
            )
        }
    }

    fun createLivingControl(context: Context, accentColor: Int, appearance: ClassicAppearance = ClassicAppearance.LIVING): StateListDrawable {
        val ink = ColorUtils.blendARGB(appearance.background, appearance.surface, 0.72f)
        val outline = ColorUtils.blendARGB(accentColor, Color.WHITE, 0.50f)
        val density = context.resources.displayMetrics.density
        val radius = appearance.panelCornerDp.coerceIn(8f, 16f) * density
        val strokeWidth = (2 * density).toInt().coerceAtLeast(1)
        val edgeWidth = density.toInt().coerceAtLeast(1)
        val edge = ColorUtils.setAlphaComponent(Color.WHITE, (appearance.panelBorderAlpha * 130).toInt())
        val tone = ColorUtils.blendARGB(accentColor, appearance.background, 0.5f)
        fun surface(accentWeight: Float, active: Boolean = false) = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(ColorUtils.blendARGB(ink, tone, accentWeight), ink)
        ).apply {
            cornerRadius = radius
            setStroke(if (active) strokeWidth else edgeWidth, if (active) outline else edge)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), surface(0.72f, active = true))
            addState(intArrayOf(android.R.attr.state_focused), surface(0.68f, active = true))
            addState(intArrayOf(android.R.attr.state_selected), surface(0.34f))
            addState(intArrayOf(), surface(0f))
        }
    }

    /** Filled accent action (Retry, Play next). Focus brightens it and adds a white ring. */
    fun createPrimaryPill(context: Context, accentColor: Int): StateListDrawable {
        val radius = context.resources.getDimension(R.dimen.living_control_radius)
        val strokeWidth = (2 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        fun pill(fill: Int, ring: Boolean) = GradientDrawable().apply {
            cornerRadius = radius
            setColor(fill)
            if (ring) setStroke(strokeWidth, Color.WHITE)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pill(ColorUtils.blendARGB(accentColor, Color.BLACK, 0.12f), true))
            addState(intArrayOf(android.R.attr.state_focused), pill(ColorUtils.blendARGB(accentColor, Color.WHITE, 0.18f), true))
            addState(intArrayOf(), pill(accentColor, false))
        }
    }

    fun createPanelSurface(
        context: Context,
        accentColor: Int,
        appearance: ClassicAppearance = ClassicAppearance.LIVING,
        cornerRadiusDp: Float = appearance.panelCornerDp
    ): GradientDrawable {
        val density = context.resources.displayMetrics.density
        val tone = appearance.highlight(accentColor)
        val tintedFill = ColorUtils.blendARGB(appearance.panelBackground, tone, appearance.accentTintStrength)
        val top = ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(tintedFill, appearance.surface, 0.40f),
            Color.alpha(tintedFill)
        )
        val borderColor = ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(Color.WHITE, tone, 0.46f),
            (appearance.panelBorderAlpha * 255).toInt().coerceIn(24, 150)
        )
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, tintedFill)).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusDp * density
            setStroke((1.2f * density).toInt().coerceAtLeast(1), borderColor)
        }
    }

    fun createCardSurface(
        context: Context,
        accentColor: Int,
        appearance: ClassicAppearance = ClassicAppearance.LIVING,
        cornerRadiusDp: Float = 12f
    ): GradientDrawable {
        val density = context.resources.displayMetrics.density
        val tintedFill = ColorUtils.blendARGB(appearance.cardBackground, accentColor, appearance.accentTintStrength * 0.8f)
        val top = ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(tintedFill, appearance.surface, 0.20f),
            Color.alpha(tintedFill)
        )
        val borderColor = ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(Color.WHITE, accentColor, 0.25f),
            (appearance.panelBorderAlpha * 180).toInt().coerceIn(16, 110)
        )
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, tintedFill)).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusDp * density
            setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
        }
    }

    fun createSelectionIndicator(accentColor: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 6f
        setColor(ColorUtils.setAlphaComponent(accentColor, 224))
    }

    fun createBadgePill(accentColor: Int, fillAlpha: Int = 46, strokeAlpha: Int = 140, cornerRadiusDp: Float = 8f, density: Float = 2f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusDp * density
            setColor(ColorUtils.setAlphaComponent(accentColor, fillAlpha))
            setStroke((1f * density).toInt().coerceAtLeast(1), ColorUtils.setAlphaComponent(accentColor, strokeAlpha))
        }

    /** One theme-colored outline with a restrained halo; no second competing ring. */
    fun createFocusBorder(accentColor: Int, density: Float = 1f): LayerDrawable = LayerDrawable(arrayOf(
        createOuterGlowLayer(accentColor, density),
        createMainBorderLayer(accentColor, density)
    ))

    /**
     * Creates a low-opacity halo around the main outline
     */
    private fun createOuterGlowLayer(accentColor: Int, density: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = CARD_CORNER_RADIUS * density
            setStroke(
                (OUTER_GLOW_WIDTH * density).toInt(),
                Color.argb(
                    38,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )
            )
            setColor(Color.TRANSPARENT)
        }
    }
    
    /**
     * Creates the main border layer with full accent color
     */
    private fun createMainBorderLayer(accentColor: Int, density: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = CARD_CORNER_RADIUS * density
            setStroke((FOCUS_BORDER_WIDTH * density).toInt(), ColorUtils.blendARGB(accentColor, Color.WHITE, 0.55f))
            setColor(Color.TRANSPARENT)
        }
    }
    
    /**
     * Creates a radial gradient glow background for focused elements
     * 
     * Replicates: res/drawable/bg_poster_glow.xml
     */
    fun createFocusGlow(accentColor: Int, density: Float = 1f): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = CARD_CORNER_RADIUS * density

            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = 120f * density

            colors = intArrayOf(
                Color.argb(
                    46,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                ),
                Color.argb(
                    18,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                ),
                Color.TRANSPARENT
            )

            setGradientCenter(0.5f, 0.5f)
        }
    }
    
    /**
     * Creates a linear gradient indicator for dock/navigation items
     * Used for the glowing indicator under selected dock items
     */
    fun createDockGlowIndicator(accentColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 4f
            
            // Linear gradient from transparent to accent color and back
            gradientType = GradientDrawable.LINEAR_GRADIENT
            orientation = GradientDrawable.Orientation.LEFT_RIGHT
            
            colors = intArrayOf(
                Color.TRANSPARENT,
                Color.argb(
                    204, // 80% alpha
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                ),
                Color.TRANSPARENT
            )
        }
    }
    
    /**
     * Creates a button focus background with accent color
     * Used for focused buttons and interactive elements
     */
    fun createButtonFocusBackground(accentColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f
            
            // Semi-transparent accent color background
            setColor(
                Color.argb(
                    40, // 15% alpha
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )
            )
            
            // Border with full accent color
            setStroke(
                2,
                accentColor
            )
        }
    }
    
    /**
     * Creates a channel focus border (used in LiveTV)
     * Similar to createFocusBorder but with different dimensions
     */
    fun createChannelFocusBorder(accentColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f
            setStroke(3, accentColor)
            setColor(
                Color.argb(
                    18,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )
            )
        }
    }

    /**
     * Creates a channel focus glow (used in LiveTV). A left-anchored accent wash plus a brighter
     * leading edge so the focused channel row reads instantly across the room.
     */
    fun createChannelFocusGlow(accentColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f

            gradientType = GradientDrawable.LINEAR_GRADIENT
            orientation = GradientDrawable.Orientation.LEFT_RIGHT

            colors = intArrayOf(
                Color.argb(120, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.argb(60, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.TRANSPARENT
            )
        }
    }
}
