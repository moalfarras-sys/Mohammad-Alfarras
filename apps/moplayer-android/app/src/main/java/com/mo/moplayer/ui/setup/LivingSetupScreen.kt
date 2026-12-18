package com.mo.moplayer.ui.setup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.mo.moplayer.R
import com.mo.moplayer.data.weather.WeatherService
import com.mo.moplayer.data.weather.WeatherService.WeatherCategory
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.living.LivingButton
import com.mo.moplayer.ui.living.LivingOption
import com.mo.moplayer.ui.living.LivingPanel
import com.mo.moplayer.ui.living.LivingSectionTitle
import com.mo.moplayer.ui.living.LivingSwitch
import com.mo.moplayer.ui.living.LivingTheme
import com.mo.moplayer.ui.living.LivingTokens
import com.mo.moplayer.ui.living.LocalLivingColors
import com.mo.moplayer.ui.living.sky.LivingSky
import com.mo.moplayer.ui.living.sky.LivingSkyState
import com.mo.moplayer.ui.living.sky.SkyConditions
import com.mo.moplayer.ui.living.sky.SkyLayer
import com.mo.moplayer.ui.living.sky.SkyQuality
import com.mo.moplayer.ui.living.sky.SkyQualityPolicy
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.DisplayScale
import com.mo.moplayer.util.PlayerPreferences
import com.mo.moplayer.util.ThemeManager
import com.mo.moplayer.util.TvUiPreferences
import java.util.Calendar
import java.util.Locale

/** Preview-only skies so people can see every effect before choosing; never saved. */
internal enum class SkyPreview { LIVE, SUNRISE, RAIN, SNOW, STORM, NIGHT }

@Composable
internal fun LivingSetupScreen(
    vm: LivingSetupViewModel,
    accentColors: Map<ThemeManager.AccentId, Int>,
    tier: DevicePerformance.Tier,
    onLanguage: (String) -> Unit,
    onChangeCity: () -> Unit,
    onFinish: (SetupDraft) -> Unit,
    onSkip: () -> Unit
) {
    val draft = vm.draft
    val step = vm.step
    val accent = Color(accentColors[draft.accent] ?: ThemeManager.DEFAULT_ACCENT_COLOR)
    var preview by remember { mutableStateOf(SkyPreview.LIVE) }
    val sky = remember { LivingSkyState(seed = 21L) }

    val now = System.currentTimeMillis()
    val hour = 3_600_000L
    val weather = vm.weather
    sky.conditions = when (preview) {
        SkyPreview.LIVE -> weather?.let {
            SkyConditions(vm.weatherCategory ?: WeatherCategory.CLEAR,
                it.isDay, now, it.sunriseEpochMs, it.sunsetEpochMs, it.timezone.ifBlank { null }, it.windSpeed, it.windDegree,
                it.precipMm, it.cloud, it.humidity)
        } ?: SkyConditions(isDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY) in 7..18)
        SkyPreview.SUNRISE -> SkyConditions(WeatherCategory.CLEAR, true, now, now - 12 * 60_000L, now + 11 * hour, "UTC", 8.0, 260, cloud = 25)
        SkyPreview.RAIN -> SkyConditions(WeatherCategory.RAINY, true, now, now - 5 * hour, now + 5 * hour, "UTC", 18.0, 250, 4.0, 90, 92)
        SkyPreview.SNOW -> SkyConditions(WeatherCategory.SNOWY, true, now, now - 4 * hour, now + 4 * hour, "UTC", 10.0, 300, 1.5, 85, 80)
        SkyPreview.STORM -> SkyConditions(WeatherCategory.STORMY, true, now, now - 9 * hour, now + 40 * 60_000L, "UTC", 32.0, 230, 7.0, 98, 95)
        SkyPreview.NIGHT -> SkyConditions(WeatherCategory.CLEAR, false, now, now - 18 * hour, now - 6 * hour, "UTC", 4.0, 200, cloud = 5)
    }
    val calm = draft.backdrop == Backdrop.CALM || !draft.motion
    sky.layer = SkyLayer.FULL
    sky.lightning = draft.lightning
    sky.baseColor = draft.mode.background
    sky.gradeColor = draft.mode.glow
    sky.gradeAmount = draft.mode.skyGrade
    // The preview moves exactly as Home will (SkyQualityPolicy), so setup never promises motion
    // that a low-tier TV will not show.
    sky.quality = if (!draft.weatherEnabled) SkyQuality.STATIC else SkyQualityPolicy.resolve(
        configuredQuality = draft.effects,
        tier = tier,
        motionAllowed = !calm,
        livingMode = true
    )
    LaunchedEffect(preview) { if (preview == SkyPreview.RAIN || preview == SkyPreview.STORM) sky.triggerWiper() }

    LivingTheme(accent, draft.mode, draft.motion) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color(draft.mode.background))) {
            sky.horizonPx = with(androidx.compose.ui.platform.LocalDensity.current) { (maxHeight * 0.4f).toPx() }
            LivingSky(sky, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                0f to Color.Transparent, 0.35f to Color.Transparent, 1f to Color(draft.mode.background).copy(alpha = 0.72f))))
            // Keeps the step rail legible over bright snow, fog and noon skies.
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                0f to Color(draft.mode.background).copy(alpha = 0.62f), 0.26f to Color.Transparent)))

            val wide = maxWidth >= 760.dp
            Row(
                Modifier.fillMaxSize().padding(horizontal = if (wide) 28.dp else 14.dp, vertical = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(LivingTokens.gapLarge)
            ) {
                if (wide) StepRail(step, Modifier.width(150.dp).fillMaxHeight())
                LivingPanel(Modifier.weight(1f).fillMaxHeight()) {
                    AnimatedContent(
                        targetState = step,
                        transitionSpec = {
                            val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                            (slideInHorizontally(tween(LivingTokens.MOTION_SLOW)) { it / 6 * dir } + fadeIn(tween(LivingTokens.MOTION_SLOW)))
                                .togetherWith(fadeOut(tween(LivingTokens.MOTION_FAST)))
                        },
                        modifier = Modifier.weight(1f),
                        label = "setup_step"
                    ) { current ->
                        val first = remember { FocusRequester() }
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(LivingTokens.gap)
                        ) {
                            StepContent(current, vm, accentColors, tier, preview, { preview = it }, first, onLanguage, onChangeCity)
                        }
                        LaunchedEffect(current) {
                            withFrameNanos { }
                            runCatching { first.requestFocus() }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    NavigationRow(vm, tier, onSkip, onFinish)
                }
                if (wide) MiniHome(draft, weather, Modifier.width(250.dp).align(Alignment.CenterVertically))
            }
        }
    }
}

