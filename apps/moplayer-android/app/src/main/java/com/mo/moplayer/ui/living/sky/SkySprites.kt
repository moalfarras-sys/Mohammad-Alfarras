package com.mo.moplayer.ui.living.sky

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.random.Random

/**
 * Pre-baked luminance sprites. They are white with baked shading, so a Modulate tint gives
 * each sky its own sunlit, moonlit or storm color without new shaders per frame.
 */
internal class SkySprites {
    private val bitmaps = mutableListOf<Bitmap>()

    val clouds: List<ImageBitmap> by lazy { List(3) { bakeCloud(it) } }
    val fog: ImageBitmap by lazy { bakeFog() }
    val softDot: ImageBitmap by lazy { bakeSoftDot() }
    val drop: ImageBitmap by lazy { bakeDrop() }
    val glow: ImageBitmap by lazy { bakeGlow() }

    fun release() {
        bitmaps.forEach { if (!it.isRecycled) it.recycle() }
        bitmaps.clear()
    }

    private fun track(bitmap: Bitmap): ImageBitmap {
        bitmaps += bitmap
        return bitmap.asImageBitmap()
    }

    private fun bakeCloud(variant: Int): ImageBitmap {
        val w = CLOUD_W
        val h = CLOUD_H
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val rnd = Random(41 + variant * 17)
        val baseY = h * 0.72f

        // Flat, misty base so clouds sit on a believable layer instead of floating as balls.
        p.shader = RadialGradient(w / 2f, baseY, w * 0.46f,
            intArrayOf(Color.argb(190, 255, 255, 255), Color.argb(70, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.save(); c.scale(1f, 0.32f, w / 2f, baseY); c.drawCircle(w / 2f, baseY, w * 0.46f, p); c.restore()

        // A broad low bank with irregular wisps. Bake the softness once per sprite,
        // never in the render loop, even when wind and cloud cover change.
        val peak = 0.32f + rnd.nextFloat() * 0.36f
        repeat(30) {
            val t = rnd.nextFloat()
            val lift = (1f - kotlin.math.abs(t - peak) * 1.9f).coerceAtLeast(0.12f)
            val cx = w * (0.17f + 0.66f * t)
            val cy = baseY - h * (0.06f + lift * rnd.nextFloat() * 0.36f)
            val radius = w * (0.085f + 0.08f * rnd.nextFloat())
            p.shader = RadialGradient(cx, cy, radius,
                intArrayOf(Color.argb(116, 255, 255, 255), Color.argb(56, 240, 246, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP)
            c.save()
            c.scale(1f, 0.20f + lift * 0.38f, cx, cy)
            c.drawCircle(cx, cy, radius, p)
            c.restore()
        }

        // Darken the underside on the existing pixels only, which gives clouds volume.
        p.shader = LinearGradient(0f, h * 0.25f, 0f, h.toFloat(),
            intArrayOf(Color.TRANSPARENT, Color.argb(120, 92, 104, 128), Color.argb(170, 70, 80, 104)),
            floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP)
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.xfermode = null
        p.shader = null
        return track(bmp)
    }

    private fun bakeFog(): ImageBitmap {
        val bmp = Bitmap.createBitmap(FOG_W, FOG_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(FOG_W / 2f, FOG_H / 2f, FOG_W / 2f,
            intArrayOf(Color.argb(170, 255, 255, 255), Color.argb(80, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.save(); c.scale(1f, FOG_H.toFloat() / FOG_W, FOG_W / 2f, FOG_H / 2f)
        c.drawCircle(FOG_W / 2f, FOG_H / 2f, FOG_W / 2f, p)
        c.restore()
        return track(bmp)
    }

    private fun bakeSoftDot(): ImageBitmap {
        val s = 64
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(s / 2f, s / 2f, s / 2f,
            intArrayOf(Color.WHITE, Color.argb(200, 255, 255, 255), Color.argb(60, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 0.25f, 0.6f, 1f), Shader.TileMode.CLAMP)
        Canvas(bmp).drawCircle(s / 2f, s / 2f, s / 2f, p)
        return track(bmp)
    }

    /**
     * A water drop on glass acts as a tiny lens: it shows the darker ground at the top,
     * the bright sky at the bottom, a crisp specular highlight and a soft contact shadow.
     */
    private fun bakeDrop(): ImageBitmap {
        val w = DROP_W
        val h = DROP_H
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val body = RectF(w * 0.12f, h * 0.1f, w * 0.88f, h * 0.84f)

        p.shader = RadialGradient(w * 0.56f, h * 0.6f, w * 0.48f,
            intArrayOf(Color.argb(80, 0, 6, 14), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        c.drawOval(RectF(body.left + w * 0.06f, body.top + h * 0.08f, body.right + w * 0.08f, body.bottom + h * 0.12f), p)

        p.shader = LinearGradient(0f, body.top, 0f, body.bottom,
            intArrayOf(Color.argb(150, 8, 16, 30), Color.argb(70, 70, 96, 130), Color.argb(170, 226, 238, 255)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawOval(body, p)

        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = w * 0.035f
        p.color = Color.argb(90, 255, 255, 255)
        c.drawOval(body, p)

        // Bright caustic crescent where refracted light gathers.
        p.strokeWidth = w * 0.06f
        p.color = Color.argb(150, 255, 255, 255)
        p.strokeCap = Paint.Cap.ROUND
        val inner = RectF(body.left + w * 0.12f, body.top + h * 0.18f, body.right - w * 0.12f, body.bottom - h * 0.06f)
        c.drawArc(inner, 35f, 110f, false, p)

        p.style = Paint.Style.FILL
        p.shader = RadialGradient(w * 0.36f, h * 0.3f, w * 0.16f,
            intArrayOf(Color.WHITE, Color.argb(160, 255, 255, 255), Color.TRANSPARENT), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
        c.drawOval(RectF(w * 0.22f, h * 0.2f, w * 0.5f, h * 0.4f), p)
        return track(bmp)
    }

    private fun bakeGlow(): ImageBitmap {
        val s = 256
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(s / 2f, s / 2f, s / 2f,
            intArrayOf(Color.WHITE, Color.argb(150, 255, 255, 255), Color.argb(46, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 0.14f, 0.45f, 1f), Shader.TileMode.CLAMP)
        Canvas(bmp).drawCircle(s / 2f, s / 2f, s / 2f, p)
        return track(bmp)
    }

    companion object {
        const val CLOUD_W = 480
        const val CLOUD_H = 210
        const val FOG_W = 512
        const val FOG_H = 120
        const val DROP_W = 72
        const val DROP_H = 84
    }
}
