package com.mo.moplayer.ui.common.design

import android.R.attr
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils.blendARGB
import androidx.core.graphics.ColorUtils.setAlphaComponent

/** Light cursor, tinted selection, quiet resting surface. All three are legible over video or sky. */
class ClassicControlStyle(private val look: ClassicAppearance, accent: Int) {
    private val tone = look.highlight(accent)
    private val light = blendARGB(Color.WHITE, tone, 0.20f)
    private val tint = blendARGB(look.surface, tone, 0.25f)
    private val edge = blendARGB(tone, Color.WHITE, 0.48f)
    private val ink = 0xff071425.toInt()
    private val pressed = intArrayOf(attr.state_pressed)
    private val focused = intArrayOf(attr.state_focused)
    private val selected = intArrayOf(attr.state_selected)
    private val normal = intArrayOf()
    private val text = ColorStateList(
        arrayOf(pressed, focused, selected, normal),
        intArrayOf(ink, ink, Color.WHITE, 0xffe6f0fc.toInt())
    )

    fun foreground(view: View) {
        when (view) {
            is ImageView -> {
                view.clearColorFilter()
                view.imageTintList = text
            }
            is TextView -> view.setTextColor(text)
        }
    }

    /** One focus owner for the row. Labels follow its state, switches retain their checked tint. */
    fun applyRow(row: View) {
        applyTo(row)
        fun syncLabels(group: ViewGroup) {
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child is android.widget.CompoundButton || child.isFocusable) continue
                if (child is ViewGroup) syncLabels(child) else foreground(child)
            }
        }
        if (row is ViewGroup) syncLabels(row)
    }

    fun applyTo(view: View, pill: Boolean = false) {
        val density = view.resources.displayMetrics.density
        val radius = density * if (pill) 100f else look.panelCornerDp * 0.72f
        fun surface(top: Int, bottom: Int, rim: Int, width: Float = 1f) =
            GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, bottom)).apply {
                cornerRadius = radius
                setStroke((density * width).toInt().coerceAtLeast(1), rim)
            }
        val l = view.paddingLeft
        val r = view.paddingRight
        val t = view.paddingTop
        val b = view.paddingBottom
        view.backgroundTintList = null
        view.background = StateListDrawable().apply {
            addState(pressed, surface(light, edge, Color.WHITE))
            addState(focused, surface(Color.WHITE, light, Color.WHITE, 2f))
            addState(selected, surface(tint, look.surface, edge, 1.5f))
            addState(normal, surface(
                setAlphaComponent(look.surface, 218), setAlphaComponent(look.background, 214),
                setAlphaComponent(light, (look.panelBorderAlpha * 164).toInt())
            ))
        }
        view.setPadding(l, t, r, b)
        foreground(view)
    }
}
