package com.moalfarras.moplayer.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import java.util.Locale
import kotlin.math.sin
import kotlin.random.Random

/** How the home backdrop reacts to the weather (real reading or the manual preview). */
internal enum class WeatherMood { CLEAR, CLOUDY, RAIN, STORM, SNOW, FOG, NONE }

/** The mood for a weather condition text from the site, Open-Meteo or the manual effect. */
internal fun weatherMood(condition: String): WeatherMood {
    val c = condition.lowercase(Locale.ROOT)
    return when {
        c.isBlank() -> WeatherMood.NONE
        "thunder" in c || "storm" in c -> WeatherMood.STORM
        "snow" in c || "sleet" in c || "blizzard" in c || "ice" in c -> WeatherMood.SNOW
        "rain" in c || "drizzle" in c || "shower" in c -> WeatherMood.RAIN
        "fog" in c || "mist" in c || "haze" in c || "smoke" in c || "dust" in c -> WeatherMood.FOG
        "cloud" in c || "overcast" in c -> WeatherMood.CLOUDY
        "clear" in c || "sun" in c -> WeatherMood.CLEAR
        else -> WeatherMood.NONE
    }
}

/**
 * A light weather layer over the home backdrop: a tint for every mood, plus falling rain or snow
 * (and storm flashes) when [animate] allows motion. Only a few dozen strokes on their own layer,
 * so weak TVs keep D-pad focus smooth; with motion off it stays a still tint.
 */
@Composable
fun WeatherAmbience(condition: String, animate: Boolean, night: Boolean, modifier: Modifier = Modifier) {
    val mood = remember(condition) { weatherMood(condition) }
    // A clear night keeps the photo as it is: the warm glow is a daytime sun.
    if (mood == WeatherMood.NONE || (night && mood == WeatherMood.CLEAR)) return
    Box(modifier.fillMaxSize().background(moodTint(mood)))
    if (!animate) return
    when (mood) {
        WeatherMood.RAIN -> RainLayer(storm = false)
        WeatherMood.STORM -> RainLayer(storm = true)
        WeatherMood.SNOW -> SnowLayer()
        else -> Unit
    }
}

private fun moodTint(mood: WeatherMood): Brush = when (mood) {
    WeatherMood.CLEAR -> Brush.radialGradient(
        listOf(Color(0x2EFFC46B), Color.Transparent),
        center = Offset(Float.POSITIVE_INFINITY, 0f),
        radius = 1400f,
    )
    WeatherMood.CLOUDY -> Brush.verticalGradient(listOf(Color(0x332E3846), Color.Transparent))
    WeatherMood.FOG -> Brush.verticalGradient(listOf(Color(0x40B8C2CC), Color(0x1AB8C2CC), Color.Transparent))
    WeatherMood.RAIN -> Brush.verticalGradient(listOf(Color(0x3324364F), Color(0x14101822)))
    WeatherMood.STORM -> Brush.verticalGradient(listOf(Color(0x4A1E1833), Color(0x1A0E0B18)))
    WeatherMood.SNOW -> Brush.verticalGradient(listOf(Color(0x2ED9E6F5), Color.Transparent))
    WeatherMood.NONE -> Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
}

private class Drop(val x: Float, val y: Float, val speed: Float, val length: Float, val alpha: Float)

@Composable
private fun RainLayer(storm: Boolean) {
    val drops = remember(storm) {
        List(if (storm) 56 else 42) {
            Drop(
                x = Random.nextFloat(),
                y = Random.nextFloat(),
                speed = Random.nextFloat() * 0.6f + 0.8f,
                length = Random.nextFloat() * 18f + 14f,
                alpha = Random.nextFloat() * 0.14f + 0.08f,
            )
        }
    }
    val transition = rememberInfiniteTransition(label = "rain")
    val fall = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_100, easing = LinearEasing), RepeatMode.Restart),
        label = "rain-fall",
    )
    val flash = transition.animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            keyframes {
                durationMillis = 7_000
                0f at 0
                0f at 5_600
                0.22f at 5_680
                0f at 5_820
                0.12f at 5_900
                0f at 6_100
            },
        ),
        label = "storm-flash",
    )
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val w = size.width
        val h = size.height
        val t = fall.value
        drops.forEach { d ->
            val y = ((d.y + t * d.speed) % 1f) * (h + d.length) - d.length
            val x = d.x * w
            drawLine(
                color = Color.White.copy(alpha = d.alpha),
                start = Offset(x, y),
                end = Offset(x - d.length * 0.22f, y + d.length),
                strokeWidth = 1.4f,
                cap = StrokeCap.Round,
            )
        }
        if (storm && flash.value > 0f) drawRect(Color.White.copy(alpha = flash.value))
    }
}

@Composable
private fun SnowLayer() {
    val flakes = remember {
        List(38) {
            Drop(
                x = Random.nextFloat(),
                y = Random.nextFloat(),
                speed = Random.nextFloat() * 0.5f + 0.5f,
                length = Random.nextFloat() * 2.2f + 1.3f,
                alpha = Random.nextFloat() * 0.35f + 0.25f,
            )
        }
    }
    val transition = rememberInfiniteTransition(label = "snow")
    val fall = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(12_000, easing = LinearEasing), RepeatMode.Restart),
        label = "snow-fall",
    )
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val w = size.width
        val h = size.height
        val t = fall.value
        flakes.forEachIndexed { index, f ->
            val y = ((f.y + t * f.speed) % 1f) * h
            val drift = sin((t * 6.283f) + index) * 18f
            drawCircle(Color.White.copy(alpha = f.alpha), radius = f.length, center = Offset(f.x * w + drift, y))
        }
    }
}

/** Night in the weather city (19:00-06:00), so a clear evening sky gets no daytime sun glow. */
internal fun isLocalNight(zoneId: String, now: java.time.Instant = java.time.Instant.now()): Boolean {
    val hour = runCatching { now.atZone(java.time.ZoneId.of(zoneId)).hour }
        .getOrElse { now.atZone(java.time.ZoneId.systemDefault()).hour }
    return hour < 6 || hour >= 19
}
