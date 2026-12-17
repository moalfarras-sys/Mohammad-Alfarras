package com.mo.moplayer.ui.living.sky

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Mutable simulation for one Living Sky surface. All particles live in fixed pools; [step]
 * moves them and [draw] paints them without allocating per frame (except cached brushes).
 */
internal class SkySimulation(seed: Long) {
    private val rnd = Random(seed)
    var sprites = SkySprites()
        private set

    private var w = 0f
    private var h = 0f
    private var horizon = 0f
    private var dp = 1f
    private var recipe = SkyRecipe.from(SkyConditions())
    private var conditions = SkyConditions()
    private var quality = SkyQuality.MEDIUM
    private var lightningAllowed = true
    private var time = 0f

    private class Streak(var x: Float = 0f, var y: Float = 0f, var len: Float = 0f, var speed: Float = 0f, var layer: Int = 0)
    private class Flake(var x: Float = 0f, var y: Float = 0f, var r: Float = 0f, var speed: Float = 0f, var phase: Float = 0f, var layer: Int = 0)
    private class Star(val nx: Float, val ny: Float, val r: Float, val phase: Float, val speed: Float, val warm: Boolean)
    private class Cloud(var x: Float, val yFrac: Float, val scale: Float, val variant: Int, val layer: Int, val speed: Float)
    private class Drop(var x: Float = 0f, var y: Float = 0f, var r: Float = 0f, var vy: Float = 0f, var sliding: Boolean = false, var trail: Float = 0f)

    private val streaks = List(MAX_RAIN) { Streak() }
    private val flakes = List(MAX_SNOW) { Flake() }
    private val stars = List(MAX_STARS) {
        val top = rnd.nextFloat()
        Star(rnd.nextFloat(), top * top * 0.62f, 0.5f + rnd.nextFloat() * 1.1f, rnd.nextFloat() * 6.28f, 0.6f + rnd.nextFloat() * 1.8f, rnd.nextFloat() < 0.18f)
    }
    private val clouds = List(MAX_CLOUDS) { i ->
        Cloud(rnd.nextFloat(), 0.05f + rnd.nextFloat() * 0.85f, 0.7f + rnd.nextFloat() * 0.6f, i % 3, i % 3, 0.6f + rnd.nextFloat() * 0.8f)
    }
    private val fogBands = List(3) { i -> Cloud(rnd.nextFloat(), 0.75f + i * 0.55f, 1f + rnd.nextFloat() * 0.5f, 0, i, 0.4f + rnd.nextFloat() * 0.4f) }
    private val drops = List(MAX_DROPS) { Drop() }
    private var dropCount = 0
    private var particlesSeeded = false
    private var seededFor = 0L

    // Wiper: 0..1 sweeps across, 1..2 returns. A negative value means parked.
    private var wiper = -1f
    private var wiperCooldown = 4f

    // Lightning
    private var lightningTimer = 3f
    private var flashTime = -1f
    private val bolt = Path()
    private var boltBuilt = false

    private var shootingTimer = 14f
    private var shootingProgress = -1f
    private var shootingX = 0f
    private var shootingY = 0f

    private val ridgeFar = Path()
    private val ridgeNear = Path()
    private val ridgeCap = Path()
    private val rays = Path()
    private val moonLit = Path()
    private var ridgeKey = 0L
    private val tintCache = HashMap<Int, ColorFilter>()

    private var cachedBgBrush: Brush? = null
    private var cachedBgKey = 0L
    private var cachedBloomBrush: Brush? = null
    private var cachedBloomKey = 0L
    private var cachedScrimBrush: Brush? = null
    private var cachedScrimAlpha = -1f
    private var cachedScrimHorizon = -1f
    private var cachedRidgeFadeBrush: Brush? = null
    private var cachedRidgeFadeKey = 0L

    fun hasActiveMotion(layer: SkyLayer, quality: SkyQuality, activeRecipe: SkyRecipe = recipe): Boolean {
        if (quality == SkyQuality.STATIC) return false
        if (
            activeRecipe.rain > 0f ||
            activeRecipe.snow > 0f ||
            activeRecipe.glassDrops > 0f ||
            activeRecipe.storm ||
            activeRecipe.fog >= 0.05f ||
            activeRecipe.cloudCover >= 0.04f
        ) {
            return true
        }
        if (wiper >= 0f || flashTime >= 0f || shootingProgress >= 0f) return true
        return layer == SkyLayer.FULL && activeRecipe.starVisibility >= 0.02f
    }