@Composable
private fun StepRail(current: SetupStep, modifier: Modifier) {
    val colors = LocalLivingColors.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("MoPlayer", color = LivingTokens.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.living_setup_edition, com.mo.moplayer.BuildConfig.VERSION_NAME.substringBefore("-")), color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(14.dp))
        SetupStep.entries.forEach { s ->
            val done = s.ordinal < current.ordinal
            val active = s == current
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.size(22.dp).clip(CircleShape)
                        .background(when { active -> colors.accent; done -> colors.accent.copy(alpha = 0.35f); else -> Color.White.copy(alpha = 0.08f) })
                        .border(1.dp, if (active) Color.White else LivingTokens.hairline, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (done) "✓" else "${s.ordinal + 1}", color = if (active) Color(0xFF07101A) else LivingTokens.ink,
                        fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Text(stringResource(s.title()), color = if (active) LivingTokens.ink else LivingTokens.inkFaint,
                    fontSize = 13.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
            }
        }
    }
}

@Composable
private fun NavigationRow(vm: LivingSetupViewModel, tier: DevicePerformance.Tier, onSkip: () -> Unit, onFinish: (SetupDraft) -> Unit) {
    val step = vm.step
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (step != SetupStep.LANGUAGE) {
            LivingButton(stringResource(R.string.living_setup_back)) { vm.step = SetupStep.entries[step.ordinal - 1] }
        }
        if (step != SetupStep.READY) {
            LivingButton(stringResource(R.string.living_setup_auto)) {
                vm.draft = SetupDraft.recommended(vm.draft, tier)
                vm.step = SetupStep.READY
            }
        }
        Spacer(Modifier.weight(1f))
        LivingButton(stringResource(R.string.living_setup_skip), onClick = onSkip)
        if (step == SetupStep.READY) {
            // The summary has nothing to focus, so the finish button takes focus on arrival.
            val finish = remember { FocusRequester() }
            LivingButton(stringResource(R.string.living_setup_finish), Modifier.focusRequester(finish), primary = true) { onFinish(vm.draft) }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                runCatching { finish.requestFocus() }
            }
        } else {
            val pinMissing = step == SetupStep.PARENTAL && vm.draft.parental && !vm.draft.pinAlreadySet && vm.draft.newPin == null
            LivingButton(stringResource(R.string.living_setup_next), primary = true, enabled = !pinMissing) {
                vm.step = SetupStep.entries[step.ordinal + 1]
            }
        }
    }
}

