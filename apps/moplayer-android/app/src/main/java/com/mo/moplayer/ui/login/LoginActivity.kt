package com.mo.moplayer.ui.login

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.app.UiModeManager
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.core.widget.doOnTextChanged
import android.text.method.PasswordTransformationMethod
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AnimationUtils
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.mo.moplayer.R
import com.mo.moplayer.BuildConfig
import com.mo.moplayer.data.config.AppRemoteConfig
import com.mo.moplayer.data.config.AppRemoteConfigService
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.data.weather.WeatherService
import com.mo.moplayer.databinding.ActivityLoginBinding
import com.mo.moplayer.ui.activation.DeviceActivationActivity
import com.mo.moplayer.ui.common.background.BackgroundVisualMode
import com.mo.moplayer.ui.common.background.CinematicBackgroundController
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.home.HomeActivity
import com.mo.moplayer.ui.common.ExitHelper
import com.mo.moplayer.ui.common.design.TvCinematicTokens
import com.mo.moplayer.util.BackgroundManager
import com.mo.moplayer.util.ButtonStyleHelper
import com.mo.moplayer.util.CrashGuard
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.FocusStyleHelper
import com.mo.moplayer.util.ThemeManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import javax.inject.Inject
import java.util.WeakHashMap
import kotlin.math.sin

@AndroidEntryPoint
class LoginActivity : AppCompatActivity() {
    
    companion object {
        private const val REQUEST_CODE_M3U_PICKER = 2001
        const val EXTRA_ACTIVATION_COMPLETED = "com.mo.moplayer.extra.ACTIVATION_COMPLETED"
    }

    private lateinit var binding: ActivityLoginBinding
    private val viewModel: LoginViewModel by viewModels()

    private var isPasswordVisible = false
    private var preferredOutput: String? = null
    private var returningTo = R.id.btnChooseActivation
    private var fillingLink = false
    
    // Animation Sets
    private var logoAnimatorSet: AnimatorSet? = null
    private var loadingAnimatorSet: AnimatorSet? = null

    private val exitHelper: ExitHelper by lazy { ExitHelper(this) }

    @Inject
    lateinit var backgroundManager: BackgroundManager

    @Inject
    lateinit var themeManager: ThemeManager

    @Inject
    lateinit var buttonStyleHelper: ButtonStyleHelper

    @Inject
    lateinit var weatherService: com.mo.moplayer.data.weather.WeatherService

    @Inject
    lateinit var repository: IptvRepository

    @Inject
    lateinit var appRemoteConfigService: AppRemoteConfigService
    