    fun configure(
        width: Float,
        height: Float,
        horizonPx: Float,
        density: Float,
        conditions: SkyConditions,
        recipe: SkyRecipe,
        quality: SkyQuality,
        lightning: Boolean
    ) {
        val sizeChanged = width != w || height != h || horizonPx != horizon
        w = width; h = height; horizon = horizonPx; dp = density
        this.conditions = conditions
        this.recipe = recipe
        this.quality = quality
        lightningAllowed = lightning
        val key = (width.toLong() shl 32) xor height.toLong() xor (horizonPx.toLong() shl 16)
        if (sizeChanged || ridgeKey != key) {
            ridgeKey = key
            buildRidges()
        }
        val seedKey = key xor (recipe.rain * 1000).toLong() xor ((recipe.snow * 1000).toLong() shl 8) xor (quality.ordinal.toLong() shl 40)
        if (!particlesSeeded || seededFor != seedKey) {
            seededFor = seedKey
            particlesSeeded = true
            seedParticles()
        }
    }

    fun requestWiper() {
        if (recipe.glassDrops > 0f && wiper < 0f) wiper = 0f
    }

    fun release() {
        sprites.release()
        sprites = SkySprites()
        tintCache.clear()
        cachedBgBrush = null
        cachedBloomBrush = null
        cachedScrimBrush = null
        cachedRidgeFadeBrush = null
    }

    private fun rainCount() = (MAX_RAIN * recipe.rain * quality.particleScale).roundToInt()
    private fun snowCount() = (MAX_SNOW * recipe.snow * quality.particleScale).roundToInt()
    private fun windPx() = recipe.wind * 240f * dp

    private fun seedParticles() {
        for (i in 0 until rainCount()) resetStreak(streaks[i], true)
        for (i in 0 until snowCount()) resetFlake(flakes[i], true)
        dropCount = 0
        if (recipe.glassDrops > 0f) {
            val initial = (quality.maxDrops * recipe.glassDrops * 0.7f).roundToInt()
            repeat(initial) { spawnDrop() }
        }
    }

    private fun resetStreak(s: Streak, anywhere: Boolean) {
        s.layer = when (rnd.nextFloat()) { in 0f..0.45f -> 0; in 0.45f..0.82f -> 1; else -> 2 }
        val depth = 0.55f + s.layer * 0.3f
        s.speed = (900f + rnd.nextFloat() * 380f) * depth * dp
        s.len = (14f + rnd.nextFloat() * 16f) * depth * dp
        s.x = rnd.nextFloat() * (w + abs(windPx()) * 1.2f) - if (windPx() > 0f) abs(windPx()) else 0f
        s.y = if (anywhere) rnd.nextFloat() * h else -s.len - rnd.nextFloat() * h * 0.25f
    }

    private fun resetFlake(f: Flake, anywhere: Boolean) {
        f.layer = when (rnd.nextFloat()) { in 0f..0.5f -> 0; in 0.5f..0.85f -> 1; else -> 2 }
        val depth = 0.5f + f.layer * 0.45f
        f.r = (1.1f + rnd.nextFloat() * 1.3f) * depth * dp
        f.speed = (26f + rnd.nextFloat() * 30f) * depth * dp
        f.phase = rnd.nextFloat() * 6.28f
        f.x = rnd.nextFloat() * w
        f.y = if (anywhere) rnd.nextFloat() * h else -f.r * 4f
    }

    private fun spawnDrop() {
        if (dropCount >= min(quality.maxDrops, MAX_DROPS)) return
        val d = drops[dropCount++]
        d.r = (3.5f + rnd.nextFloat() * rnd.nextFloat() * 8f) * dp
        d.x = rnd.nextFloat() * w
        // Most drops gather in the sky window above the content.
        d.y = if (rnd.nextFloat() < 0.72f) rnd.nextFloat() * horizon * 1.6f else rnd.nextFloat() * h
        d.vy = 0f
        d.sliding = false
        d.trail = 0f
    }

    private fun removeDrop(index: Int) {
        val last = dropCount - 1
        if (index != last) {
            val a = drops[index]; val b = drops[last]
            a.x = b.x; a.y = b.y; a.r = b.r; a.vy = b.vy; a.sliding = b.sliding; a.trail = b.trail
        }
        dropCount = last
    }

