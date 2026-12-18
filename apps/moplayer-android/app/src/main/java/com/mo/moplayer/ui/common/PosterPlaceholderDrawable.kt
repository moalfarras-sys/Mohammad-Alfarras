package com.mo.moplayer.ui.common

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.min

/**
 * Original scenery for a missing or loading cover. The same title gets the same horizon on
 * every screen. All geometry is local to this drawable and only changes when bounds change.
 */
class PosterPlaceholderDrawable(title: String?) : Drawable() {
    private val seed = title.orEmpty().hashCode().let { it xor (it ushr 16) }
    private val colors = PALETTES[(seed ushr 1) % PALETTES.size]
    private val sky = Paint()
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.sun }
    private val middle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.ridge }
    private val foreground = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.ink }
    private val lights = Path()
    private val horizon = Path()
    private val shore = Path()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (bounds.isEmpty) return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val x = bounds.left.toFloat()
        val y = bounds.top.toFloat()
        val unit = min(w, h)
        val sunX = x + w * (0.25f + ((seed ushr 5) and 15) / 30f)
        val sunY = y + h * (0.28f + ((seed ushr 9) and 7) * 0.024f)
        val radius = unit * (0.085f + ((seed ushr 12) and 3) * 0.026f)
        sky.shader = LinearGradient(x, y, x, y + h * 0.69f,
            colors.zenith, colors.dusk, Shader.TileMode.CLAMP)
        lights.rewind()
        lights.addCircle(sunX, sunY, radius, Path.Direction.CW)
        horizon.rewind()
        shore.rewind()
        horizon.moveTo(x, y + h * 0.64f)
        var bits = seed
        val skyline = seed and 1 == 0
        val count = if (skyline) 13 else 9
        for (i in 0 until count) {
            bits = bits * 1664525 + 1013904223
            val left = x + w * i / count
            val right = x + w * (i + 1) / count
            val top = y + h * (0.435f + (bits ushr 27) * 0.007f)
            if (skyline) {
                horizon.lineTo(left, top)
                horizon.lineTo(right, top)
            } else {
                horizon.lineTo((left + right) * 0.5f, top)
                horizon.lineTo(right, top + h * 0.059f)
            }
        }
        horizon.lineTo(x + w, y + h)
        horizon.lineTo(x, y + h)
        horizon.close()

        val near = if (seed and 16 == 0) 0.52f else 0.72f
        shore.moveTo(x, y + h * near)
        shore.cubicTo(x + w * 0.24f, y + h * 0.64f, x + w * 0.5f, y + h * 0.77f,
            x + w, y + h * (1.24f - near))
        shore.lineTo(x + w, y + h)
        shore.lineTo(x, y + h)
        shore.close()
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        canvas.drawRect(bounds, sky)
        canvas.drawPath(lights, light)
        canvas.drawPath(horizon, middle)
        canvas.drawPath(shore, foreground)
    }

    override fun setAlpha(alpha: Int) {
        sky.alpha = alpha
        light.alpha = alpha
        middle.alpha = alpha
        foreground.alpha = alpha
        invalidateSelf()
    }

    override fun getAlpha() = sky.alpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        sky.colorFilter = colorFilter
        light.colorFilter = colorFilter
        middle.colorFilter = colorFilter
        foreground.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = if (alpha == 255) PixelFormat.OPAQUE else PixelFormat.TRANSLUCENT

    private class Palette(val zenith: Int, val dusk: Int, val sun: Int, val ridge: Int, val ink: Int)

    companion object {
        private val PALETTES = listOf(
            Palette(0xFF101D41.toInt(), 0xFF839FF4.toInt(), 0xFFF0F1FF.toInt(), 0xFF344A88.toInt(), 0xFF11234C.toInt()),
            Palette(0xFF221842.toInt(), 0xFFE78F98.toInt(), 0xFFFFE5B6.toInt(), 0xFF63355D.toInt(), 0xFF261937.toInt()),
            Palette(0xFF03233B.toInt(), 0xFF71CFC6.toInt(), 0xFFD8FFF1.toInt(), 0xFF185264.toInt(), 0xFF082737.toInt()),
            Palette(0xFF351D31.toInt(), 0xFFF9AB63.toInt(), 0xFFFFEFBB.toInt(), 0xFF843D40.toInt(), 0xFF371D32.toInt()),
            Palette(0xFF211B45.toInt(), 0xFFA991EF.toInt(), 0xFFFFE5FE.toInt(), 0xFF4F3E83.toInt(), 0xFF221B46.toInt()),
            Palette(0xFF072433.toInt(), 0xFF98B4C5.toInt(), 0xFFE1EAFB.toInt(), 0xFF365267.toInt(), 0xFF112437.toInt())
        )
    }
}
