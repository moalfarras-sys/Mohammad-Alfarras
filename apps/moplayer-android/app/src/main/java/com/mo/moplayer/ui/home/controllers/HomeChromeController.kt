package com.mo.moplayer.ui.home.controllers

import com.mo.moplayer.ui.living.sky.SkyConditions
import com.mo.moplayer.ui.living.sky.SkyLayer
import com.mo.moplayer.ui.living.sky.SkyQuality
import com.mo.moplayer.ui.living.sky.SkyQualityPolicy
import android.app.AlertDialog
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.mo.moplayer.R
import com.mo.moplayer.data.config.AppRemoteConfig
import com.mo.moplayer.data.football.FootballService
import com.mo.moplayer.data.football.LiveMatchData
import com.mo.moplayer.data.local.entity.ServerEntity
import com.mo.moplayer.data.location.IpLocationService
import com.mo.moplayer.data.weather.WeatherService
import com.mo.moplayer.databinding.ActivityHomeBinding
import com.mo.moplayer.ui.common.BaseTvActivity
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.login.LoginActivity
import com.mo.moplayer.ui.settings.SettingsActivity
import com.mo.moplayer.ui.weather.CitySearchDialogHelper
import com.mo.moplayer.util.BackgroundManager
import com.mo.moplayer.util.CrashGuard
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.ProviderSubscription
import com.mo.moplayer.util.TvUiPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