    fun step(dt: Float) {
        if (w <= 0f) return
        time += dt
        val wind = windPx()
        for (i in 0 until rainCount()) {
            val s = streaks[i]
            val layerWind = wind * (0.6f + s.layer * 0.25f)
            s.y += s.speed * dt
            s.x += layerWind * dt
            if (s.y - s.len > h || s.x < -60f * dp || s.x > w + 60f * dp) resetStreak(s, false)
        }
        for (i in 0 until snowCount()) {
            val f = flakes[i]
            f.y += f.speed * dt
            f.x += (wind * 0.3f + sin(time * 1.3f + f.phase) * 14f * dp) * dt
            if (f.y > h + f.r * 4f) resetFlake(f, false)
            if (f.x < -10f * dp) f.x += w + 20f * dp else if (f.x > w + 10f * dp) f.x -= w + 20f * dp
        }
        val cloudSpeed = (0.006f + abs(recipe.wind) * 0.018f) * (if (recipe.wind < 0f) -1f else 1f)
        clouds.forEach { c ->
            c.x += cloudSpeed * c.speed * (0.6f + c.layer * 0.35f) * dt
            if (c.x > 1.25f) c.x -= 1.5f else if (c.x < -0.25f) c.x += 1.5f
        }
        fogBands.forEach { f ->
            f.x += 0.01f * f.speed * dt * (if (f.layer % 2 == 0) 1f else -1f)
            if (f.x > 1.3f) f.x -= 1.6f else if (f.x < -0.3f) f.x += 1.6f
        }
        stepDrops(dt)
        stepLightning(dt)
        stepShootingStar(dt)
    }

    private fun stepDrops(dt: Float) {
        if (recipe.glassDrops <= 0f) {
            dropCount = 0
            wiper = -1f
            return
        }
        val spawnRate = recipe.glassDrops * (if (recipe.rain > 0f) 2.6f else 0.4f)
        if (rnd.nextFloat() < spawnRate * dt) spawnDrop()
        var i = 0
        while (i < dropCount) {
            val d = drops[i]
            if (!d.sliding && d.r > 8f * dp && rnd.nextFloat() < 0.05f * dt) d.sliding = true
            if (d.sliding) {
                d.vy = min(d.vy + 120f * dp * dt, 150f * dp)
                d.y += d.vy * dt
                d.x += sin(time * 3f + d.r) * 6f * dp * dt
                d.trail += d.vy * dt
                // A sliding drop leaves small beads behind, like water on a real window.
                if (d.trail > 26f * dp && dropCount < min(quality.maxDrops, MAX_DROPS)) {
                    d.trail = 0f
                    val bead = drops[dropCount++]
                    bead.x = d.x; bead.y = d.y - d.r * 1.6f; bead.r = d.r * 0.34f
                    bead.vy = 0f; bead.sliding = false; bead.trail = 0f
                    d.r *= 0.96f
                }
                if (d.y - d.r > h || d.r < 2.5f * dp) { removeDrop(i); continue }
            }
            i++
        }

        if (wiper < 0f) {
            if (quality != SkyQuality.LOW && recipe.rain > 0f) {
                wiperCooldown -= dt
                if (wiperCooldown <= 0f) wiper = 0f
            }
            return
        }
        val before = wiperAngle(wiper)
        wiper += dt / WIPER_SECONDS
        val after = wiperAngle(min(wiper, 2f))
        val lo = min(before, after) - 0.04f
        val hi = max(before, after) + 0.04f
        val pivotX = w / 2f
        val pivotY = wiperPivotY()
        val reach = wiperLength()
        var j = 0
        while (j < dropCount) {
            val d = drops[j]
            val dist = hypot(d.x - pivotX, d.y - pivotY)
            val angle = atan2(d.x - pivotX, pivotY - d.y)
            if (dist in reach * 0.28f..reach && angle in lo..hi) { removeDrop(j); continue }
            j++
        }
        if (wiper >= 2f) {
            wiper = -1f
            wiperCooldown = 14f + rnd.nextFloat() * 10f
        }
    }

    private fun wiperPivotY() = horizon * 2.7f
    private fun wiperLength() = hypot(w / 2f, wiperPivotY()) * 1.02f
    private fun wiperAngle(progress: Float): Float {
        val p = if (progress <= 1f) progress else 2f - progress
        val eased = (1f - cos(p * PI.toFloat())) / 2f
        val limit = atan2(w / 2f, wiperPivotY()) + 0.06f
        return -limit + eased * 2f * limit
    }

    private fun stepLightning(dt: Float) {
        if (flashTime >= 0f) {
            flashTime += dt
            if (flashTime > 1.1f) flashTime = -1f
        }
        if (!recipe.storm || !lightningAllowed || quality == SkyQuality.LOW) return
        lightningTimer -= dt
        if (lightningTimer <= 0f) {
            // Photosensitive-safe pacing: never closer than 6 s, gentle amplitude.
            lightningTimer = 6f + rnd.nextFloat() * 8f
            flashTime = 0f
            buildBolt()
        }
    }

