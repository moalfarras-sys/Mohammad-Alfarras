package com.mo.moplayer.ui.common.design

import android.R.attr
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.widget.TextView
import androidx.core.graphics.ColorUtils.blendARGB
import androidx.core.graphics.ColorUtils.setAlphaComponent
import com.mo.moplayer.util.ThemeManager
import kotlin.math.roundToInt

/** A light title plate makes the cursor readable over both bright and black covers.
 * Build drawables per holder, never on a key press or on every bind. */
internal class ClassicPosterStyle(
    private val root: View,
    private val surface: View,
    private val title: TextView,
    private val theme: ThemeManager
) {
    private var lastLook: ClassicAppearance? = null
    private var lastAccent: Int? = null

    init {
        var child: View? = title
        while (child != null && child !== root) {
            child.isDuplicateParentStateEnabled = true
            child = child.parent as? View
        }
        title.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        title.alpha = 1f
        title.setTextColor(ColorStateList(
            arrayOf(intArrayOf(attr.state_pressed), intArrayOf(attr.state_focused), intArrayOf()),
            intArrayOf(INK, INK, 0xffeef3fd.toInt())
        ))
        refresh()
    }

    fun refresh() {
        val look = theme.appearance.value
        val accent = theme.currentAccentColor.value
        if (look == lastLook && accent == lastAccent) return
        lastLook = look
        lastAccent = accent
        val tone = look.highlight(accent)
        val density = root.resources.displayMetrics.density
        fun plate(top: Int, bottom: Int, edge: Int, width: Float) =
            GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, bottom)).apply {
                cornerRadius = look.panelCornerDp.coerceIn(9f, 16f) * density
                setStroke((density * width).roundToInt().coerceAtLeast(1), edge)
            }
        val ice = blendARGB(Color.WHITE, tone, 0.21f)
        val cursor = plate(Color.WHITE, ice, Color.WHITE, 2f)
        val rest = plate(
            setAlphaComponent(blendARGB(look.surface, tone, look.accentTintStrength), 247),
            setAlphaComponent(blendARGB(look.background, look.surface, 0.4f), 250),
            setAlphaComponent(ice, (look.panelBorderAlpha * 162).roundToInt()), 0.8f
        )
        surface.background = StateListDrawable().apply {
            addState(intArrayOf(attr.state_pressed), plate(ice, blendARGB(ice, tone, 0.18f), Color.WHITE, 2f))
            addState(intArrayOf(attr.state_focused), cursor)
            addState(intArrayOf(), rest)
        }
    }

    companion object {
        const val INK = 0xff081525.toInt()
    }
}