private fun SetupStep.title(): Int = when (this) {
    SetupStep.LANGUAGE -> R.string.living_step_language
    SetupStep.LOOK -> R.string.living_step_look
    SetupStep.SKY -> R.string.living_step_sky
    SetupStep.CLOCK -> R.string.living_step_clock
    SetupStep.LIBRARY -> R.string.living_step_library
    SetupStep.PLAYER -> R.string.living_step_player
    SetupStep.MOTION -> R.string.living_step_motion
    SetupStep.PARENTAL -> R.string.living_step_parental
    SetupStep.READY -> R.string.living_step_ready
}

@Composable
private fun StepContent(
    step: SetupStep,
    vm: LivingSetupViewModel,
    accentColors: Map<ThemeManager.AccentId, Int>,
    tier: DevicePerformance.Tier,
    preview: SkyPreview,
    onPreview: (SkyPreview) -> Unit,
    first: FocusRequester,
    onLanguage: (String) -> Unit,
    onChangeCity: () -> Unit
) {
    val d = vm.draft
    fun set(update: SetupDraft.() -> SetupDraft) { vm.draft = vm.draft.update() }
    when (step) {
        SetupStep.LANGUAGE -> {
            LivingSectionTitle(stringResource(R.string.living_language_title), stringResource(R.string.living_language_subtitle))
            listOf(
                Triple(DisplayScale.LANGUAGE_SYSTEM, stringResource(R.string.living_language_system), Locale.getDefault().displayLanguage),
                Triple(DisplayScale.LANGUAGE_ENGLISH, "English", "Interface in English"),
                Triple(DisplayScale.LANGUAGE_ARABIC, "العربية", "الواجهة باللغة العربية")
            ).forEachIndexed { i, (code, title, sub) ->
                LivingOption(title, Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                    subtitle = sub, selected = d.language == code) { onLanguage(code) }
            }
        }
        SetupStep.LOOK -> {
            LivingSectionTitle(stringResource(R.string.living_look_title), stringResource(R.string.living_look_subtitle))
            Text(stringResource(R.string.pack_title), color = LivingTokens.inkSoft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            ThemePack.entries.chunked(3).forEachIndexed { row, packs ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    packs.forEachIndexed { col, pack ->
                        PackCard(pack, selected = pack.matches(d),
                            modifier = Modifier.weight(1f).then(if (row == 0 && col == 0) Modifier.focusRequester(first) else Modifier)) {
                            set { copy(mode = pack.mode, accent = pack.accent, backdrop = pack.backdrop) }
                        }
                    }
                }
            }
            Text(stringResource(R.string.pack_custom), color = LivingTokens.inkSoft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            ClassicAppearance.entries.chunked(2).forEachIndexed { row, pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(LivingTokens.gap)) {
                    pair.forEachIndexed { col, mode ->
                        LivingOption(stringResource(mode.title),
                            Modifier.weight(1f),
                            subtitle = stringResource(mode.description), selected = d.mode == mode,
                            leading = {
                                val shape = RoundedCornerShape((mode.panelCornerDp * 0.4f).dp)
                                Box(
                                    Modifier.size(20.dp).clip(shape)
                                        .background(Brush.linearGradient(listOf(Color(mode.background), Color(mode.surface), Color(mode.glow))))
                                        .border(1.dp, Color.White.copy(alpha = 0.18f + mode.panelBorderAlpha * 0.6f), shape)
                                )
                            }
                        ) { set { copy(mode = mode) } }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            Text(stringResource(R.string.appearance_swatch_palette), color = LivingTokens.inkSoft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                ThemeManager.AccentId.entries.forEach { id ->
                    Swatch(Color(accentColors[id] ?: return@forEach), selected = d.accent == id, label = id.name) { set { copy(accent = id) } }
                }
            }
        }
        SetupStep.SKY -> {
            LivingSectionTitle(stringResource(R.string.living_sky_title), stringResource(R.string.living_sky_subtitle))
            listOf(
                Triple(Backdrop.LIVING_SKY, R.string.living_backdrop_sky, R.string.living_backdrop_sky_desc),
                Triple(Backdrop.CITY_PHOTO, R.string.living_backdrop_city, R.string.living_backdrop_city_desc),
                Triple(Backdrop.CALM, R.string.living_backdrop_calm, R.string.living_backdrop_calm_desc)
            ).forEachIndexed { i, (value, title, sub) ->
                LivingOption(stringResource(title), Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                    subtitle = stringResource(sub), selected = d.backdrop == value) { set { copy(backdrop = value) } }
            }
            Text(stringResource(R.string.living_sky_try), color = LivingTokens.inkSoft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            SkyPreview.entries.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { p ->
                        Chip(stringResource(p.title()), selected = preview == p, modifier = Modifier.weight(1f)) { onPreview(p) }
                    }
                }
            }
            ToggleOption(stringResource(R.string.living_weather_on), stringResource(R.string.living_weather_on_desc), d.weatherEnabled) {
                set { copy(weatherEnabled = !weatherEnabled) }
            }
            Text(stringResource(R.string.living_effects_level), color = LivingTokens.inkSoft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    WeatherService.EFFECT_QUALITY_AUTO to R.string.living_level_auto,
                    WeatherService.EFFECT_QUALITY_LOW to R.string.living_level_low,
                    WeatherService.EFFECT_QUALITY_MEDIUM to R.string.living_level_medium,
                    WeatherService.EFFECT_QUALITY_HIGH to R.string.living_level_high
                ).forEach { (value, label) ->
                    Chip(stringResource(label), selected = d.effects == value, enabled = d.weatherEnabled, modifier = Modifier.weight(1f)) {
                        set { copy(effects = value) }
                    }
                }
            }
            ToggleOption(stringResource(R.string.living_lightning), stringResource(R.string.living_lightning_desc), d.lightning) {
                set { copy(lightning = !lightning) }
            }
            LivingOption(stringResource(R.string.living_city_format, vm.cityName.ifBlank { stringResource(R.string.living_city_auto) }),
                Modifier.fillMaxWidth(), subtitle = stringResource(R.string.living_city_desc), onClick = onChangeCity)
        }
        SetupStep.CLOCK -> {
            LivingSectionTitle(stringResource(R.string.living_clock_title), stringResource(R.string.living_clock_subtitle))
            Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                FlapClock(d.clock, large = true)
            }
            LivingOption(stringResource(R.string.settings_clock_format_24), Modifier.fillMaxWidth().focusRequester(first),
                subtitle = "18:45", selected = d.clock == TvUiPreferences.ClockFormat.HOUR_24) { set { copy(clock = TvUiPreferences.ClockFormat.HOUR_24) } }
            LivingOption(stringResource(R.string.settings_clock_format_12), Modifier.fillMaxWidth(),
                subtitle = "6:45 PM", selected = d.clock == TvUiPreferences.ClockFormat.HOUR_12) { set { copy(clock = TvUiPreferences.ClockFormat.HOUR_12) } }
        }
        SetupStep.LIBRARY -> {
            LivingSectionTitle(stringResource(R.string.living_library_title), stringResource(R.string.living_library_subtitle))
            Row(horizontalArrangement = Arrangement.spacedBy(LivingTokens.gap)) {
                LivingOption(stringResource(R.string.living_layout_rows), Modifier.weight(1f).focusRequester(first),
                    subtitle = stringResource(R.string.living_layout_rows_desc), selected = d.layout == TvUiPreferences.LayoutStyle.ROWS) {
                    set { copy(layout = TvUiPreferences.LayoutStyle.ROWS) }
                }
                LivingOption(stringResource(R.string.living_layout_grid), Modifier.weight(1f),
                    subtitle = stringResource(R.string.living_layout_grid_desc), selected = d.layout == TvUiPreferences.LayoutStyle.GRID) {
                    set { copy(layout = TvUiPreferences.LayoutStyle.GRID) }
                }
            }
            Text(stringResource(R.string.living_poster_size), color = LivingTokens.inkSoft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(TvUiPreferences.PosterSize.SMALL to R.string.living_level_small, TvUiPreferences.PosterSize.MEDIUM to R.string.living_level_medium,
                    TvUiPreferences.PosterSize.LARGE to R.string.living_level_large).forEach { (size, label) ->
                    Chip(stringResource(label), selected = d.poster == size, modifier = Modifier.weight(1f)) { set { copy(poster = size) } }
                }
            }
        }
        SetupStep.PLAYER -> {
            LivingSectionTitle(stringResource(R.string.living_player_title), stringResource(R.string.living_player_subtitle))
            LivingOption(stringResource(R.string.player_engine_vlc), Modifier.fillMaxWidth().focusRequester(first),
                subtitle = stringResource(R.string.living_engine_vlc_desc), selected = d.engine == PlayerPreferences.PLAYER_INTERNAL_VLC) {
                set { copy(engine = PlayerPreferences.PLAYER_INTERNAL_VLC) }
            }
            LivingOption(stringResource(R.string.player_engine_media3), Modifier.fillMaxWidth(),
                subtitle = stringResource(R.string.living_engine_media3_desc), selected = d.engine == PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER) {
                set { copy(engine = PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER) }
            }
            Text(stringResource(R.string.living_profile_title), color = LivingTokens.inkSoft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(PlayerPreferences.PLAYBACK_PROFILE_PERFORMANCE to R.string.living_profile_fast,
                    PlayerPreferences.PLAYBACK_PROFILE_BALANCED to R.string.living_profile_balanced,
                    PlayerPreferences.PLAYBACK_PROFILE_QUALITY to R.string.living_profile_quality).forEach { (value, label) ->
                    Chip(stringResource(label), selected = d.profile == value, modifier = Modifier.weight(1f)) { set { copy(profile = value) } }
                }
            }
        }
        SetupStep.MOTION -> {
            LivingSectionTitle(stringResource(R.string.living_motion_title), stringResource(R.string.living_motion_subtitle))
            ToggleOption(stringResource(R.string.living_motion_on), stringResource(R.string.living_motion_on_desc), d.motion, Modifier.focusRequester(first)) {
                set { copy(motion = !motion) }
            }
            val tierText = stringResource(when (tier) {
                DevicePerformance.Tier.LOW -> R.string.living_tier_low
                DevicePerformance.Tier.MEDIUM -> R.string.living_tier_medium
                DevicePerformance.Tier.HIGH -> R.string.living_tier_high
            })
            Text(tierText, color = LivingTokens.inkSoft, fontSize = 13.sp, lineHeight = 18.sp)
        }
        SetupStep.PARENTAL -> {
            LivingSectionTitle(stringResource(R.string.living_parental_title), stringResource(R.string.living_parental_subtitle))
            ToggleOption(stringResource(R.string.living_parental_on), stringResource(R.string.living_parental_on_desc), d.parental, Modifier.focusRequester(first)) {
                set { copy(parental = !parental) }
            }
            if (d.parental) {
                ToggleOption(stringResource(R.string.living_adult_lock), stringResource(R.string.living_adult_lock_desc), d.adultLock) {
                    set { copy(adultLock = !adultLock) }
                }
                if (!d.pinAlreadySet) {
                    PinPad(d.newPin) { pin -> set { copy(newPin = pin) } }
                }
            }
        }
        SetupStep.READY -> {
            LivingSectionTitle(stringResource(R.string.living_ready_title), stringResource(R.string.living_ready_subtitle))
            Summary(d)
        }
    }
}