    private fun stepShootingStar(dt: Float) {
        if (shootingProgress >= 0f) {
            shootingProgress += dt / 0.9f
            if (shootingProgress > 1f) shootingProgress = -1f
            return
        }
        if (quality != SkyQuality.HIGH || recipe.starVisibility < 0.5f) return
        shootingTimer -= dt
        if (shootingTimer <= 0f) {
            shootingTimer = 22f + rnd.nextFloat() * 26f
            shootingProgress = 0f
            shootingX = w * (0.2f + rnd.nextFloat() * 0.6f)
            shootingY = horizon * (0.1f + rnd.nextFloat() * 0.3f)
        }
    }

    private fun buildBolt() {
        bolt.reset()
        var x = w * (0.15f + rnd.nextFloat() * 0.7f)
        var y = horizon * 0.15f
        bolt.moveTo(x, y)
        val bottom = horizon * (1.05f + rnd.nextFloat() * 0.25f)
        while (y < bottom) {
            y += (6f + rnd.nextFloat() * 10f) * dp
            x += (rnd.nextFloat() - 0.5f) * 18f * dp
            bolt.lineTo(x, y)
        }
        boltBuilt = true
    }

    private fun flashAlpha(): Float {
        val t = flashTime
        if (t < 0f) return 0f
        return when {
            t < 0.05f -> t / 0.05f
            t < 0.12f -> 1f - (t - 0.05f) / 0.07f * 0.8f
            t < 0.18f -> 0.2f + (t - 0.12f) / 0.06f * 0.55f
            else -> 0.75f * (1f - ((t - 0.18f) / 0.92f)).coerceAtLeast(0f)
        }
    }

    private fun buildRidges() {
        fun ridge(path: Path, base: Float, amp: Float, seed: Int, cap: Path?) {
            path.reset()
            cap?.reset()
            val r = Random(seed)
            val p1 = r.nextFloat() * 6f; val p2 = r.nextFloat() * 6f; val p3 = r.nextFloat() * 6f
            val steps = 64
            val floor = min(h, horizon * 1.6f)
            path.moveTo(0f, floor)
            for (i in 0..steps) {
                val x = w * i / steps
                val u = i.toFloat() / steps
                val y = base - amp * (0.55f * sin(u * 5.1f + p1) + 0.3f * sin(u * 11.7f + p2) + 0.15f * sin(u * 23f + p3) + 0.4f)
                path.lineTo(x, y)
                if (cap != null) { if (i == 0) cap.moveTo(x, y) else cap.lineTo(x, y) }
            }
            path.lineTo(w, floor)
            path.close()
        }
        ridge(ridgeFar, horizon * 0.98f, horizon * 0.14f, 11, ridgeCap)
        ridge(ridgeNear, horizon * 1.04f, horizon * 0.08f, 23, null)
    }

    private fun tint(color: Int): ColorFilter =
        tintCache.getOrPut(color) {
            if (tintCache.size > 48) tintCache.clear()
            ColorFilter.tint(Color(color), BlendMode.Modulate)
        }

    // ───────────────────────────── drawing ─────────────────────────────

    /**
     * Slow-changing scenery: gradient, sun, moon, distant stars and ridges. The host keeps it
     * in a cached offscreen layer, so it is only re-rendered when the palette or weather changes.
     */
    fun DrawScope.drawStatic(palette: SkyPalette, layer: SkyLayer) {
        if (w <= 0f || layer != SkyLayer.FULL) return
        drawGradient(palette)
        drawStars(twinkling = false)
        drawSun(palette)
        drawMoon()
        drawRidges(palette)
        drawChromeScrim(palette)
    }

    /** Everything that moves each frame, drawn above the cached scenery. */
    fun DrawScope.drawDynamic(palette: SkyPalette, layer: SkyLayer) {
        if (w <= 0f) return
        val full = layer == SkyLayer.FULL
        if (full) {
            drawStars(twinkling = true)
            drawClouds(palette, backLayer = true, alphaScale = 1f)
            drawFog(palette, 1f)
            drawClouds(palette, backLayer = false, alphaScale = 1f)
        } else {
            drawClouds(palette, backLayer = false, alphaScale = 0.55f)
            drawFog(palette, 0.7f)
        }
        drawLightning(full)
        drawSnow()
        drawRain()
        drawDrops()
        drawWiper()
    }

