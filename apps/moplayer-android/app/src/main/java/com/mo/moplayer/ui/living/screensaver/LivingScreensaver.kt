package com.mo.moplayer.ui.living.screensaver

import android.content.res.Configuration
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import androidx.annotation.DrawableRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.mo.moplayer.R
import com.mo.moplayer.ui.living.sky.LivingSky
import com.mo.moplayer.ui.living.sky.LivingSkyState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One title the screensaver can show: a wide backdrop when the provider has one, else its poster. */
data class ScreensaverSlide(
    val id: String,
    val title: String,
    val meta: String?,
    val backdropUrl: String?,
    val posterUrl: String?
)

data class ScreensaverWeather(
    val temperature: Int,
    val condition: String,
    val place: String,
    @param:DrawableRes val icon: Int
)

/** Inputs for one screensaver surface. Mutate on the main thread. */
@Stable
class ScreensaverState {
    var slides by mutableStateOf<List<ScreensaverSlide>>(emptyList())
    var index by mutableIntStateOf(0)
    var weather by mutableStateOf<ScreensaverWeather?>(null)
    var use24Hours by mutableStateOf(true)
    var accent by mutableIntStateOf(0xFF4F8BFF.toInt())
    var background by mutableIntStateOf(0xFF081625.toInt())
    /** False keeps a plain ground (Pure, Noir) instead of the weather sky. */
    var showSky by mutableStateOf(true)
    /** Cross-fades and the burn-in drift animate only when motion is allowed. */
    var motion by mutableStateOf(true)
    var slideSeconds by mutableIntStateOf(12)
    /** Artwork decode width; constrained TVs ask for less. */
    var artWidthPx by mutableIntStateOf(1280)
    var running by mutableStateOf(false)
    /** Remote hints; the system screensaver closes on any key, so it hides them. */
    var showHints by mutableStateOf(true)
    val sky = LivingSkyState(seed = 23L)

    val current: ScreensaverSlide? get() = slides.getOrNull(index)
}