private fun SkyPreview.title(): Int = when (this) {
    SkyPreview.LIVE -> R.string.living_preview_live
    SkyPreview.SUNRISE -> R.string.living_preview_sunrise
    SkyPreview.RAIN -> R.string.living_preview_rain
    SkyPreview.SNOW -> R.string.living_preview_snow
    SkyPreview.STORM -> R.string.living_preview_storm
    SkyPreview.NIGHT -> R.string.living_preview_night
}

@Composable
private fun ToggleOption(title: String, subtitle: String, on: Boolean, modifier: Modifier = Modifier, onToggle: () -> Unit) {
    LivingOption(title, modifier.fillMaxWidth(), subtitle = subtitle, trailing = { LivingSwitch(on) }, onClick = onToggle)
}

@Composable
private fun Chip(label: String, selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = LocalLivingColors.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier
            .clip(shape)
            .background(when { !enabled -> colors.card.copy(alpha = 0.3f); focused -> colors.accent; selected -> colors.accent.copy(alpha = 0.28f); else -> colors.card })
            .border(if (focused) 2.dp else 1.dp, when { focused -> Color.White; selected -> colors.accent; else -> LivingTokens.hairline }, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = when { !enabled -> LivingTokens.inkFaint; focused -> Color(0xFF07101A); else -> LivingTokens.ink },
            fontSize = 12.5.sp, fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, textAlign = TextAlign.Center)
    }
}