    private fun DrawScope.drawGradient(p: SkyPalette) {
        val hz = (horizon / h).coerceIn(0.05f, 0.6f)
        val bgKey = (h.toRawBits().toLong() shl 32) xor
            (horizon.toRawBits().toLong() shl 16) xor
            p.zenith.toLong() xor
            (p.mid.toLong() shl 8) xor
            (p.horizon.toLong() shl 16) xor
            (p.deep.toLong() shl 24)
        val existingBg = cachedBgBrush
        val brush = if (existingBg != null && cachedBgKey == bgKey) {
            existingBg
        } else {
            Brush.verticalGradient(
                0f to Color(p.zenith),
                hz * 0.55f to Color(p.mid),
                hz to Color(p.horizon),
                min(hz + 0.1f, 0.9f) to Color(SkyPalette.lerp(p.horizon, p.deep, 0.72f)),
                min(hz + 0.42f, 0.97f) to Color(p.deep),
                1f to Color(SkyPalette.lerp(p.deep, 0xFF000000.toInt(), 0.35f)),
                startY = 0f,
                endY = h
            ).also {
                cachedBgBrush = it
                cachedBgKey = bgKey
            }
        }
        drawRect(brush)
        // Horizon bloom where the sun is low: warm light spreading along the ridge line.
        val bloom = recipe.sunVisibility * (1f - SkyMath.smoothstep(0.05f, 0.3f, SkyMath.sunHeight(conditions))) +
            0.25f * (1f - recipe.night)
        if (bloom > 0.02f) {
            val arc = SkyMath.arcProgress(conditions)
            val sunX = w * (0.1f + 0.8f * arc)
            val bloomKey = (w.toRawBits().toLong() shl 32) xor
                (horizon.toRawBits().toLong() shl 16) xor
                p.glow.toLong() xor
                ((bloom * 255f).roundToInt().toLong() shl 12) xor
                ((arc * 255f).roundToInt().toLong() shl 20)
            val existingBloom = cachedBloomBrush
            val bloomBrush = if (existingBloom != null && cachedBloomKey == bloomKey) {
                existingBloom
            } else {
                Brush.radialGradient(
                    listOf(Color(p.glow).copy(alpha = 0.55f * bloom.coerceAtMost(1f)), Color.Transparent),
                    center = Offset(sunX, horizon),
                    radius = w * 0.55f
                ).also {
                    cachedBloomBrush = it
                    cachedBloomKey = bloomKey
                }
            }
            drawRect(
                bloomBrush,
                topLeft = Offset(0f, 0f),
                size = androidx.compose.ui.geometry.Size(w, horizon * 2.2f)
            )
        }
    }

    /** Keeps white clock and widget text readable on bright snow, fog and noon skies. */
    private fun DrawScope.drawChromeScrim(p: SkyPalette) {
        val mid = p.mid
        val lum = (((mid shr 16) and 0xFF) * 0.299f + ((mid shr 8) and 0xFF) * 0.587f + (mid and 0xFF) * 0.114f) / 255f
        val a = ((lum - 0.22f) * 0.85f).coerceIn(0f, 0.42f)
        if (a < 0.02f) return
        val existingScrim = cachedScrimBrush
        val scrimBrush = if (existingScrim != null && abs(cachedScrimAlpha - a) < 0.005f && abs(cachedScrimHorizon - horizon) < 0.5f) {
            existingScrim
        } else {
            Brush.verticalGradient(
                0f to Color(0xFF060B16).copy(alpha = a),
                0.5f to Color(0xFF060B16).copy(alpha = a * 0.6f),
                0.82f to Color(0xFF060B16).copy(alpha = a * 0.42f),
                1f to Color.Transparent,
                startY = 0f,
                endY = horizon * 1.25f
            ).also {
                cachedScrimBrush = it
                cachedScrimAlpha = a
                cachedScrimHorizon = horizon
            }
        }
        drawRect(
            scrimBrush,
            size = androidx.compose.ui.geometry.Size(w, horizon * 1.25f)
        )
    }