@Composable
fun LivingScreensaver(state: ScreensaverState) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val accent = Color(state.accent)
    val ground = Color(state.background)

    LaunchedEffect(state.running, state.slides.size, state.slideSeconds) {
        if (!state.running || state.slides.size < 2) return@LaunchedEffect
        while (isActive) {
            delay(state.slideSeconds * 1_000L)
            state.index = (state.index + 1) % state.slides.size
        }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.running) {
        while (isActive && state.running) {
            now = System.currentTimeMillis()
            delay(60_000L - now % 60_000L + 50L)
        }
    }
    // Slow drift keeps static text from marking OLED and plasma panels.
    var driftStep by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.running) {
        while (isActive && state.running) {
            delay(60_000L)
            driftStep++
        }
    }
    val driftX by animateDpAsState(DRIFT[driftStep % DRIFT.size].first.dp, tween(if (state.motion) 6_000 else 0), label = "drift_x")
    val driftY by animateDpAsState(DRIFT[driftStep % DRIFT.size].second.dp, tween(if (state.motion) 6_000 else 0), label = "drift_y")

    BoxWithConstraints(Modifier.fillMaxSize().background(ground)) {
        val heightPx = with(LocalDensity.current) { maxHeight.toPx() }
        if (state.showSky) {
            SideEffect { state.sky.horizonPx = heightPx * 0.8f }
            LivingSky(state.sky, Modifier.fillMaxSize())
        }

        Crossfade(
            targetState = state.current,
            animationSpec = tween(if (state.motion) 1_400 else 0),
            modifier = Modifier.fillMaxSize(),
            label = "screensaver_art"
        ) { slide ->
            when {
                slide?.backdropUrl != null -> Artwork(slide.backdropUrl, state.artWidthPx, rtl)
                slide?.posterUrl != null -> PosterCard(slide.posterUrl, state.artWidthPx, state.motion, state.slideSeconds)
            }
        }

        // Legibility: darken behind the text column and along the bottom edge only.
        val side = listOf(ground.copy(alpha = 0.78f), ground.copy(alpha = 0.42f), Color.Transparent)
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(if (rtl) side.reversed() else side)
            )
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0.55f to Color.Transparent, 1f to ground.copy(alpha = 0.82f))
            )
        )

        val display = FontFamily(Font(if (rtl) R.font.cairo_semibold else R.font.outfit_medium))
        val body = FontFamily(Font(if (rtl) R.font.cairo_medium else R.font.dmsans_medium))
        val shadow = Shadow(Color.Black.copy(alpha = 0.45f), blurRadius = 18f)

        Column(
            Modifier
                .align(Alignment.BottomStart)
                .offset(driftX, driftY)
                .padding(start = 88.dp, end = 88.dp, bottom = 64.dp)
                .widthIn(max = 760.dp)
        ) {
            Text(
                text = clockText(now, state.use24Hours),
                style = TextStyle(
                    fontFamily = FontFamily(Font(R.font.outfit_medium)),
                    fontSize = 124.sp,
                    letterSpacing = (-3).sp,
                    color = Color.White,
                    shadow = shadow,
                    textDirection = TextDirection.Ltr
                )
            )
            val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
            Text(
                text = dateText(now, locale),
                style = TextStyle(fontFamily = body, fontSize = 26.sp, color = Color.White.copy(alpha = 0.86f), shadow = shadow)
            )
            state.weather?.let { weather ->
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(weather.icon), contentDescription = null, modifier = Modifier.size(40.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = listOf("${weather.temperature}°", weather.condition, weather.place)
                            .filter { it.isNotBlank() }.joinToString("  ·  "),
                        style = TextStyle(fontFamily = body, fontSize = 22.sp, color = Color.White.copy(alpha = 0.9f), shadow = shadow),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            state.current?.let { slide ->
                Spacer(Modifier.height(44.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.screensaver_eyebrow),
                        style = TextStyle(fontFamily = body, fontSize = 15.sp, color = Color.White.copy(alpha = 0.78f), letterSpacing = 1.2.sp)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Crossfade(targetState = slide, animationSpec = tween(if (state.motion) 700 else 0), label = "screensaver_title") { shown ->
                    Column {
                        Text(
                            text = shown.title,
                            style = TextStyle(fontFamily = display, fontSize = 38.sp, fontWeight = FontWeight.SemiBold, color = Color.White, shadow = shadow),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        shown.meta?.takeIf { it.isNotBlank() }?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = it,
                                style = TextStyle(fontFamily = body, fontSize = 19.sp, color = Color.White.copy(alpha = 0.78f), shadow = shadow),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (state.slides.size > 1) {
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val count = state.slides.size.coerceAtMost(MAX_DOTS)
                        repeat(count) { i ->
                            val active = i == state.index % count
                            Box(
                                Modifier
                                    .height(4.dp)
                                    .width(if (active) 26.dp else 10.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(if (active) accent else Color.White.copy(alpha = 0.32f))
                            )
                        }
                    }
                }
            }

            if (state.showHints) Spacer(Modifier.height(30.dp))
            if (state.showHints) Row(verticalAlignment = Alignment.CenterVertically) {
                val mode = LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK
                if (state.current != null && mode == Configuration.UI_MODE_TYPE_TELEVISION) {
                    KeyHint(stringResource(R.string.screensaver_key_ok), stringResource(R.string.screensaver_hint_open), accent, body)
                    Spacer(Modifier.width(22.dp))
                }
                Text(
                    text = stringResource(R.string.screensaver_hint_return),
                    style = TextStyle(fontFamily = body, fontSize = 16.sp, color = Color.White.copy(alpha = 0.62f))
                )
            }
        }
    }
}

@Composable
private fun KeyHint(key: String, label: String, accent: Color, family: FontFamily) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(accent.copy(alpha = 0.9f))
                .padding(horizontal = 9.dp, vertical = 2.dp)
        ) {
            Text(key, style = TextStyle(fontFamily = family, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White))
        }
        Spacer(Modifier.width(8.dp))
        Text(label, style = TextStyle(fontFamily = family, fontSize = 16.sp, color = Color.White.copy(alpha = 0.82f)))
    }
}

/** A poster floating in the sky on the end side, slowly drawing closer while it is shown. */
@Composable
private fun PosterCard(url: String, artWidthPx: Int, motion: Boolean, seconds: Int) {
    val width = (artWidthPx * 3 / 8).coerceIn(320, 520)
    val bitmap = rememberArtwork(url, width, width * 3 / 2)
    val zoom = remember(url) { Animatable(1f) }
    LaunchedEffect(url, motion) {
        if (motion) zoom.animateTo(1.06f, tween(seconds * 1_000, easing = LinearEasing))
    }
    Box(Modifier.fillMaxSize()) {
        if (bitmap != null) {
            val shape = RoundedCornerShape(18.dp)
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 104.dp, bottom = 24.dp)
                    .fillMaxHeight(0.64f)
                    .aspectRatio(2f / 3f)
                    .graphicsLayer {
                        scaleX = zoom.value
                        scaleY = zoom.value
                        shadowElevation = 28.dp.toPx()
                        this.shape = shape
                        clip = true
                    }
            ) {
                Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0.72f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.35f))
                    )
                )
                Box(Modifier.fillMaxSize().border(1.dp, Color.White.copy(alpha = 0.16f), shape))
            }
        }
    }
}