/** A miniature of the look: its sky-to-accent gradient, a focus ring and the pack name. */
@Composable
private fun PackCard(pack: ThemePack, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = LocalLivingColors.current
    var focused by remember { mutableStateOf(false) }
    val scale by androidx.compose.animation.core.animateFloatAsState(if (focused) LivingTokens.FOCUS_SCALE else 1f, label = "pack")
    val shape = RoundedCornerShape(LivingTokens.radius)
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(colors.card)
            .border(if (focused) 2.dp else 1.dp, when { focused -> Color.White; selected -> colors.accent; else -> LivingTokens.hairline }, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(LivingTokens.radiusSmall))
                .background(Brush.linearGradient(listOf(Color(pack.from), Color(pack.to)))),
            contentAlignment = Alignment.BottomEnd
        ) {
            if (selected) Box(Modifier.padding(5.dp).size(9.dp).clip(CircleShape).background(Color.White))
        }
        Text(stringResource(pack.title), color = LivingTokens.ink, fontSize = 12.5.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun Swatch(color: Color, selected: Boolean, label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .size(if (focused || selected) 30.dp else 26.dp)
            .clip(CircleShape)
            .border(if (focused || selected) 2.dp else 1.dp, if (focused) Color.White else if (selected) color else LivingTokens.hairline, CircleShape)
            .padding(3.dp)
            .clip(CircleShape)
            .background(color)
            .semantics { contentDescription = label }
            .onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button, onClick = onClick)
    )
}