    private fun DrawScope.drawStars(twinkling: Boolean) {
        val vis = recipe.starVisibility
        if (vis < 0.02f) return
        val count = (MAX_STARS * (0.4f + 0.6f * quality.particleScale)).toInt()
        val animated = quality != SkyQuality.STATIC
        for (i in 0 until count) {
            // A few bright stars twinkle above the ridges; the rest stay in the cached layer.
            val twinkler = animated && i < TWINKLERS
            if (twinkler != twinkling) continue
            val s = stars[i]
            val y = if (twinkler) s.ny / 0.62f * horizon * 0.68f else s.ny / 0.62f * horizon * 1.02f
            val alpha = if (twinkler) 0.55f + 0.45f * sin(time * s.speed + s.phase) else 0.78f
            drawCircle(
                color = if (s.warm) WARM_STAR else Color.White,
                radius = s.r * dp * if (twinkler) 1.15f else 1f,
                center = Offset(s.nx * w, y),
                alpha = (vis * alpha).coerceIn(0f, 1f)
            )
        }
        if (twinkling && shootingProgress >= 0f) {
            val p = shootingProgress
            val len = 120f * dp
            val head = Offset(shootingX + p * 260f * dp, shootingY + p * 90f * dp)
            val tail = Offset(head.x - len * 0.94f, head.y - len * 0.33f)
            drawLine(
                Brush.linearGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.85f * (1f - p))), tail, head),
                tail, head, strokeWidth = 1.6f * dp, cap = StrokeCap.Round
            )
        }
    }

    private fun DrawScope.drawSun(p: SkyPalette) {
        val vis = recipe.sunVisibility
        if (vis < 0.02f) return
        val prog = SkyMath.arcProgress(conditions)
        val r = (horizon * 0.17f).coerceIn(10f * dp, 34f * dp)
        val cx = w * (0.1f + 0.8f * prog)
        val cy = horizon + r * 0.35f - sin(prog * PI.toFloat()) * horizon * 0.46f
        val glow = sprites.glow
        drawSprite(glow, cx, cy, r * 9f, r * 9f, 0.5f * vis, tint(p.glow))
        drawSprite(glow, cx, cy, r * 3.2f, r * 3.2f, 0.85f * vis, tint(p.sunCore))
        if (recipe.sunRays > 0.15f && quality != SkyQuality.LOW) {
            rays.reset()
            val spin = 0.2f
            val reach = horizon * 2.4f
            for (i in 0 until 9) {
                val a = spin + i * (2f * PI.toFloat() / 9f)
                val spread = 0.06f + (i % 3) * 0.025f
                rays.moveTo(cx, cy)
                rays.lineTo(cx + cos(a - spread) * reach, cy + sin(a - spread) * reach)
                rays.lineTo(cx + cos(a + spread) * reach, cy + sin(a + spread) * reach)
                rays.close()
            }
            drawPath(rays, Brush.radialGradient(
                listOf(Color(p.sunCore).copy(alpha = 0.2f * recipe.sunRays), Color.Transparent),
                center = Offset(cx, cy), radius = reach))
        }
        drawCircle(Color(p.sunCore), r, Offset(cx, cy), alpha = vis)
        drawCircle(Color.White, r * 0.72f, Offset(cx, cy), alpha = 0.55f * vis)
    }

    private fun DrawScope.drawMoon() {
        val vis = recipe.moonVisibility
        if (vis < 0.02f) return
        val prog = SkyMath.moonArc(conditions) ?: return
        val r = (horizon * 0.12f).coerceIn(8f * dp, 22f * dp)
        val cx = w * (0.12f + 0.76f * prog)
        val cy = horizon * 0.95f - sin(prog * PI.toFloat()) * horizon * 0.5f
        drawSprite(sprites.glow, cx, cy, r * 7f, r * 7f, 0.32f * vis, tint(0xFFB8C8F0.toInt()))
        drawCircle(MOON_DARK, r, Offset(cx, cy), alpha = 0.55f * vis)
        val illumination = SkyMath.moonIllumination(recipe.moonPhase)
        if (illumination >= 0.96f) {
            drawCircle(MOON_LIGHT, r, Offset(cx, cy), alpha = vis)
            drawCircle(MOON_MARIA, r * 0.28f, Offset(cx - r * 0.25f, cy - r * 0.2f), alpha = 0.6f * vis)
            drawCircle(MOON_MARIA, r * 0.18f, Offset(cx + r * 0.3f, cy + r * 0.25f), alpha = 0.5f * vis)
            drawCircle(MOON_MARIA, r * 0.12f, Offset(cx + r * 0.05f, cy + r * 0.48f), alpha = 0.45f * vis)
        } else if (illumination > 0.04f) {
            buildMoonPath(cx, cy, r, recipe.moonPhase)
            clipPath(moonLit) {
                drawCircle(MOON_LIGHT, r, Offset(cx, cy), alpha = vis)
                drawCircle(MOON_MARIA, r * 0.28f, Offset(cx - r * 0.25f, cy - r * 0.2f), alpha = 0.6f * vis)
                drawCircle(MOON_MARIA, r * 0.18f, Offset(cx + r * 0.3f, cy + r * 0.25f), alpha = 0.5f * vis)
                drawCircle(MOON_MARIA, r * 0.12f, Offset(cx + r * 0.05f, cy + r * 0.48f), alpha = 0.45f * vis)
            }
        }
    }

    /** Lit part of the moon: one limb half-circle closed by the terminator half-ellipse. */
    private fun buildMoonPath(cx: Float, cy: Float, r: Float, phase: Float) {
        moonLit.reset()
        val waxing = phase < 0.5f
        val k = SkyMath.moonIllumination(phase)
        val a = r * abs(1f - 2f * k)
        val limb = Rect(cx - r, cy - r, cx + r, cy + r)
        val term = Rect(cx - a, cy - r, cx + a, cy + r)
        moonLit.moveTo(cx, cy - r)
        if (waxing) {
            moonLit.arcTo(limb, -90f, 180f, false)
            moonLit.arcTo(term, 90f, if (k < 0.5f) -180f else 180f, false)
        } else {
            moonLit.arcTo(limb, -90f, -180f, false)
            moonLit.arcTo(term, 90f, if (k < 0.5f) 180f else -180f, false)
        }
        moonLit.close()
    }

    private fun DrawScope.drawClouds(p: SkyPalette, backLayer: Boolean, alphaScale: Float) {
        val cover = recipe.cloudCover
        if (cover < 0.04f) return
        val count = (MAX_CLOUDS * min(1f, 0.25f + cover) * (0.55f + 0.45f * quality.particleScale)).toInt().coerceAtLeast(1)
        val filter = tint(if (flashTime >= 0f) SkyPalette.lerp(p.cloudLight, 0xFFFFFFFF.toInt(), flashAlpha() * 0.7f) else p.cloudLight)
        for (i in 0 until count) {
            val c = clouds[i]
            if ((c.layer == 0) != backLayer) continue
            val ch = horizon * (0.42f + 0.22f * c.scale) * (0.85f + cover * 0.35f)
            val cw = ch * SkySprites.CLOUD_W / SkySprites.CLOUD_H
            val cx = c.x * w
            // Keep the bright bank above the first shelf even at maximum cloud cover.
            val cy = horizon * (0.04f + c.yFrac * 0.56f + c.layer * 0.04f)
            val alpha = (0.45f + 0.22f * c.layer) * min(1f, cover * 1.4f) * alphaScale
            drawSprite(sprites.clouds[c.variant], cx, cy, cw, ch, alpha, filter)
        }
    }

    private fun DrawScope.drawRidges(p: SkyPalette) {
        drawPath(ridgeFar, Color(p.ridgeFar))
        if (recipe.snow > 0f) {
            drawPath(ridgeCap, SNOW_CAP, style = Stroke(width = 1.4f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round), alpha = 0.3f)
        }
        drawPath(ridgeNear, Color(p.ridgeNear))
        val ridgeKey = (horizon.toRawBits().toLong() shl 24) xor p.ridgeNear.toLong() xor (p.deep.toLong() shl 8)
        val existingRidge = cachedRidgeFadeBrush
        val ridgeBrush = if (existingRidge != null && cachedRidgeFadeKey == ridgeKey) {
            existingRidge
        } else {
            Brush.verticalGradient(
                listOf(Color(p.ridgeNear), Color(p.deep)),
                startY = horizon * 1.04f,
                endY = horizon * 2.3f
            ).also {
                cachedRidgeFadeBrush = it
                cachedRidgeFadeKey = ridgeKey
            }
        }
        drawRect(
            ridgeBrush,
            topLeft = Offset(0f, horizon * 1.04f),
            size = androidx.compose.ui.geometry.Size(w, h - horizon * 1.04f)
        )
    }

    private fun DrawScope.drawFog(p: SkyPalette, alphaScale: Float) {
        val fog = recipe.fog
        if (fog < 0.05f) return
        val filter = tint(SkyPalette.lerp(p.horizon, 0xFFFFFFFF.toInt(), 0.35f))
        fogBands.forEach { f ->
            val fw = w * 0.95f * f.scale
            val fh = horizon * 1.1f
            drawSprite(sprites.fog, f.x * w, horizon * f.yFrac, fw, fh, fog * 0.62f * alphaScale, filter)
        }
    }

    private fun DrawScope.drawLightning(full: Boolean) {
        if (flashTime < 0f) return
        val a = flashAlpha()
        if (boltBuilt && full && quality == SkyQuality.HIGH && flashTime < 0.3f) {
            drawPath(bolt, BOLT_GLOW, style = Stroke(width = 8f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round), alpha = 0.3f * a)
            drawPath(bolt, Color.White, style = Stroke(width = 2f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round), alpha = 0.9f * a)
        }
        drawRect(FLASH, alpha = a * if (full) 0.2f else 0.12f)
        if (full) drawRect(FLASH, size = androidx.compose.ui.geometry.Size(w, horizon * 1.4f), alpha = a * 0.25f)
    }

    private fun DrawScope.drawRain() {
        val count = rainCount()
        if (count == 0) return
        val wind = windPx()
        for (i in 0 until count) {
            val s = streaks[i]
            val dx = wind * (0.6f + s.layer * 0.25f) / s.speed * s.len
            drawLine(
                color = Color.White,
                start = Offset(s.x, s.y),
                end = Offset(s.x + dx, s.y + s.len),
                strokeWidth = (0.85f + s.layer * 0.5f) * dp,
                cap = StrokeCap.Round,
                alpha = 0.2f + s.layer * 0.14f
            )
        }
    }

    private fun DrawScope.drawSnow() {
        val count = snowCount()
        if (count == 0) return
        for (i in 0 until count) {
            val f = flakes[i]
            if (f.layer == 2) {
                drawSprite(sprites.softDot, f.x, f.y, f.r * 5f, f.r * 5f, 0.85f, null)
            } else {
                drawCircle(Color.White, f.r, Offset(f.x, f.y), alpha = 0.5f + f.layer * 0.25f)
            }
        }
    }

    private fun DrawScope.drawDrops() {
        for (i in 0 until dropCount) {
            val d = drops[i]
            val dw = d.r * 2f
            val dh = d.r * if (d.sliding) 2.7f else 2.3f
            drawSprite(sprites.drop, d.x, d.y, dw, dh, 0.92f, null)
        }
    }

    private fun DrawScope.drawWiper() {
        if (wiper < 0f) return
        val angle = wiperAngle(min(wiper, 2f))
        val px = w / 2f
        val py = wiperPivotY()
        val len = wiperLength()
        fun at(radius: Float) = Offset(px + sin(angle) * radius, py - cos(angle) * radius)
        val bladeStart = at(len * 0.3f)
        val tip = at(len)
        val shadow = Offset(3f * dp, 4f * dp)
        drawLine(WIPER_SHADOW, bladeStart + shadow, tip + shadow, strokeWidth = 7f * dp, cap = StrokeCap.Round)
        drawLine(WIPER_ARM, Offset(px, py), bladeStart, strokeWidth = 3.4f * dp, cap = StrokeCap.Round)
        drawLine(WIPER_BLADE, bladeStart, tip, strokeWidth = 5f * dp, cap = StrokeCap.Round)
        drawLine(Color.White, bladeStart, tip, strokeWidth = 1.1f * dp, cap = StrokeCap.Round, alpha = 0.22f)
    }

    private fun DrawScope.drawSprite(image: ImageBitmap, cx: Float, cy: Float, dw: Float, dh: Float, alpha: Float, filter: ColorFilter?) {
        if (alpha <= 0.01f || dw < 1f || dh < 1f) return
        drawImage(
            image = image,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(image.width, image.height),
            dstOffset = IntOffset((cx - dw / 2f).roundToInt(), (cy - dh / 2f).roundToInt()),
            dstSize = IntSize(dw.roundToInt(), dh.roundToInt()),
            alpha = alpha.coerceIn(0f, 1f),
            colorFilter = filter
        )
    }

    companion object {
        const val MAX_RAIN = 170
        const val MAX_SNOW = 150
        const val MAX_STARS = 110
        const val MAX_CLOUDS = 9
        const val MAX_DROPS = 26
        const val TWINKLERS = 18
        const val WIPER_SECONDS = 0.8f
        private val WARM_STAR = Color(0xFFFFE2B8)
        private val MOON_LIGHT = Color(0xFFF3EFE2)
        private val MOON_DARK = Color(0xFF1C2333)
        private val MOON_MARIA = Color(0xFFC9C3B2)
        private val SNOW_CAP = Color(0xFFF4F8FF)
        private val BOLT_GLOW = Color(0xFFB9C9FF)
        private val FLASH = Color(0xFFDDE6FF)
        private val WIPER_ARM = Color(0xFF20242C)
        private val WIPER_BLADE = Color(0xFF15181E)
        private val WIPER_SHADOW = Color(0x59000000)
    }
}