/** Artwork on the end side of the screen, fading into the sky toward the text. */
@Composable
private fun Artwork(url: String, widthPx: Int, rtl: Boolean) {
    val bitmap = rememberArtwork(url, widthPx, widthPx * 9 / 10)
    Box(Modifier.fillMaxSize()) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.64f)
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        val fade = listOf(Color.Transparent, Color.Black)
                        drawRect(
                            Brush.horizontalGradient(
                                if (rtl) fade.reversed() else fade,
                                startX = if (rtl) size.width * 0.55f else 0f,
                                endX = if (rtl) size.width else size.width * 0.45f
                            ),
                            blendMode = BlendMode.DstIn
                        )
                        drawRect(
                            Brush.verticalGradient(0.7f to Color.Black, 1f to Color.Transparent),
                            blendMode = BlendMode.DstIn
                        )
                    }
            )
        }
    }
}

/** Loads one image through Glide and releases it when the slide leaves the screen. */
@Composable
private fun rememberArtwork(url: String, widthPx: Int, heightPx: Int): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    DisposableEffect(url, widthPx) {
        val target = object : CustomTarget<Bitmap>(widthPx, heightPx) {
            override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                bitmap = resource.asImageBitmap()
            }

            override fun onLoadCleared(placeholder: Drawable?) {
                bitmap = null
            }
        }
        Glide.with(context).asBitmap().load(url).centerCrop().into(target)
        onDispose { Glide.with(context).clear(target) }
    }
    return bitmap
}

private val DRIFT = listOf(0 to 0, 14 to -8, -10 to -16, 8 to 6, -14 to -4, 12 to -14, -6 to 8)
private const val MAX_DOTS = 8

internal fun clockText(now: Long, use24Hours: Boolean): String =
    SimpleDateFormat(if (use24Hours) "HH:mm" else "h:mm", Locale.ROOT).format(Date(now))

internal fun dateText(now: Long, interfaceLocale: Locale): String {
    // Month and day names follow the interface language; digits stay Latin like the rest of the app.
    val locale = if (interfaceLocale.language == "ar") Locale.forLanguageTag("ar-u-nu-latn") else interfaceLocale
    return SimpleDateFormat("EEEE d MMMM", locale).format(Date(now))
}

/** View host so XML screens can lay the screensaver over their content. */
class LivingScreensaverView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AbstractComposeView(context, attrs, defStyleAttr) {

    val state = ScreensaverState()

    init {
        isFocusable = false
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    @Composable
    override fun Content() {
        LivingScreensaver(state)
    }
}