@Composable
private fun PinPad(pin: String?, onPin: (String?) -> Unit) {
    var entry by remember { mutableStateOf("") }
    val colors = LocalLivingColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(if (pin != null) R.string.living_pin_saved else R.string.living_pin_create), color = LivingTokens.inkSoft, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(4) { i ->
                val filled = (pin?.length ?: entry.length) > i
                Box(Modifier.size(16.dp).clip(CircleShape).background(if (filled) colors.accent else Color.White.copy(alpha = 0.14f)))
            }
        }
        if (pin == null) {
            listOf(listOf("1", "2", "3", "4", "5"), listOf("6", "7", "8", "9", "0")).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { digit ->
                        Chip(digit, selected = false, modifier = Modifier.width(52.dp)) {
                            if (entry.length < 4) entry += digit
                            if (entry.length == 4) { onPin(entry); entry = "" }
                        }
                    }
                    if (row.last() == "0") Chip("⌫", selected = false, modifier = Modifier.width(52.dp)) { entry = entry.dropLast(1) }
                }
            }
        } else {
            Chip(stringResource(R.string.living_pin_change), selected = false) { onPin(null) }
        }
    }
}

@Composable
private fun Summary(d: SetupDraft) {
    val rows = listOf(
        R.string.living_step_look to stringResource(d.mode.title),
        R.string.living_step_sky to stringResource(when (d.backdrop) {
            Backdrop.LIVING_SKY -> R.string.living_backdrop_sky
            Backdrop.CITY_PHOTO -> R.string.living_backdrop_city
            Backdrop.CALM -> R.string.living_backdrop_calm
        }),
        R.string.living_step_clock to stringResource(if (d.clock == TvUiPreferences.ClockFormat.HOUR_24) R.string.settings_clock_format_24 else R.string.settings_clock_format_12),
        R.string.living_step_library to stringResource(if (d.layout == TvUiPreferences.LayoutStyle.ROWS) R.string.living_layout_rows else R.string.living_layout_grid),
        R.string.living_step_player to stringResource(if (d.engine == PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER) R.string.player_engine_media3_short else R.string.player_engine_vlc_short),
        R.string.living_step_motion to stringResource(if (d.motion) R.string.appearance_motion_on else R.string.appearance_motion_off),
        R.string.living_step_parental to stringResource(if (d.parental) R.string.living_on else R.string.living_off)
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { (label, value) ->
            Row(Modifier.fillMaxWidth()) {
                Text(stringResource(label), color = LivingTokens.inkSoft, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(value, color = LivingTokens.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Split-flap digits with a hinge seam, matching the Home clock tiles. */
@Composable
private fun FlapClock(format: TvUiPreferences.ClockFormat, large: Boolean) {
    val cal = Calendar.getInstance()
    val hour = if (format == TvUiPreferences.ClockFormat.HOUR_24) cal.get(Calendar.HOUR_OF_DAY) else cal.get(Calendar.HOUR).let { if (it == 0) 12 else it }
    val text = String.format(Locale.ROOT, "%02d%02d", hour, cal.get(Calendar.MINUTE))
    val tileW = if (large) 46.dp else 15.dp
    val tileH = if (large) 62.dp else 20.dp
    val font = if (large) 42.sp else 13.sp
    val colors = LocalLivingColors.current
    // Clock digits read left to right in every language, matching the Home flap clock.
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
    ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (large) 6.dp else 2.dp)) {
        text.forEachIndexed { i, ch ->
            if (i == 2) Text(":", color = colors.accent, fontSize = font, fontWeight = FontWeight.Bold)
            Box(
                Modifier.size(tileW, tileH).clip(RoundedCornerShape(if (large) 8.dp else 3.dp))
                    .background(Brush.verticalGradient(0f to Color(0xFF2A2F3A), 0.5f to Color(0xFF1A1E26), 0.5f to Color(0xFF12151C), 1f to Color(0xFF1B1F27)))
                    .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(if (large) 8.dp else 3.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(ch.toString(), color = Color(0xFFF3F4F7), fontSize = font, fontWeight = FontWeight.Bold, fontFamily = FontFamily.SansSerif)
                Box(Modifier.fillMaxWidth().height(if (large) 2.dp else 1.dp).background(Color(0xE6040609)))
            }
        }
        if (format == TvUiPreferences.ClockFormat.HOUR_12) {
            Text(if (cal.get(Calendar.AM_PM) == Calendar.AM) "AM" else "PM", color = LivingTokens.inkSoft,
                fontSize = if (large) 14.sp else 7.sp, fontWeight = FontWeight.Bold)
        }
    }
    }
}

/** A miniature Home that reflects look, clock, layout and poster size as they are chosen. */
@Composable
private fun MiniHome(d: SetupDraft, weather: WeatherService.WeatherData?, modifier: Modifier) {
    val colors = LocalLivingColors.current
    val shape = RoundedCornerShape(LivingTokens.radius)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.living_preview_title), color = LivingTokens.inkSoft, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Column(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape)
                .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.04f), Color(d.mode.background).copy(alpha = 0.88f))))
                .border(1.dp, Color.White.copy(alpha = 0.22f), shape)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FlapClock(d.clock, large = false)
                if (d.weatherEnabled) {
                    Text(weather?.let { "${it.temperature}° ${it.cityName}" } ?: "—", color = LivingTokens.ink, fontSize = 8.sp, maxLines = 1)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(3) { i ->
                    Box(Modifier.size(width = 30.dp, height = 9.dp).clip(CircleShape)
                        .background(if (i == 0) colors.accent else Color.White.copy(alpha = 0.12f)))
                }
            }
            val count = when (d.poster) { TvUiPreferences.PosterSize.SMALL -> 7; TvUiPreferences.PosterSize.MEDIUM -> 6; TvUiPreferences.PosterSize.LARGE -> 5 }
            val rows = if (d.layout == TvUiPreferences.LayoutStyle.ROWS) 2 else 3
            repeat(rows) { r ->
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(count) { i ->
                        val tint = listOf(0xFF315D92, 0xFF475889, 0xFF377870, 0xFF92623C, 0xFF5D4779)[(i + r) % 5]
                        Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(3.dp))
                            .background(Brush.verticalGradient(listOf(Color(tint), Color(d.mode.cardBackground))))
                            .then(if (r == 0 && i == 0) Modifier.border(1.dp, colors.accent, RoundedCornerShape(3.dp)) else Modifier))
                    }
                }
            }
        }
    }
}