class HomeChromeController(
    private val activity: BaseTvActivity,
    private val binding: ActivityHomeBinding,
    private val weatherService: WeatherService,
    private val appearance: StateFlow<ClassicAppearance>,
    private val animationsEnabled: kotlinx.coroutines.flow.Flow<Boolean>,
    private val locationService: IpLocationService,
    private val footballService: FootballService,
    private val backgroundManager: BackgroundManager,
    private val widgetConfig: StateFlow<AppRemoteConfig>,
    private val shouldUseReducedStartupVisuals: () -> Boolean,
    private val isVisualFxStarted: () -> Boolean,
    private val onFocusMapDirty: () -> Unit
) : DefaultLifecycleObserver {

    private val clockHandler = Handler(Looper.getMainLooper())
    private val weatherUpdateHandler = Handler(Looper.getMainLooper())
    private val weatherUpdateInterval = 30 * 60 * 1000L

    private var weatherDetailsJob: Job? = null
    private var lastWeatherCategory: WeatherService.WeatherCategory? = null
    private var clockFormat = TvUiPreferences.ClockFormat.HOUR_24
    private var chromeInitialized = false
    private var subscriptionExpiredShownForServerId: Long? = null
    private var subscriptionExpiredDialog: AlertDialog? = null

    private val clockRunnable = object : Runnable {
        override fun run() {
            updateClock()
            clockHandler.postDelayed(this, 60_000L - (System.currentTimeMillis() % 60_000L))
        }
    }

    private val weatherUpdateRunnable = object : Runnable {
        override fun run() {
            binding.weatherWidget.refresh()
            weatherUpdateHandler.postDelayed(this, weatherUpdateInterval)
        }
    }

    fun isChromeInitialized(): Boolean = chromeInitialized

    fun initializeChrome() {
        if (chromeInitialized) return
        chromeInitialized = true
        setupClock()
        binding.topSignalBar.isVisible = true
        binding.flipClockContainer.isVisible = true
        binding.tvHomeTime.isVisible = false
        applyHomeWidgetPerformanceMode()
        binding.weatherOverlay.isVisible = false
        binding.weatherOverlay.pauseAnimation()
        setupWeather()
        setupFootballWidget()
        binding.flipClockContainer.setOnClickListener { showWeatherDetailsOverlay() }
        binding.serverExpiryWidget.setOnClickListener {
            activity.startActivity(Intent(activity, SettingsActivity::class.java))
        }
        binding.root.post { onFocusMapDirty() }
    }

    fun updateClockFormat(format: TvUiPreferences.ClockFormat) {
        if (clockFormat != format) {
            clockFormat = format
            if (chromeInitialized) {
                updateClock()
            }
        }
    }

    fun updateAccentColor(color: Int) {
        binding.footballWidget.setAccentColor(color)
    }

    fun onServerUpdated(server: ServerEntity?) {
        binding.serverExpiryWidget.text = buildServerExpiryText(server)
        binding.serverExpiryWidget.visibility = View.VISIBLE
        maybeShowSubscriptionExpiredDialog(server)
    }

    fun handleBack(): Boolean {
        if (binding.weatherDetailsOverlay.isVisible) {
            binding.weatherDetailsOverlay.hide()
            return true
        }
        if (binding.matchDetailsOverlay.isVisible) {
            binding.matchDetailsOverlay.hide()
            return true
        }
        return false
    }

    override fun onResume(owner: LifecycleOwner) {
        setSkyRunning(true)
        if (chromeInitialized) {
            startClockLoop()
            startWeatherRefreshLoop()
            binding.footballWidget.onActivityResumed()
        }
    }

    override fun onPause(owner: LifecycleOwner) {
        setSkyRunning(false)
        clockHandler.removeCallbacks(clockRunnable)
        weatherUpdateHandler.removeCallbacks(weatherUpdateRunnable)
        if (chromeInitialized) {
            binding.footballWidget.onActivityPaused()
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        weatherDetailsJob?.cancel()
        weatherDetailsJob = null
        clockHandler.removeCallbacks(clockRunnable)
        weatherUpdateHandler.removeCallbacks(weatherUpdateRunnable)
        subscriptionExpiredDialog?.dismiss()
        subscriptionExpiredDialog = null
    }

    private fun applyHomeWidgetPerformanceMode() {
        val lightweightWidgets = DevicePerformance.useLightweightHomeWidgets(activity)
        binding.weatherWidget.setLowPowerMode(lightweightWidgets)
        binding.footballWidget.setLowPowerMode(lightweightWidgets)
    }

    private fun setupClock() {
        updateClock()
        startClockLoop()
    }

    private fun startClockLoop() {
        clockHandler.removeCallbacks(clockRunnable)
        clockHandler.post(clockRunnable)
    }

    private fun updateClock() {
        val now = Calendar.getInstance()
        val hour24 = now.get(Calendar.HOUR_OF_DAY)
        val use24Hour = clockFormat == TvUiPreferences.ClockFormat.HOUR_24
        val displayHour = if (use24Hour) {
            hour24
        } else {
            val h = now.get(Calendar.HOUR)
            if (h == 0) 12 else h
        }
        val time = String.format(Locale.ROOT, "%02d%02d", displayHour, now.get(Calendar.MINUTE))
        val reduceMotion = shouldUseReducedStartupVisuals() ||
            Settings.Global.getFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f
        val clock = binding.flipClock
        listOf(clock.tvHour1, clock.tvHour2, clock.tvMinute1, clock.tvMinute2).forEachIndexed { index, tile ->
            val digit = time[index].toString()
            tile.setReduceMotion(reduceMotion)
            val animate = tile.text.isNotEmpty() && !reduceMotion
            tile.setDigit(digit, animate = animate)
        }
        if (use24Hour) {
            clock.tvClockAmPm.visibility = View.GONE
        } else {
            clock.tvClockAmPm.visibility = View.VISIBLE
            clock.tvClockAmPm.text = if (hour24 < 12) "AM" else "PM"
        }
        val dayLabel = SimpleDateFormat("EEE", Locale.getDefault())
            .format(now.time)
            .uppercase(Locale.getDefault())
        clock.tvClockDate.text = String.format(Locale.ROOT, "%s %02d", dayLabel, now.get(Calendar.DAY_OF_MONTH))
        binding.flipClockContainer.contentDescription = android.text.format.DateFormat.getTimeFormat(activity).format(now.time)
    }

    private fun setupWeather() {
        binding.weatherWidget.initialize(weatherService)
        binding.weatherWidget.setOnClickListener { showWeatherDetailsOverlay() }
        binding.weatherWidget.setOnLongClickListener {
            showWeatherDetailsOverlay()
            true
        }

        binding.weatherDetailsOverlay.setOnDismissListener {
            weatherDetailsJob?.cancel()
            weatherDetailsJob = null
            binding.weatherWidget.requestFocus()
        }
        binding.weatherDetailsOverlay.setOnChangeCityListener {
            CitySearchDialogHelper.show(
                context = activity,
                scope = activity.lifecycleScope,
                locationService = locationService,
                weatherService = weatherService,
                backgroundManager = backgroundManager
            ) {
                binding.weatherWidget.refresh(forceRefresh = true)
            }
        }
        binding.weatherDetailsOverlay.setOnRefreshListener {
            binding.weatherWidget.refresh(forceRefresh = true)
        }

        setupWeatherOverlay()
        startWeatherRefreshLoop()
    }

    private fun showWeatherDetailsOverlay() {
        binding.weatherDetailsOverlay.showLoading()
        weatherDetailsJob?.cancel()
        weatherDetailsJob = activity.lifecycleScope.launch {
            // The initial network request belongs to the same job as subsequent updates.
            // Closing the sheet also cancels a late cold-start response.
            if (weatherService.cachedWeather.first() == null) {
                val result = weatherService.fetchWeather(forceRefresh = true)
                if (!isActive) return@launch
                result.onSuccess(binding.weatherDetailsOverlay::update).onFailure {
                    binding.weatherDetailsOverlay.showError(activity.getString(R.string.error_connection))
                }
            }
            weatherService.cachedWeather.collect { data ->
                data?.let(binding.weatherDetailsOverlay::update)
            }
        }
    }

    private fun setupWeatherOverlay() {
        // The legacy strip renderer stays in the layout for older screens; Home uses the Living Sky.
        binding.weatherOverlay.visibility = View.GONE
        binding.weatherOverlay.pauseAnimation()
        binding.topBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncSkyHorizon() }
        binding.livingSky.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncSkyHorizon() }
        activity.lifecycleScope.launch {
            var weatherWidgetWasVisible: Boolean? = null
            combine(
                combine(weatherService.weatherEnabled, widgetConfig, appearance) { enabled, config, mode ->
                    (enabled && config.weatherEnabled) to mode
                },
                weatherService.weatherEffectsQuality,
                combine(weatherService.weatherReduceMotion, animationsEnabled) { reduced, motion -> reduced || !motion },
                combine(
                    weatherService.weatherDisableLightning,
                    backgroundManager.currentTheme,
                    backgroundManager.cityWallpaperState
                ) { noLightning, theme, _ ->
                    // Re-evaluated when a city photo finishes downloading, so the sky can step back.
                    noLightning to theme
                },
                weatherService.cachedWeather
            ) { (enabled, mode), quality, reduceMotion, (disableLightning, wallpaperTheme), weatherData ->
                WeatherState(enabled, quality, reduceMotion, disableLightning, weatherData, mode, wallpaperTheme)
            }.collect { baseState ->
                val (safeMode, hasCityPhoto, hasCustomPhoto) = withContext(Dispatchers.IO) {
                    Triple(
                        CrashGuard.shouldUseSafeMode(activity),
                        backgroundManager.hasCityWallpaper(),
                        backgroundManager.hasCustomImage()
                    )
                }
                val state = baseState.copy(
                    safeMode = safeMode,
                    hasCityPhoto = hasCityPhoto,
                    hasCustomPhoto = hasCustomPhoto
                )
                val weatherVisible = state.enabled && widgetConfig.value.weatherEnabled
                binding.weatherWidget.visibility = if (weatherVisible) View.VISIBLE else View.GONE
                if (weatherWidgetWasVisible != weatherVisible) {
                    weatherWidgetWasVisible = weatherVisible
                    binding.root.post { onFocusMapDirty() }
                }
                applyLivingSky(state, weatherVisible)
            }
        }
    }

    /**
     * One environment for Home: the sky follows the real sun and weather, the appearance mode
     * decides how much of it is shown, and a photo wallpaper keeps only the weather layer.
     */
    private fun applyLivingSky(state: WeatherState, weatherVisible: Boolean) {
        val sky = binding.livingSky
        val effectiveQuality = weatherService.resolveEffectiveQuality(state.quality)
        val showSky = weatherVisible && state.mode.showsSky &&
            !state.safeMode && effectiveQuality != WeatherService.EFFECT_QUALITY_OFF
        lastSkyState = state to weatherVisible
        if (!isVisualFxStarted()) {
            sky.visibility = View.GONE
            return
        }
        // Only a photo the viewer can actually see counts. Constrained TVs hide the city photo
        // through the background profile; the full sky must then replace it, not float over black.
        val wallpaper = binding.ivHomeCityWallpaper
        val photo = when (state.wallpaperTheme) {
            BackgroundManager.THEME_CITY_WALLPAPER ->
                wallpaper.visibility == View.VISIBLE && wallpaper.alpha > 0.05f && state.hasCityPhoto
            BackgroundManager.THEME_CUSTOM_IMAGE ->
                binding.animatedBackground.alpha > 0.05f && state.hasCustomPhoto
            else -> false
        }
        val layer = if (photo) SkyLayer.WEATHER_ONLY else SkyLayer.FULL
        val quality = SkyQualityPolicy.resolve(
            configuredQuality = state.quality,
            tier = DevicePerformance.tier(activity),
            motionAllowed = !state.reduceMotion,
            livingMode = state.mode.livingSky
        )
        sky.setRendering(layer, quality, lightning = !state.disableLightning)
        lastSkyQuality = quality
        lastLightning = !state.disableLightning
        sky.setBaseColor(state.mode.background)
        sky.setGrade(state.mode.glow, state.mode.skyGrade)
        sky.visibility = if (showSky) View.VISIBLE else View.GONE

        val coversBackground = showSky && layer == SkyLayer.FULL
        skyCoversBackground = coversBackground
        updateStaticLayer()
        binding.animatedBackground.visibility = if (coversBackground) View.INVISIBLE else View.VISIBLE
        // The photo scrim is pure overdraw under an opaque sky; weak TV GPUs feel every layer.
        if (coversBackground) binding.homeWallpaperScrim.visibility = View.GONE
        binding.homeHorizonBand.background = when {
            coversBackground -> null
            // Themes without a sky (Pure, Noir) keep their own flat ground behind the top bar.
            !state.mode.showsSky -> null
            else -> androidx.core.content.ContextCompat.getDrawable(activity, R.drawable.living_horizon)?.mutate()?.apply {
                if (state.mode.skyGrade > 0f) {
                    val alpha = (state.mode.skyGrade * 0.55f * 255).toInt().coerceIn(0, 255)
                    colorFilter = android.graphics.PorterDuffColorFilter(
                        androidx.core.graphics.ColorUtils.setAlphaComponent(state.mode.glow, alpha),
                        android.graphics.PorterDuff.Mode.SRC_ATOP
                    )
                }
            }
        }

        val data = state.weatherData
        val category = data?.let { weatherService.getWeatherCategory(it.conditionCode) }
        lastWeather = data
        sky.setConditions(
            if (data == null || category == null) {
                // No reading yet: show only the real time of day, never invented precipitation.
                SkyConditions(isDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY) in 7..18)
            } else {
                SkyConditions(
                    category = category,
                    isDay = data.isDay,
                    sunriseMs = data.sunriseEpochMs,
                    sunsetMs = data.sunsetEpochMs,
                    timeZoneId = data.timezone.ifBlank { null },
                    windKph = data.windSpeed,
                    windDegree = data.windDegree,
                    precipMm = data.precipMm,
                    cloud = data.cloud,
                    humidity = data.humidity
                )
            }.also { lastSkyConditions = it }
        )
        val isPrecipitation = category == WeatherService.WeatherCategory.RAINY ||
            category == WeatherService.WeatherCategory.STORMY
        if (isPrecipitation && lastWeatherCategory != category && showSky) sky.triggerWiper()
        lastWeatherCategory = category
        syncSkyHorizon()
    }

    /** The sky window ends where the navigation row ends; content floats over the valley below. */
    private fun syncSkyHorizon() {
        val sky = binding.livingSky
        val anchor = binding.topBar
        if (sky.height == 0 || anchor.height == 0) return
        val a = IntArray(2)
        val b = IntArray(2)
        anchor.getLocationInWindow(a)
        sky.getLocationInWindow(b)
        sky.setHorizon((a[1] - b[1] + anchor.height).toFloat())
    }

    private var lastSkyState: Pair<WeatherState, Boolean>? = null

    /** What Home's sky last showed, so the screensaver continues the same sky and weather. */
    var lastSkyConditions: SkyConditions? = null
        private set
    var lastSkyQuality: SkyQuality = SkyQuality.STATIC
        private set
    var lastLightning: Boolean = true
        private set
    var lastWeather: WeatherService.WeatherData? = null
        private set

    /** Re-decides the sky layer after the background profile showed or hid the photo. */
    fun refreshSkyLayer() {
        val (state, visible) = lastSkyState ?: return
        applyLivingSky(state, visible)
    }

    /** True while an opaque sky hides the static background, so it need not be drawn. */
    var skyCoversBackground = false
        private set

    // A static sky contains many paths and gradients. Keep one GPU texture on constrained TVs
    // while Home is visible. Cap it at 1080p and release it before the decoder needs memory.
    private fun updateStaticLayer() {
        val sky = binding.livingSky
        val metrics = activity.resources.displayMetrics
        val cache = skyRequested && !billboardActive && skyCoversBackground && lastSkyQuality == SkyQuality.STATIC &&
            DevicePerformance.isLow(activity) && sky.isHardwareAccelerated &&
            metrics.widthPixels.toLong() * metrics.heightPixels in 1..2_073_600L
        val target = if (cache) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        if (sky.layerType != target) sky.setLayerType(target, null)
    }

    fun setSkyRunning(running: Boolean) {
        skyRequested = running
        updateStaticLayer()
        binding.livingSky.setHostRunning(running && !billboardActive)
    }

    private var skyRequested = false
    private var billboardActive = false

    fun setBillboardActive(active: Boolean) {
        billboardActive = active
        updateStaticLayer()
        binding.livingSky.setHostRunning(skyRequested && !active)
    }

    private fun startWeatherRefreshLoop() {
        weatherUpdateHandler.removeCallbacks(weatherUpdateRunnable)
        weatherUpdateHandler.post(weatherUpdateRunnable)
    }

    private fun setupFootballWidget() {
        binding.footballWidget.initialize(footballService)
        binding.footballWidget.onMatchClick = { match -> showMatchDetailsOverlay(match) }
        binding.matchDetailsOverlay.setOnDismissListener { binding.footballWidget.requestFocus() }

        activity.lifecycleScope.launch {
            var wasVisible: Boolean? = null
            combine(footballService.footballWidgetEnabled, widgetConfig) { enabled, config ->
                enabled && config.footballEnabled
            }.collect { visible ->
                binding.footballWidget.isVisible = visible
                if (wasVisible != visible) {
                    wasVisible = visible
                    binding.root.post { onFocusMapDirty() }
                }
            }
        }
        // On a cold start Home builds its chrome after the first onResume, so the resume hook
        // did not load the widget and it stayed on "Loading" until the user left Home.
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            binding.footballWidget.onActivityResumed()
        }
    }

    private fun showMatchDetailsOverlay(match: LiveMatchData) {
        activity.lifecycleScope.launch {
            val data = footballService.footballData.first()
            val related = data?.let { footballData ->
                (footballData.importantMatches + footballData.previousDay + footballData.today + footballData.nextDay + footballData.matches)
                    .distinctBy { it.timestamp.toString() + it.homeTeam + it.awayTeam }
                    .filterNot { it.homeTeam == match.homeTeam && it.awayTeam == match.awayTeam && it.timestamp == match.timestamp }
                    .sortedWith(
                        compareByDescending<LiveMatchData> { it.competitionPriority }
                            .thenBy { abs(it.timestamp - match.timestamp) }
                    )
                    .take(8)
            }.orEmpty()
            binding.matchDetailsOverlay.show(match, related)
        }
    }

    private fun buildServerExpiryText(server: ServerEntity?): String {
        if (server == null) return activity.getString(R.string.home_subscription_no_source)
        val expiry = server.expirationDate?.takeIf { it.isNotBlank() }?.let { raw ->
            val expiryMillis = ProviderSubscription.parseProviderDateMillis(raw)
            val expiryDate = ProviderSubscription.formatProviderDate(raw)
            if (expiryMillis == null) {
                activity.getString(R.string.home_subscription_last_day, expiryDate)
            } else {
                val remainingMs = expiryMillis - System.currentTimeMillis()
                when {
                    remainingMs <= 0L -> activity.getString(R.string.home_subscription_expired, expiryDate)
                    remainingMs < 48L * 60L * 60L * 1000L -> {
                        val hoursLeft = max(1L, remainingMs / (60L * 60L * 1000L))
                        activity.getString(R.string.home_subscription_hours_left, hoursLeft, expiryDate)
                    }
                    else -> {
                        val daysLeft = max(1L, remainingMs / (24L * 60L * 60L * 1000L))
                        activity.getString(R.string.home_subscription_days_left, daysLeft, expiryDate)
                    }
                }
            }
        }
        return expiry ?: activity.getString(R.string.home_subscription_active)
    }

    private fun maybeShowSubscriptionExpiredDialog(server: ServerEntity?) {
        server ?: return
        val info = ProviderSubscription.infoFor(server)
        if (!info.isExpired) {
            if (subscriptionExpiredShownForServerId == server.id) {
                subscriptionExpiredShownForServerId = null
            }
            return
        }
        if (subscriptionExpiredShownForServerId == server.id) return
        if (subscriptionExpiredDialog?.isShowing == true) return
        if (activity.isFinishing || activity.isDestroyed) return
        subscriptionExpiredShownForServerId = server.id

        val dateLine = info.expiryLabel?.let { activity.getString(R.string.subscription_expired_on, it) }
        val message = listOfNotNull(activity.getString(R.string.subscription_expired_message), dateLine)
            .joinToString("\n\n")

        subscriptionExpiredDialog = AlertDialog.Builder(activity, R.style.AlertDialogTheme)
            .setTitle(R.string.subscription_expired_title)
            .setMessage(message)
            .setCancelable(true)
            .setPositiveButton(R.string.subscription_expired_new_signin) { d, _ ->
                d.dismiss()
                openLoginForNewSource()
            }
            .setNegativeButton(R.string.subscription_expired_later) { d, _ -> d.dismiss() }
            .setOnDismissListener { subscriptionExpiredDialog = null }
            .create()
        subscriptionExpiredDialog?.show()
    }

    private fun openLoginForNewSource() {
        val intent = Intent(activity, LoginActivity::class.java).apply {
            putExtra("add_new_server", true)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        activity.startActivity(intent)
    }

    private data class WeatherState(
        val enabled: Boolean,
        val quality: Int,
        val reduceMotion: Boolean,
        val disableLightning: Boolean,
        val weatherData: WeatherService.WeatherData?,
        val mode: ClassicAppearance,
        val wallpaperTheme: Int,
        val safeMode: Boolean = false,
        val hasCityPhoto: Boolean = false,
        val hasCustomPhoto: Boolean = false
    )
}