    // M3U File Picker - Using OpenDocument for better file access
    private val m3uFilePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { 
            // Take persistable URI permission for long-term access
            try {
                contentResolver.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                handleM3uFile(it)
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this, getString(R.string.login_failed_access_file, e.message ?: ""), Toast.LENGTH_SHORT).show()
            }
        }
    }
    
    // Fallback picker using GetContent (works on more devices)
    private val m3uFilePickerFallback = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { handleM3uFile(it) }
    }
    
    // Marketing Text for Loading
    private val marketingMessages = arrayOf(
        R.string.marketing_connecting,
        R.string.marketing_4k,
        R.string.marketing_thousands,
        R.string.marketing_professional,
        R.string.marketing_passion,
        R.string.marketing_unlimited,
        R.string.marketing_premium,
        R.string.marketing_smart
    )
    private var currentMarketingIndex = 0
    private val marketingHandler = Handler(Looper.getMainLooper())
    private var animationTime = 0f
    @Volatile
    private var startupResolved = false
    // True when the user explicitly opened sign-in to add/replace a source (e.g. "New sign-in"
    // after a subscription expired, or "Add source" in Settings). In that case we must NOT
    // auto-bounce back to Home just because a (now-expired) session still exists.
    private var stayForSetup = false
    private var remoteWeatherEnabled = true
    private var remoteSetupEnabled = true
    private var lastWeatherEnabled = false
    private var lastWeatherQuality = WeatherService.EFFECT_QUALITY_OFF
    private val websiteSourceHandler = Handler(Looper.getMainLooper())
    private var websiteSourcePollAttempts = 0
    private var pendingWebsiteSourceId: String? = null
    private val websiteSourceDeliveryWindowMs = 20 * 60 * 1000L
    private val focusIconAnimators = WeakHashMap<View, AnimatorSet>()
    private var crashSafeMode = false
    private val websiteSourceRunnable = object : Runnable {
        override fun run() {
            checkWebsiteDeliveredSource(scheduleNext = true)
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.mo.moplayer.util.DisplayScale.wrap(newBase))
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) com.mo.moplayer.util.ImmersiveMode.apply(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        splashScreen.setKeepOnScreenCondition { !startupResolved }
        // Sign-in can sit idle while the user types credentials or waits to scan a QR
        // code from a phone. Keep the TV panel awake so it never dims mid-setup.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }

        lifecycleScope.launch {
            val (safeMode, hasSavedSession) = withContext(Dispatchers.IO) {
                CrashGuard.shouldUseSafeMode(this@LoginActivity) to (repository.getActiveServerSync() != null)
            }
            crashSafeMode = safeMode
            val shouldStayForSetup =
                intent?.getBooleanExtra(EXTRA_ACTIVATION_COMPLETED, false) == true ||
                    intent?.getBooleanExtra("add_new_server", false) == true
            stayForSetup = shouldStayForSetup

            if (hasSavedSession && !safeMode && !shouldStayForSetup) {
                startupResolved = true
                navigateToHome()
                return@launch
            }

            binding = ActivityLoginBinding.inflate(layoutInflater)
            setContentView(binding.root)
            window.setBackgroundDrawableResource(R.color.cinematic_bg_base)

            setupUI()
            setupKeyboard()
            setupBackNavigation()
            setupFormNavigation()
            setupPasswordToggle()
            observeViewModel()
            handleActivationCompletedIntent(intent)
            showCrashSafeModeIfNeeded(safeMode)
            startupResolved = true

            // Defer heavy DataStore/Compose/backdrop initialization until after the first
            // frame renders so low-tier TVs don't stall on splash screen timeout.
            binding.root.post {
                if (isFinishing || isDestroyed) return@post
                setupHtcBackground()
                applyRemoteConfig()
                applySavedActivationState()
                startEntranceAnimations()
                startWebsiteSourcePollingIfActivated()
            }
            binding.root.postDelayed({
                CrashGuard.markStable(this@LoginActivity)
            }, 8_000L)
        }
    }

    private fun showCrashSafeModeIfNeeded(enabled: Boolean) {
        if (!enabled) return
        val summary = CrashGuard.lastCrashSummary(this) ?: getString(R.string.crash_guard_unknown)
        binding.tvErrorClean.text = getString(R.string.crash_guard_safe_mode_message, summary)
        binding.tvErrorClean.isVisible = true
        binding.tvErrorClean.requestFocus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        stayForSetup = intent.getBooleanExtra(EXTRA_ACTIVATION_COMPLETED, false) ||
            intent.getBooleanExtra("add_new_server", false)
        if (::binding.isInitialized) {
            applySavedActivationState()
            handleActivationCompletedIntent(intent)
        }
    }

    private fun applyRemoteConfig() {
        lifecycleScope.launch {
            applyRemoteConfigState(withContext(Dispatchers.IO) { appRemoteConfigService.cachedConfig() })
            val config = appRemoteConfigService.fetchConfig()
            applyRemoteConfigState(config)
        }
    }

    private fun applyRemoteConfigState(config: AppRemoteConfig) {
        remoteWeatherEnabled = config.weatherEnabled
        binding.weatherWidget.visibility = if (remoteWeatherEnabled) View.VISIBLE else View.GONE
        val blockedMessage = when {
            !config.enabled -> config.message.ifBlank { getString(R.string.remote_config_unavailable_retry_later) }
            config.maintenanceMode -> config.message.ifBlank { getString(R.string.remote_config_maintenance_check_back) }
            config.forceUpdate && BuildConfig.VERSION_CODE < config.minimumVersionCode ->
                config.message.ifBlank { getString(R.string.remote_config_update_required) }
            else -> null
        }

        val setupEnabled = blockedMessage == null
        remoteSetupEnabled = setupEnabled
        val loading = viewModel.isLoading.value == true
        binding.btnConnectClean.isEnabled = setupEnabled && !loading
        binding.btnImportM3uClean.isEnabled = setupEnabled && !loading
        binding.btnImportM3uLocalClean.isEnabled = setupEnabled && !loading
        binding.btnChooseActivation.isEnabled = setupEnabled
        binding.btnPasteSource.isEnabled = setupEnabled && !loading

        if (!setupEnabled) {
            binding.tvErrorClean.text = blockedMessage
            binding.tvErrorClean.isVisible = true
            revealMessage()
        } else if (config.message.isNotBlank()) {
            binding.tvErrorClean.text = config.message
            binding.tvErrorClean.isVisible = true
        }
    }

    private fun setupHtcBackground() {
        val reducedVisuals = shouldUseReducedLoginVisuals()
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(themeManager.currentAccentColor, themeManager.appearance, ::Pair).collect { (color, appearance) ->
                applyLoginTheme(color, appearance)
            }
        }
        binding.htcAnimatedBackground.setTvOptimizationMode(isTvDevice())
        binding.htcAnimatedBackground.setCinematicMode(!reducedVisuals)
        binding.htcAnimatedBackground.setAnimationEnabled(!reducedVisuals)
        binding.weatherOverlay.visibility = View.GONE
        binding.loginSky.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            (v as com.mo.moplayer.ui.living.sky.LivingSkyView).setHorizon(v.height * 0.62f)
        }
        CinematicBackgroundController.applyBackgroundProfile(
            mode = if (reducedVisuals) BackgroundVisualMode.REDUCED_MOTION else BackgroundVisualMode.CITY_WALLPAPER_LOGIN,
            background = binding.htcAnimatedBackground,
            weatherOverlay = binding.weatherOverlay,
            wallpaperView = binding.ivLoginCityWallpaper,
            wallpaperScrim = binding.viewLoginWallpaperScrim
        )

        lifecycleScope.launch {
            backgroundManager.wallpaperSelection.collect { selection ->
                val custom = withContext(Dispatchers.IO) {
                    backgroundManager.getCustomImageFile().takeIf {
                        selection.theme == BackgroundManager.THEME_CUSTOM_IMAGE && it.isFile
                    }?.absolutePath
                }
                binding.htcAnimatedBackground.initializeFromSettings(
                    customImagePath = custom,
                    currentTheme = selection.theme,
                    particleColor = themeManager.currentAccentColor.value
                )
            }
        }
        observeLoginWallpaper()

        binding.weatherWidget.initialize(weatherService)
        binding.weatherWidget.setLowPowerMode(reducedVisuals)
        binding.weatherWidget.isFocusable = false
        binding.weatherWidget.isFocusableInTouchMode = false
        binding.weatherWidget.isClickable = false
        binding.weatherWidget.visibility = if (remoteWeatherEnabled) View.VISIBLE else View.GONE

        setupWeatherOverlay()
    }

    private fun observeLoginWallpaper() {
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(backgroundManager.currentTheme, backgroundManager.cityWallpaperState) { theme, state ->
                state.takeIf { theme == BackgroundManager.THEME_CITY_WALLPAPER }
            }.collect { state ->
                val imagePath = state?.imagePath
                val shouldShowWallpaper = withContext(Dispatchers.IO) {
                    !imagePath.isNullOrBlank() && java.io.File(imagePath).isFile
                }

                val usableImagePath = imagePath?.takeIf { shouldShowWallpaper }
                if (usableImagePath != null) {
                    binding.ivLoginCityWallpaper.visibility = View.VISIBLE
                    binding.ivLoginCityWallpaper.alpha = 1f
                    binding.viewLoginWallpaperScrim.visibility = View.VISIBLE
                    binding.viewLoginWallpaperScrim.alpha = 0.36f
                    val revision = usableImagePath to state?.lastUpdatedEpochMs
                    if (binding.ivLoginCityWallpaper.tag != revision) {
                        binding.ivLoginCityWallpaper.tag = revision
                        Glide.with(this@LoginActivity)
                            .load(java.io.File(usableImagePath))
                            .signature(com.bumptech.glide.signature.ObjectKey(revision))
                            .centerCrop()
                            .into(binding.ivLoginCityWallpaper)
                    }
                } else {
                    Glide.with(this@LoginActivity).clear(binding.ivLoginCityWallpaper)
                    binding.ivLoginCityWallpaper.tag = null
                    binding.ivLoginCityWallpaper.visibility = View.GONE
                    binding.viewLoginWallpaperScrim.visibility = View.GONE
                }
            }
        }

        lifecycleScope.launch {
            if (backgroundManager.currentTheme.first() == BackgroundManager.THEME_CITY_WALLPAPER) {
                backgroundManager.refreshCityWallpaper(force = false)
            }
        }
    }
    
    private fun setupWeatherOverlay() {
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(
                weatherService.weatherEnabled,
                weatherService.weatherEffectsQuality,
                weatherService.weatherReduceMotion,
                weatherService.weatherDisableLightning,
                weatherService.cachedWeather,
                themeManager.appearance,
                backgroundManager.wallpaperSelection
            ) { values ->
                WeatherOverlayState(
                    enabled = values[0] as Boolean,
                    quality = values[1] as Int,
                    reduceMotion = values[2] as Boolean,
                    disableLightning = values[3] as Boolean,
                    weatherData = values[4] as WeatherService.WeatherData?,
                    appearance = values[5] as ClassicAppearance,
                    wallpaperTheme = (values[6] as BackgroundManager.WallpaperSelection).theme
                )
            }.collect { (enabled, quality, reduceMotion, disableLightning, weatherData, appearance, wallpaperTheme) ->
                val reducedVisuals = shouldUseReducedLoginVisuals()
                lastWeatherEnabled = enabled
                lastWeatherQuality = quality
                val weatherVisible = enabled && remoteWeatherEnabled
                binding.weatherWidget.visibility = if (weatherVisible) android.view.View.VISIBLE else android.view.View.GONE
                val effective = weatherService.resolveEffectiveQuality(quality)
                val showSky = !crashSafeMode &&
                    appearance.showsSky &&
                    weatherVisible &&
                    effective != WeatherService.EFFECT_QUALITY_OFF
                binding.weatherOverlay.visibility = android.view.View.GONE
                binding.loginSky.visibility = if (showSky) android.view.View.VISIBLE else android.view.View.GONE
                val photo = when (wallpaperTheme) {
                    BackgroundManager.THEME_CITY_WALLPAPER -> backgroundManager.hasCityWallpaper()
                    BackgroundManager.THEME_CUSTOM_IMAGE -> backgroundManager.hasCustomImage()
                    else -> false
                }
                val layer = if (photo) com.mo.moplayer.ui.living.sky.SkyLayer.WEATHER_ONLY else com.mo.moplayer.ui.living.sky.SkyLayer.FULL
                val skyQuality = com.mo.moplayer.ui.living.sky.SkyQualityPolicy.resolve(
                    configuredQuality = quality,
                    tier = com.mo.moplayer.util.DevicePerformance.tier(this@LoginActivity),
                    motionAllowed = !reducedVisuals && !reduceMotion,
                    livingMode = appearance.livingSky
                )
                val animated = skyQuality != com.mo.moplayer.ui.living.sky.SkyQuality.STATIC
                binding.loginSky.setRendering(
                    layer = layer,
                    quality = skyQuality,
                    lightning = !disableLightning
                )
                binding.loginSky.setBaseColor(appearance.background)
                binding.loginSky.setGrade(appearance.glow, appearance.skyGrade)
                binding.loginSky.setHostRunning(showSky && animated)
                binding.htcAnimatedBackground.visibility = if (showSky && layer == com.mo.moplayer.ui.living.sky.SkyLayer.FULL) {
                    View.INVISIBLE
                } else {
                    View.VISIBLE
                }
                binding.loginSky.setConditions(
                    weatherData?.let { data ->
                        com.mo.moplayer.ui.living.sky.SkyConditions(
                            category = weatherService.getWeatherCategory(data.conditionCode),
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
                    } ?: com.mo.moplayer.ui.living.sky.SkyConditions(
                        isDay = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) in 7..18
                    )
                )
            }
        }
    }

    private data class WeatherOverlayState(
        val enabled: Boolean,
        val quality: Int,
        val reduceMotion: Boolean,
        val disableLightning: Boolean,
        val weatherData: WeatherService.WeatherData?,
        val appearance: ClassicAppearance,
        val wallpaperTheme: Int
    )

    private fun setupKeyboard() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val scroll = binding.loginScroll
        // NestedScrollView otherwise starts a second smooth scroll on resize,
        // moving the active field above its label on a short landscape screen.
        scroll.isSmoothScrollingEnabled = false
        val base = (scroll.layoutParams as MarginLayoutParams).bottomMargin
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if ((scroll.layoutParams as MarginLayoutParams).bottomMargin != base + keyboard) {
                scroll.updateLayoutParams<MarginLayoutParams> { bottomMargin = base + keyboard }
                scroll.doOnPreDraw {
                    if (keyboard > 0) alignEditor()
                    else if (scroll.height >= binding.loginCardClean.height) scroll.scrollTo(0, 0)
                }
            }
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun alignEditor() {
        val scroll = binding.loginScroll
        val field = currentFocus as? EditText ?: return
        if (!field.isShown) return
        val bounds = Rect()
        field.getDrawingRect(bounds)
        scroll.offsetDescendantRectToMyCoords(field, bounds)
        // Reserve the area above the cursor for the permanent field label.
        scroll.scrollTo(0, (bounds.centerY() - scroll.height * 3 / 5).coerceAtLeast(0))
    }

    private fun hideKeyboard() {
        WindowCompat.getInsetsController(window, binding.root).hide(WindowInsetsCompat.Type.ime())
    }

    private fun setupUI() = with(binding) {
        btnChooseActivation.setOnClickListener {
            startActivity(Intent(this@LoginActivity, DeviceActivationActivity::class.java))
        }
        btnChooseXtream.setOnClickListener { showSourceForm(LoginViewModel.LoginTab.XTREAM) }
        btnChooseM3u.setOnClickListener { showSourceForm(LoginViewModel.LoginTab.M3U) }
        btnPasteSource.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = runCatching { clipboard.primaryClip }.getOrNull()
            val link = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
            previewLink(link, fromMenu = true)
        }
        btnConnectClean.setOnClickListener { attemptXtreamConnect() }
        btnImportM3uClean.setOnClickListener { attemptM3uImport() }
        btnImportM3uLocalClean.setOnClickListener { openM3uFilePicker() }
        btnBackToMethodsClean.setOnClickListener { showInitialSetupChoices() }
        listOf(
            btnChooseActivation to ivActivationIcon,
            btnChooseXtream to ivXtreamIcon,
            btnChooseM3u to ivM3uIcon
        ).forEach { (action, icon) ->
            applyPremiumFocus(action, icon, 1.015f, 1f, 1f)
        }

        // Expanding a full-width editor or button clips its edges inside ViewFlipper.
        // Leave the geometry fixed and draw the focus ring inside the control.
        setupDpadFocusOverrides()
        showInitialSetupChoices()
        listOf(etServerUrlClean, etUsernameClean, etPasswordClean, etM3uUrlClean).forEach { field ->
            field.setOnFocusChangeListener { _, focused ->
                if (focused && ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
                    loginScroll.doOnPreDraw { alignEditor() }
                }
            }
            field.doOnTextChanged { text, start, _, count ->
                if (!fillingLink) {
                    viewModel.clearError()
                    if (field === etServerUrlClean) {
                        preferredOutput = null
                        if (remoteSetupEnabled && tvErrorClean.text == getString(R.string.login_paste_incomplete)) {
                            tvErrorClean.isVisible = false
                        }
                    }
                    // A single keystroke must never complete a partially typed password.
                    if (field === etServerUrlClean && start == 0 && count > 1 && count == text?.length) {
                        val pasted = text.toString()
                        field.post {
                            if (formXtreamClean.isShown && field.text.toString() == pasted) {
                                previewLink(pasted, fromMenu = false)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun previewLink(text: String, fromMenu: Boolean): Boolean = with(binding) {
        val link = LoginLink.read(text)
        if (!fromMenu && (link is LoginLink.Invalid || link is LoginLink.Server)) return false
        if (!fromMenu && link is LoginLink.Playlist) {
            // An Xtream base URL may itself contain a path. Avoid switching
            // forms while the user is still editing an ambiguous address.
            val path = Uri.parse(link.url).path.orEmpty()
            if (!path.endsWith(".m3u", true) && !path.endsWith(".m3u8", true)) return false
        }
        if (link is LoginLink.Invalid || link is LoginLink.Incomplete) {
            tvErrorClean.setText(if (link is LoginLink.Invalid) R.string.login_paste_invalid else R.string.login_paste_incomplete)
            tvErrorClean.isVisible = true
            revealMessage()
            return true
        }
        fillingLink = true
        try {
            val tab = if (link is LoginLink.Playlist) LoginViewModel.LoginTab.M3U else LoginViewModel.LoginTab.XTREAM
            showSourceForm(tab)
            if (fromMenu) returningTo = btnPasteSource.id
            when (link) {
                is LoginLink.Account -> {
                    val account = link.credentials
                    preferredOutput = account.preferredOutputFormat
                    etServerUrlClean.setText(account.serverUrl)
                    etUsernameClean.setText(account.username)
                    etPasswordClean.setText(account.password)
                    btnConnectClean.requestFocus()
                }
                is LoginLink.Playlist -> {
                    if (!fromMenu) etServerUrlClean.text.clear()
                    etM3uUrlClean.setText(link.url)
                    btnImportM3uClean.requestFocus()
                }
                is LoginLink.Server -> {
                    preferredOutput = null
                    etServerUrlClean.setText(link.url)
                    etUsernameClean.text.clear()
                    etPasswordClean.text.clear()
                    etUsernameClean.requestFocus()
                }
                else -> return false
            }
            if (link !is LoginLink.Server) {
                tvLoginSubtitle.setText(R.string.login_review)
                hideKeyboard()
            }
        } finally {
            fillingLink = false
        }
        true
    }

    private fun revealMessage() {
        binding.tvErrorClean.post {
            val message = binding.tvErrorClean
            if (message.isShown) message.requestRectangleOnScreen(Rect(0, 0, message.width, message.height))
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::binding.isInitialized && !binding.setupChoicePanel.isVisible) {
                    showInitialSetupChoices()
                    return
                }
                if (isTaskRoot) {
                    exitHelper.onBackPressed()
                } else {
                    finish()
                }
            }
        })
    }

    private fun ensureInitialTvFocus() {
        binding.root.post {
            if (currentFocus == null && !binding.root.isInTouchMode) {
                if (binding.setupChoicePanel.isShown) binding.root.findViewById<View>(returningTo).requestFocus()
                else if (binding.formM3uClean.isShown) binding.etM3uUrlClean.requestFocus()
                else binding.etServerUrlClean.requestFocus()
            }
        }
    }

    private fun showInitialSetupChoices() = with(binding) {
        if (viewFlipperLoginClean.isVisible) hideKeyboard()
        setPasswordVisible(false)
        viewModel.clearError()
        if (remoteSetupEnabled) tvErrorClean.isVisible = false
        setupChoicePanel.isVisible = true
        viewFlipperLoginClean.isVisible = false
        btnBackToMethodsClean.isVisible = false
        tvLoginTitle.setText(R.string.login_clean_title)
        tvLoginSubtitle.setText(R.string.login_form_subtitle)
        loginScroll.scrollTo(0, 0)
        if (!root.isInTouchMode) root.findViewById<View>(returningTo).requestFocus()
    }

    private fun showSourceForm(tab: LoginViewModel.LoginTab) = with(binding) {
        if (viewFlipperLoginClean.isVisible) hideKeyboard()
        setPasswordVisible(false)
        viewModel.clearError()
        if (remoteSetupEnabled) tvErrorClean.isVisible = false
        val xtream = tab == LoginViewModel.LoginTab.XTREAM
        returningTo = if (xtream) btnChooseXtream.id else btnChooseM3u.id
        setupChoicePanel.isVisible = false
        viewFlipperLoginClean.isVisible = true
        viewFlipperLoginClean.displayedChild = if (xtream) 0 else 1
        btnBackToMethodsClean.isVisible = true
        tvLoginTitle.setText(if (xtream) R.string.login_choice_xtream else R.string.login_choice_m3u)
        tvLoginSubtitle.setText(if (xtream) R.string.login_xtream_help else R.string.login_playlist_help)
        loginScroll.scrollTo(0, 0)
        val field = if (xtream) etServerUrlClean else etM3uUrlClean
        field.requestFocus()
        field.setSelection(field.length())
    }

    private fun applySavedActivationState() {
        lifecycleScope.launch {
            val paired = withContext(Dispatchers.IO) {
                getSharedPreferences("activation", MODE_PRIVATE)
                    .getString("activation_status", null) == "activated"
            }
            binding.activationHint.setText(if (paired) R.string.login_paired else R.string.login_choice_activation_subtitle)
        }
    }

    private fun handleActivationCompletedIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_ACTIVATION_COMPLETED, false) != true) return

        showSourceForm(LoginViewModel.LoginTab.XTREAM)
        binding.tvErrorClean.text = getString(R.string.activation_completed_login_hint)
        binding.tvErrorClean.isVisible = true
        startWebsiteSourcePollingIfActivated()
        intent.removeExtra(EXTRA_ACTIVATION_COMPLETED)
    }

    private fun startWebsiteSourcePollingIfActivated() {
        lifecycleScope.launch {
            val shouldPoll = withContext(Dispatchers.IO) {
                val activationPrefs = getSharedPreferences("activation", MODE_PRIVATE)
                val isActivated = activationPrefs.getString("activation_status", null) == "activated"
                isActivated && isWebsiteSourceDeliveryWindowOpen(activationPrefs)
            }
            if (shouldPoll) {
                startWebsiteSourcePolling()
            } else {
                websiteSourceHandler.removeCallbacks(websiteSourceRunnable)
            }
        }
    }

    private fun isWebsiteSourceDeliveryWindowOpen(activationPrefs: android.content.SharedPreferences): Boolean {
        val activatedAt = activationPrefs.getLong("activated_at", 0L)
        val completedAt = activationPrefs.getLong("source_delivery_done_at", 0L)
        if (activatedAt <= 0L || completedAt >= activatedAt) return false
        val age = System.currentTimeMillis() - activatedAt
        return age in 0..websiteSourceDeliveryWindowMs
    }

    private fun startWebsiteSourcePolling() {
        websiteSourcePollAttempts = 0
        websiteSourceHandler.removeCallbacks(websiteSourceRunnable)
        websiteSourceHandler.postDelayed(websiteSourceRunnable, 1_000)
    }

    private fun scheduleNextWebsiteSourcePoll() {
        if (websiteSourcePollAttempts < 45 && pendingWebsiteSourceId == null) {
            websiteSourceHandler.postDelayed(websiteSourceRunnable, 4_000)
        } else if (pendingWebsiteSourceId == null && ::binding.isInitialized) {
            getSharedPreferences("activation", MODE_PRIVATE)
                .edit()
                .putLong("source_delivery_done_at", System.currentTimeMillis())
                .apply()
            binding.tvErrorClean.text = getString(R.string.website_source_wait_timeout)
            binding.tvErrorClean.isVisible = true
        }
    }

    private fun checkWebsiteDeliveredSource(scheduleNext: Boolean) {
        val activationPrefs = getSharedPreferences("activation", MODE_PRIVATE)
        if (!isWebsiteSourceDeliveryWindowOpen(activationPrefs)) {
            websiteSourceHandler.removeCallbacks(websiteSourceRunnable)
            return
        }
        val publicDeviceId = activationPrefs.getString("public_device_id", null).orEmpty()
        val sourcePullToken = getOrCreateSourcePullToken()
        if (publicDeviceId.isBlank() || sourcePullToken.isBlank() || pendingWebsiteSourceId != null) return

        websiteSourcePollAttempts += 1
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val queryDevice = URLEncoder.encode(publicDeviceId, "UTF-8")
                    val queryToken = URLEncoder.encode(sourcePullToken, "UTF-8")
                    val responseText = getWebsiteApiJson("/api/app/activation/source?publicDeviceId=$queryDevice&token=$queryToken")
                    JSONObject(responseText)
                }.getOrNull()
            }

            if (result?.optString("status") == "source_available") {
                pendingWebsiteSourceId = result.optString("sourceId")
                importWebsiteDeliveredSource(result.optJSONObject("source"))
            } else if (scheduleNext) {
                scheduleNextWebsiteSourcePoll()
            }
        }
    }

    private fun importWebsiteDeliveredSource(source: JSONObject?) {
        if (source == null) {
            binding.tvErrorClean.text = getString(R.string.website_source_failed)
            binding.tvErrorClean.isVisible = true
            ackWebsiteSource("failed", "Missing source payload")
            return
        }

        val type = source.optString("type")
        val name = source.optString("name")
        binding.tvErrorClean.text = getString(R.string.website_source_received)
        binding.tvErrorClean.isVisible = true

        when (type) {
            "xtream" -> {
                showSourceForm(LoginViewModel.LoginTab.XTREAM)
                viewModel.login(
                    source.optString("serverUrl"),
                    source.optString("username"),
                    source.optString("password")
                )
            }
            "m3u" -> {
                showSourceForm(LoginViewModel.LoginTab.M3U)
                viewModel.importM3uFromUrl(
                    source.optString("playlistUrl"),
                    name,
                    source.optString("epgUrl").takeIf { it.startsWith("http", ignoreCase = true) }
                )
            }
            else -> {
                binding.tvErrorClean.text = getString(R.string.website_source_failed)
                binding.tvErrorClean.isVisible = true
                ackWebsiteSource("failed", "Unsupported source type")
            }
        }
    }

    private fun ackWebsiteSource(status: String, message: String? = null, onDone: (() -> Unit)? = null) {
        val sourceId = pendingWebsiteSourceId ?: run {
            onDone?.invoke()
            return
        }
        val activationPrefs = getSharedPreferences("activation", MODE_PRIVATE)
        val publicDeviceId = activationPrefs.getString("public_device_id", null).orEmpty()
        val token = getOrCreateSourcePullToken()

        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val body = JSONObject().apply {
                        put("publicDeviceId", publicDeviceId)
                        put("token", token)
                        put("sourceId", sourceId)
                        put("status", status)
                        if (!message.isNullOrBlank()) put("message", message.take(240))
                    }.toString()
                    postWebsiteApiJson("/api/app/activation/source/ack", body)
                }
            }
            pendingWebsiteSourceId = null
            activationPrefs.edit()
                .putLong("source_delivery_done_at", System.currentTimeMillis())
                .apply()
            onDone?.invoke()
        }
    }

    private fun getOrCreateSourcePullToken(): String {
        val activationPrefs = getSharedPreferences("activation", MODE_PRIVATE)
        activationPrefs.getString("source_pull_token", null)?.let { existing ->
            if (existing.length >= 32) return existing
        }
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        activationPrefs.edit().putString("source_pull_token", token).apply()
        return token
    }

    private fun getWebsiteApiJson(path: String): String {
        var lastError: Throwable? = null
        com.mo.moplayer.util.WebApiEndpoint.candidateUrls(path).forEach { urlString ->
            try {
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("accept", "application/json")
                }
                return readWebsiteApiResponse(connection)
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Website API unavailable")
    }

    private fun postWebsiteApiJson(path: String, body: String): String {
        var lastError: Throwable? = null
        com.mo.moplayer.util.WebApiEndpoint.candidateUrls(path).forEach { urlString ->
            try {
                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    doOutput = true
                    setRequestProperty("content-type", "application/json")
                    setRequestProperty("accept", "application/json")
                }
                connection.outputStream.use { it.write(body.toByteArray()) }
                return readWebsiteApiResponse(connection)
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Website API unavailable")
    }

    private fun readWebsiteApiResponse(connection: HttpURLConnection): String {
        return try {
            val code = connection.responseCode
            val stream = if (code < 400) {
                connection.inputStream
            } else {
                connection.errorStream ?: connection.inputStream
            }
            val body = stream.bufferedReader().use { it.readText() }
            if (code >= 500 || (code == 404 && !body.trimStart().startsWith("{"))) {
                throw java.io.IOException("HTTP $code")
            }
            body
        } finally {
            connection.disconnect()
        }
    }

    private fun setupDpadFocusOverrides() = with(binding) {
        fun vertical(view: View, up: View, down: View) {
            view.setOnKeyListener { _, key, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val target = when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> up
                    KeyEvent.KEYCODE_DPAD_DOWN -> down
                    else -> return@setOnKeyListener false
                }
                if (target !== view && target.isShown && target.isEnabled) target.requestFocus()
                true
            }
        }
        vertical(etServerUrlClean, etServerUrlClean, etUsernameClean)
        vertical(etUsernameClean, etServerUrlClean, etPasswordClean)
        vertical(etPasswordClean, etUsernameClean, btnConnectClean)
        vertical(btnTogglePasswordClean, etUsernameClean, btnConnectClean)
        vertical(btnConnectClean, etPasswordClean, btnBackToMethodsClean)
        vertical(etM3uUrlClean, etM3uUrlClean, btnImportM3uClean)
        vertical(btnImportM3uClean, etM3uUrlClean, btnImportM3uLocalClean)
        vertical(btnImportM3uLocalClean, btnImportM3uClean, btnBackToMethodsClean)
        btnBackToMethodsClean.setOnKeyListener { _, key, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> if (formXtreamClean.isShown) btnConnectClean.requestFocus() else btnImportM3uLocalClean.requestFocus()
                KeyEvent.KEYCODE_DPAD_DOWN -> true
                else -> false
            }
        }
    }

    private fun setupPasswordToggle() {
        binding.btnTogglePasswordClean.setOnClickListener { setPasswordVisible(!isPasswordVisible) }
    }

    private fun setPasswordVisible(visible: Boolean) = with(binding) {
        if (isPasswordVisible == visible) return@with
        isPasswordVisible = visible
        val cursor = etPasswordClean.selectionStart.coerceAtLeast(0)
        etPasswordClean.transformationMethod = if (visible) null else PasswordTransformationMethod.getInstance()
        etPasswordClean.setSelection(cursor.coerceAtMost(etPasswordClean.length()))
        btnTogglePasswordClean.setImageResource(if (visible) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
        btnTogglePasswordClean.contentDescription = getString(if (visible) R.string.login_conceal else R.string.login_reveal)
    }

    private fun startEntranceAnimations() {
        if (shouldUseReducedLoginVisuals()) {
            binding.imgLogoClean.alpha = 1f
            binding.imgLogoClean.scaleX = 1f
            binding.imgLogoClean.scaleY = 1f
            binding.imgLogoClean.translationX = 0f
            binding.loginCardClean.alpha = 1f
            binding.loginCardClean.translationX = 0f
            binding.tvDeveloperCreditClean.alpha = 0.6f
            binding.tvDeveloperCreditClean.translationY = 0f
            return
        }

        // 1. Logo Entrance with Slide, Scale, and Fade
        binding.imgLogoClean.alpha = 0f
        binding.imgLogoClean.scaleX = 0.85f
        binding.imgLogoClean.scaleY = 0.85f
        binding.imgLogoClean.translationX = -50f
        binding.imgLogoClean.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .setDuration(TvCinematicTokens.ENTER_EXIT_DURATION_MS)
            .setStartDelay(80)
            .setInterpolator(TvCinematicTokens.FOCUS_INTERPOLATOR)
            .start()

        // 2. Login Card Entrance with Slide and Fade
        binding.loginCardClean.alpha = 0f
        binding.loginCardClean.translationX = 100f
        binding.loginCardClean.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(TvCinematicTokens.ENTER_EXIT_DURATION_MS)
            .setStartDelay(120)
            .setInterpolator(TvCinematicTokens.FOCUS_INTERPOLATOR)
            .start()

        // 3. Developer Credit Fade In
        binding.tvDeveloperCreditClean.alpha = 0f
        binding.tvDeveloperCreditClean.translationY = 30f
        binding.tvDeveloperCreditClean.animate()
            .alpha(0.6f)
            .translationY(0f)
            .setDuration(TvCinematicTokens.ENTER_EXIT_DURATION_MS)
            .setStartDelay(180)
            .start()

        Handler(Looper.getMainLooper()).postDelayed({ startLogoAnimations() }, 220)
    }

    private fun startLogoAnimations() {
        // Single calm pulse instead of infinite breathing/floating loops.
        logoAnimatorSet?.cancel()
        logoAnimatorSet = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(binding.imgLogoClean, "scaleX", 1f, 1.03f, 1f),
                ObjectAnimator.ofFloat(binding.imgLogoClean, "scaleY", 1f, 1.03f, 1f),
                ObjectAnimator.ofFloat(binding.imgLogoClean, "alpha", 1f, 0.96f, 1f)
            )
            duration = 900
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun setupFormNavigation() {
        // Xtream form
        binding.etServerUrlClean.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_NEXT) {
                binding.etUsernameClean.requestFocus()
                true
            } else false
        }

        binding.etUsernameClean.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_NEXT) {
                binding.etPasswordClean.requestFocus()
                true
            } else false
        }

        binding.etPasswordClean.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptXtreamConnect()
                true
            } else false
        }

        // M3U form
        binding.etM3uUrlClean.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptM3uImport()
                true
            } else false
        }
    }

    private fun observeViewModel() {
        viewModel.isLoading.observe(this) { isLoading ->
            binding.loadingOverlayClean.isVisible = isLoading

            if (isLoading) {
                startLoadingAnimations()
                startMarketingTextRotation()
            } else {
                stopLoadingAnimations()
                stopMarketingTextRotation()
            }

            binding.btnPasteSource.isEnabled = remoteSetupEnabled && !isLoading
            binding.btnConnectClean.isEnabled = remoteSetupEnabled && !isLoading
            binding.btnImportM3uClean.isEnabled = remoteSetupEnabled && !isLoading
            binding.btnImportM3uLocalClean.isEnabled = remoteSetupEnabled && !isLoading
        }

        viewModel.loginState.observe(this) { state ->
            when (state) {
                is LoginViewModel.LoginState.Idle -> {
                    binding.tvErrorClean.isVisible = false
                }
                is LoginViewModel.LoginState.AlreadyLoggedIn -> {
                    // Don't bounce back to Home when the user explicitly came to add/replace a
                    // source (e.g. "New sign-in" after expiry) — keep them on the sign-in form.
                    if (!stayForSetup) navigateToHome()
                }
                is LoginViewModel.LoginState.Success -> {
                    Toast.makeText(this, R.string.login_success, Toast.LENGTH_SHORT).show()
                    if (pendingWebsiteSourceId != null) {
                        ackWebsiteSource("imported") { navigateToHome() }
                    } else {
                        navigateToHome()
                    }
                }
                is LoginViewModel.LoginState.M3uImported -> {
                    Toast.makeText(this, getString(R.string.login_playlist_imported), Toast.LENGTH_SHORT).show()
                    if (pendingWebsiteSourceId != null) {
                        ackWebsiteSource("imported") { navigateToHome() }
                    } else {
                        navigateToHome()
                    }
                }
                is LoginViewModel.LoginState.Error -> {
                    if (pendingWebsiteSourceId != null) {
                        ackWebsiteSource("failed", safeLoginError(state.message))
                    }
                    binding.tvErrorClean.text = safeLoginError(state.message)
                    binding.tvErrorClean.isVisible = true
                    revealMessage()
                    animateErrorShake()
                }
                else -> {}
            }
        }
        
    }

    private fun safeLoginError(message: String): String {
        val lower = message.lowercase()
        val mayContainSourceSecret =
            lower.contains("http://") ||
            lower.contains("https://") ||
            lower.contains("username=") ||
            lower.contains("password=") ||
            lower.contains("token=") ||
            lower.contains("illegal character")

        return if (mayContainSourceSecret) {
            getString(R.string.login_error_source_import_failed)
        } else {
            message
        }
    }

    private fun startMarketingTextRotation() {
        currentMarketingIndex = 0
        rotateMarketingText()
    }

    private fun rotateMarketingText() {
        if (binding.loadingOverlayClean.isVisible) {
            binding.tvMarketingTextClean.animate()
                .alpha(0f)
                .setDuration(400)
                .withEndAction {
                    currentMarketingIndex = (currentMarketingIndex + 1) % marketingMessages.size
                    binding.tvMarketingTextClean.setText(marketingMessages[currentMarketingIndex])
                    
                    binding.tvMarketingTextClean.animate()
                        .alpha(1f)
                        .setDuration(400)
                        .start()
                }
                .start()

            marketingHandler.postDelayed({
                rotateMarketingText()
            }, 3000)
        }
    }

    private fun stopMarketingTextRotation() {
        marketingHandler.removeCallbacksAndMessages(null)
    }

    private fun startLoadingAnimations() {
        val logoPulse = ObjectAnimator.ofFloat(
            binding.loadingLogoClean, "alpha", 1f, 0.6f, 1f
        ).apply {
            duration = 900
            repeatCount = 1
            interpolator = AccelerateDecelerateInterpolator()
        }

        val logoScale = ObjectAnimator.ofFloat(
            binding.loadingLogoClean, "scaleX", 1f, 1.05f, 1f
        ).apply {
            duration = 900
            repeatCount = 1
            interpolator = AccelerateDecelerateInterpolator()
        }

        val logoScaleY = ObjectAnimator.ofFloat(
            binding.loadingLogoClean, "scaleY", 1f, 1.05f, 1f
        ).apply {
            duration = 900
            repeatCount = 1
            interpolator = AccelerateDecelerateInterpolator()
        }

        loadingAnimatorSet = AnimatorSet().apply {
            playTogether(logoPulse, logoScale, logoScaleY)
            start()
        }
    }

    private fun stopLoadingAnimations() {
        loadingAnimatorSet?.cancel()
        loadingAnimatorSet = null
        
        binding.loadingLogoClean.alpha = 1f
        binding.loadingLogoClean.scaleX = 1f
        binding.loadingLogoClean.scaleY = 1f
    }

    private fun attemptXtreamConnect() {
        if (!remoteSetupEnabled || viewModel.isLoading.value == true) return
        hideKeyboard()
        setPasswordVisible(false)
        val serverUrl = binding.etServerUrlClean.text.toString().trim()
        if (previewLink(serverUrl, fromMenu = false)) return
        listOf(binding.etServerUrlClean, binding.etUsernameClean, binding.etPasswordClean)
            .firstOrNull { it.text.isBlank() }?.requestFocus()
        val username = binding.etUsernameClean.text.toString()
        val password = binding.etPasswordClean.text.toString()
        viewModel.login(serverUrl, username.trim(), password, preferredOutput)
    }

    private fun attemptM3uImport() {
        if (!remoteSetupEnabled || viewModel.isLoading.value == true) return
        hideKeyboard()
        val m3uUrl = binding.etM3uUrlClean.text.toString().trim()
        if (m3uUrl.isBlank()) binding.etM3uUrlClean.requestFocus()
        viewModel.importM3uFromUrl(m3uUrl, "")
    }
    
    private fun openM3uFilePicker() {
        openM3uFilePickerWithFallback()
    }
    
    private fun openM3uFilePickerWithFallback() {
        // Try OpenDocument first (best option - persistent URI)
        try {
            m3uFilePicker.launch(arrayOf(
                "application/vnd.apple.mpegurl",
                "audio/mpegurl",
                "text/plain",
                "*/*"
            ))
        } catch (e: android.content.ActivityNotFoundException) {
            // Fallback to GetContent if OpenDocument is not supported
            try {
                m3uFilePickerFallback.launch("*/*")
            } catch (e2: android.content.ActivityNotFoundException) {
                // Final fallback: use Intent directly
                try {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "*/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                    val chooser = Intent.createChooser(intent, getString(R.string.login_select_m3u_file))
                    @Suppress("DEPRECATION")
                    startActivityForResult(chooser, REQUEST_CODE_M3U_PICKER)
                } catch (e3: android.content.ActivityNotFoundException) {
                    Toast.makeText(
                        this,
                        getString(R.string.login_no_file_picker_app),
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e3: Exception) {
                    Toast.makeText(
                        this,
                        getString(R.string.login_failed_open_file_picker, e3.message ?: ""),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e2: Exception) {
                Toast.makeText(
                    this,
                    getString(R.string.login_failed_open_file_picker, e2.message ?: ""),
                    Toast.LENGTH_SHORT
                ).show()
            }
        } catch (e: Exception) {
            // Try fallback on any exception
            try {
                m3uFilePickerFallback.launch("*/*")
            } catch (e2: Exception) {
                Toast.makeText(
                    this,
                    getString(R.string.login_failed_open_file_picker, e2.message ?: ""),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    
    private fun handleM3uFile(uri: Uri) {
        try {
            viewModel.importM3uFromFile(uri, getString(R.string.login_local_playlist_name))
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, getString(R.string.login_error_reading_file, e.message ?: ""), Toast.LENGTH_SHORT).show()
        }
    }

    private fun animateErrorShake() {
        if (shouldUseReducedLoginVisuals()) return
        val shakeAnim = AnimationUtils.loadAnimation(this, R.anim.anim_shake_error)
        binding.tvErrorClean.startAnimation(shakeAnim)
    }

    private fun navigateToHome() {
        if (isFinishing || isDestroyed) return
        lifecycleScope.launch {
            val needsSetup = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.mo.moplayer.ui.settings.SettingsActivity.needsPersonalization(this@LoginActivity)
            }
            if (isFinishing || isDestroyed) return@launch
            val intent = if (needsSetup) {
                com.mo.moplayer.ui.setup.LivingSetupActivity.intent(this@LoginActivity, firstSetup = true)
            } else {
                Intent(this@LoginActivity, HomeActivity::class.java)
            }
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            finish()
        }
    }

    private fun isTvDevice(): Boolean {
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        return uiModeManager.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
    }

    private fun shouldUseReducedLoginVisuals(): Boolean {
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return activityManager?.isLowRamDevice == true ||
            DevicePerformance.isLow(this) ||
            crashSafeMode
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_M3U_PICKER && resultCode == android.app.Activity.RESULT_OK) {
            data?.data?.let { uri ->
                handleM3uFile(uri)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        applySavedActivationState()
        ensureInitialTvFocus()
        startWebsiteSourcePollingIfActivated()
        if (shouldUseReducedLoginVisuals()) {
            binding.htcAnimatedBackground.pauseAnimation()
            binding.htcAnimatedBackground.setAnimationEnabled(false)
            binding.htcAnimatedBackground.setCinematicMode(false)
            binding.weatherOverlay.visibility = View.GONE
            binding.weatherOverlay.pauseAnimation()
            binding.loginSky.setHostRunning(false)
        } else {
            binding.htcAnimatedBackground.setCinematicMode(true)
            binding.htcAnimatedBackground.setAnimationEnabled(true)
            binding.htcAnimatedBackground.resumeAnimation()
            val appearance = themeManager.appearance.value
            val animatedSky = appearance.livingSky &&
                lastWeatherEnabled &&
                remoteWeatherEnabled &&
                lastWeatherQuality != WeatherService.EFFECT_QUALITY_OFF
            binding.weatherOverlay.visibility = View.GONE
            binding.weatherOverlay.pauseAnimation()
            binding.loginSky.setHostRunning(animatedSky && binding.loginSky.visibility == View.VISIBLE)
        }
    }

    override fun onPause() {
        super.onPause()
        if (!::binding.isInitialized) return
        setPasswordVisible(false)
        binding.htcAnimatedBackground.pauseAnimation()
        binding.weatherOverlay.pauseAnimation()
        binding.loginSky.setHostRunning(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!::binding.isInitialized) return
        marketingHandler.removeCallbacksAndMessages(null)
        websiteSourceHandler.removeCallbacksAndMessages(null)
        logoAnimatorSet?.cancel()
        loadingAnimatorSet?.cancel()
        focusIconAnimators.values.forEach { it.cancel() }
        focusIconAnimators.clear()
        exitHelper.dismissDialog()
    }

    private fun chainFocusListener(view: View, block: (View, Boolean) -> Unit) {
        val existing = view.onFocusChangeListener
        view.onFocusChangeListener = View.OnFocusChangeListener { focusedView, hasFocus ->
            existing?.onFocusChange(focusedView, hasFocus)
            block(focusedView, hasFocus)
        }
    }

    private fun applyPremiumFocus(
        target: View,
        icon: View?,
        focusedScale: Float,
        unfocusedAlpha: Float,
        focusedAlpha: Float
    ) {
        target.alpha = unfocusedAlpha
        chainFocusListener(target) { view, hasFocus ->
            view.isSelected = hasFocus
            view.animate()
                .scaleX(if (hasFocus) focusedScale else 1f)
                .scaleY(if (hasFocus) focusedScale else 1f)
                .alpha(if (hasFocus) focusedAlpha else unfocusedAlpha)
                .translationZ(if (hasFocus) 18f else 0f)
                .setDuration(if (hasFocus) TvCinematicTokens.FOCUS_IN_DURATION_MS else TvCinematicTokens.FOCUS_OUT_DURATION_MS)
                .setInterpolator(TvCinematicTokens.FOCUS_INTERPOLATOR)
                .start()

            if (icon != null) {
                toggleFocusIconPulse(icon, hasFocus)
            }
        }
    }

    private fun toggleFocusIconPulse(icon: View, active: Boolean) {
        focusIconAnimators.remove(icon)?.cancel()
        if (!active) {
            icon.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .alpha(1f)
                .setDuration(140)
                .start()
            return
        }

        // Weak TV boxes: a continuous 4-track infinite pulse on every focused method icon causes
        // visible jank during sign-in. Settle on a single static lift instead.
        if (DevicePerformance.isLow(this)) {
            icon.animate()
                .scaleX(1.08f)
                .scaleY(1.08f)
                .translationY(-3f)
                .setDuration(160)
                .start()
            return
        }

        val scaleX = ObjectAnimator.ofFloat(icon, View.SCALE_X, 1f, 1.08f, 1f).apply {
            duration = 1200
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.RESTART
        }
        val scaleY = ObjectAnimator.ofFloat(icon, View.SCALE_Y, 1f, 1.08f, 1f).apply {
            duration = 1200
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.RESTART
        }
        val floatY = ObjectAnimator.ofFloat(icon, View.TRANSLATION_Y, 0f, -3f, 0f).apply {
            duration = 1200
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.RESTART
        }
        val alpha = ObjectAnimator.ofFloat(icon, View.ALPHA, 1f, 0.88f, 1f).apply {
            duration = 1200
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.RESTART
        }

        AnimatorSet().apply {
            playTogether(scaleX, scaleY, floatY, alpha)
            interpolator = AccelerateDecelerateInterpolator()
            start()
            focusIconAnimators[icon] = this
        }
    }

    private fun applyLoginTheme(color: Int, appearance: ClassicAppearance) {
        val density = resources.displayMetrics.density
        binding.htcAnimatedBackground.setAppearance(appearance)
        binding.htcAnimatedBackground.setParticleColor(color)
        binding.htcAnimatedBackground.photoDim = appearance.photoShade

        // Hero brand light: a soft radial accent aura behind the unboxed mark.
        val auraRadius = (resources.getDimension(R.dimen.login_brand_mark_width) * 0.5f).coerceAtLeast(48f * density)
        val haloAura = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = auraRadius
            colors = intArrayOf(
                ColorUtils.setAlphaComponent(color, 76),
                ColorUtils.setAlphaComponent(color, 26),
                Color.TRANSPARENT
            )
            setGradientCenter(0.5f, 0.5f)
        }
        // The brand lockup is unboxed: only a soft accent light behind the large mark, and a
        // plain white wordmark. A glass tile and pill made the logo look small and boxed in.
        haloAura.gradientRadius = auraRadius * 1.6f
        binding.logoHaloContainer.background = haloAura
        binding.tvLoginBrandBadge.background = null
        binding.tvLoginBrandBadge.setTextColor(Color.WHITE)

        // Main right-side panel surface & method cards
        setBackgroundPreservingPadding(
            binding.loginCardClean,
            FocusStyleHelper.createPanelSurface(this, color, appearance, cornerRadiusDp = 20f)
        )
        listOf(binding.btnChooseActivation, binding.btnChooseXtream, binding.btnChooseM3u).forEach { row ->
            setBackgroundPreservingPadding(row, FocusStyleHelper.createLivingControl(this, color, appearance))
        }
        listOf(binding.badgeActivationIcon, binding.badgeXtreamIcon, binding.badgeM3uIcon).forEach { badge ->
            badge.background = FocusStyleHelper.createBadgePill(
                accentColor = color,
                fillAlpha = 50,
                strokeAlpha = 120,
                cornerRadiusDp = 12f,
                density = density
            )
        }
        setBackgroundPreservingPadding(
            binding.tvQrBadge,
            FocusStyleHelper.createBadgePill(
                accentColor = color,
                fillAlpha = 58,
                strokeAlpha = 165,
                cornerRadiusDp = 999f,
                density = density
            )
        )

        // Primary & secondary CTA buttons synchronized with ThemeManager + ButtonStyleHelper
        val primaryForeground = buttonStyleHelper.createThemedButtonTextColors()
        listOf(binding.btnConnectClean, binding.btnImportM3uClean).forEach { cta ->
            cta.backgroundTintList = null
            setBackgroundPreservingPadding(cta, buttonStyleHelper.createThemedButtonBackground(this))
            cta.setTextColor(primaryForeground)
        }
        listOf(binding.btnImportM3uLocalClean, binding.btnBackToMethodsClean, binding.btnPasteSource).forEach { secondary ->
            secondary.backgroundTintList = null
            setBackgroundPreservingPadding(secondary, buttonStyleHelper.createSecondaryButtonBackground(this))
            secondary.setTextColor(ContextCompat.getColor(this, R.color.login_white))
        }

        // Focus ring stays inside the measured field, including the reveal control.
        listOf(
            binding.etServerUrlClean,
            binding.etUsernameClean,
            binding.etPasswordClean,
            binding.etM3uUrlClean,
            binding.btnTogglePasswordClean
        ).forEach { field ->
            setBackgroundPreservingPadding(field, createLoginInputBackground(color, appearance, density))
        }
    }

    private fun createLoginInputBackground(
        accentColor: Int,
        appearance: ClassicAppearance,
        density: Float
    ): StateListDrawable {
        val corner = 12f * density
        val baseFill = ColorUtils.setAlphaComponent(appearance.background, 212)
        val focusedFill = ColorUtils.blendARGB(baseFill, accentColor, 0.16f)
        val focusedStroke = ColorUtils.blendARGB(accentColor, Color.WHITE, 0.52f)
        val normalStroke = ColorUtils.setAlphaComponent(Color.WHITE, 54)

        fun box(fill: Int, strokeColor: Int, strokeDp: Float) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = corner
            setColor(fill)
            setStroke((strokeDp * density).toInt().coerceAtLeast(1), strokeColor)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), box(focusedFill, focusedStroke, 2f))
            addState(intArrayOf(), box(baseFill, normalStroke, 1f))
        }
    }

    private fun setBackgroundPreservingPadding(view: View, drawable: android.graphics.drawable.Drawable) {
        val left = view.paddingLeft
        val top = view.paddingTop
        val right = view.paddingRight
        val bottom = view.paddingBottom
        view.background = drawable
        view.setPadding(left, top, right, bottom)
    }

}
