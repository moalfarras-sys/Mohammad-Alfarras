package com.mo.moplayer.ui.settings

import androidx.core.view.doOnNextLayout
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.format.DateUtils
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mo.moplayer.BuildConfig
import com.mo.moplayer.R
import com.mo.moplayer.ui.common.BaseTvActivity
import com.mo.moplayer.databinding.ActivitySettingsBinding
import com.mo.moplayer.ui.login.LoginActivity
import com.mo.moplayer.ui.settings.adapters.SourceStatusAdapter
import com.mo.moplayer.ui.settings.adapters.SettingsCategoryAdapter
import com.mo.moplayer.util.BackgroundManager
import com.mo.moplayer.util.CrashGuard
import com.mo.moplayer.util.ParentalLockManager
import com.mo.moplayer.util.PlayerPreferences
import com.mo.moplayer.util.SmartRefreshManager
import com.mo.moplayer.util.DisplayScale
import com.mo.moplayer.util.ThemeManager
import com.mo.moplayer.data.football.FootballService
import com.mo.moplayer.data.update.AppUpdateInfo
import com.mo.moplayer.data.update.UpdateInstallResult
import com.mo.moplayer.data.update.UpdateRepository
import com.mo.moplayer.data.weather.WeatherService
import dagger.hilt.android.AndroidEntryPoint
import android.app.AlertDialog
import android.net.Uri
import android.widget.ListView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.graphics.ColorUtils
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.common.utils.FocusMapRegistry
import com.mo.moplayer.util.FocusStyleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class SettingsActivity : BaseTvActivity() {
    
    override val screenId: String = "settings"
    // The category cursor and each section's last control are tracked separately.
    override val enableFocusTracking = false
    override val restoreFocusOnResume = false
    
    companion object {
        private const val REQUEST_CODE_IMAGE_PICKER = 1001
        private const val FIRST_SETUP = "classic_first_setup"
        fun needsPersonalization(context: android.content.Context) =
            !context.getSharedPreferences(FIRST_SETUP, MODE_PRIVATE).getBoolean("completed", false)

        fun completePersonalization(context: android.content.Context) {
            context.getSharedPreferences(FIRST_SETUP, MODE_PRIVATE).edit().putBoolean("completed", true).apply()
        }

        fun personalizationIntent(context: android.content.Context) =
            Intent(context, SettingsActivity::class.java).putExtra(FIRST_SETUP, true)

        private const val EXTRA_OPEN_PANEL = "open_panel"
    }

    private val firstSetup by lazy { intent.getBooleanExtra(FIRST_SETUP, false) }
    private var setupSection = "background"
    private lateinit var binding: ActivitySettingsBinding
    private val viewModel: SettingsViewModel by viewModels()

    @Inject
    lateinit var parentalLockManager: ParentalLockManager
    
    @Inject
    lateinit var playerPreferences: PlayerPreferences
    
    @Inject
    lateinit var weatherService: WeatherService

    @Inject
    lateinit var footballService: FootballService

    @Inject
    lateinit var smartRefreshManager: SmartRefreshManager
    
    @Inject
    lateinit var locationService: com.mo.moplayer.data.location.IpLocationService

    @Inject
    lateinit var tvUiPreferences: com.mo.moplayer.util.TvUiPreferences

    @Inject
    lateinit var appRemoteConfigService: com.mo.moplayer.data.config.AppRemoteConfigService

    private lateinit var categoryAdapter: SettingsCategoryAdapter
    private lateinit var sourceStatusAdapter: SourceStatusAdapter
    private var currentPanel = SettingsPanel.SERVER
    private var lastPanelFocusId = mutableMapOf<SettingsPanel, Int>()
    private val panelRoots: MutableMap<SettingsPanel, View> = mutableMapOf()
    private var serverRefreshInFlight = false
    private var updateInfo: AppUpdateInfo? = null
    private var updateCheckInFlight = false
    private var updateDownloadInFlight = false
    private val updateRepository by lazy(LazyThreadSafetyMode.NONE) { UpdateRepository(applicationContext) }
    private val accentChipViews = mutableMapOf<View, Pair<ThemeManager.AppThemeId, ThemeManager.AccentId>>()
    private val panelLayoutVisibility = android.view.ViewTreeObserver.OnGlobalLayoutListener { keepPanelFocusVisible() }
    private val panelFocusVisibility = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, target ->
        if (target != null && target.id != View.NO_ID && isViewInPanel(target, getCurrentPanelView())) {
            lastPanelFocusId[currentPanel] = target.id
        }
        keepPanelFocusVisible()
    }
    private var suppressParentalSwitchListener = false
    private var suppressLockAdultSwitchListener = false

    /** Async status/release notes can grow after focus was restored; keep the control on screen. */
    private fun keepPanelFocusVisible() {
        if (!::binding.isInitialized) return
        val panel = getCurrentPanelView()
        val focused = currentFocus ?: return
        if (!panel.isShown || !panel.hasFocus() || focused.width <= 0 || focused.height <= 0) return
        val inset = (4 * resources.displayMetrics.density).toInt()
        focused.requestRectangleOnScreen(android.graphics.Rect(-inset, -inset,
            focused.width + inset, focused.height + inset), true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("advancedPlayer", binding.advancedPlayer.visibility == View.VISIBLE)
        outState.putString("setupSection", setupSection)
        outState.putString(EXTRA_OPEN_PANEL, currentPanel.name)
    }

    override fun onDestroy() {
        binding.root.viewTreeObserver.removeOnGlobalLayoutListener(panelLayoutVisibility)
        binding.root.viewTreeObserver.removeOnGlobalFocusChangeListener(panelFocusVisibility)
        super.onDestroy()
    }


    private enum class SettingsPanel {
        SERVER, PLAYER, PARENTAL, INTERFACE, UPDATE, ABOUT
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnAppearanceStyle.setOnClickListener {
            startActivity(com.mo.moplayer.ui.appearance.AppearanceActivity.intent(this))
        }
        binding.btnLivingSetup.setOnClickListener {
            startActivity(com.mo.moplayer.ui.setup.LivingSetupActivity.intent(this, firstSetup = false))
        }
        binding.root.viewTreeObserver.addOnGlobalLayoutListener(panelLayoutVisibility)
        binding.root.viewTreeObserver.addOnGlobalFocusChangeListener(panelFocusVisibility)

        setupSection = savedInstanceState?.getString("setupSection") ?: "background"
        setupCategories()
        setupServerPanel()
        setupPlayerPanel()
        setAdvancedPlayer(savedInstanceState?.getBoolean("advancedPlayer") == true)
        setupParentalPanel()
        setupInterfacePanel()
        setupUpdatePanel()
        setupAboutPanel()
        setupPinDialog()
        setupPanelRegistry()
        setupSettingsInteractionPolish()
        observeViewModel()

        // Server panel by default; a display change reopens the panel the viewer was on.
        val initialPanel = (savedInstanceState?.getString(EXTRA_OPEN_PANEL) ?: intent.getStringExtra(EXTRA_OPEN_PANEL))
            ?.let { name -> SettingsPanel.entries.firstOrNull { it.name == name } }
            ?: if (firstSetup) SettingsPanel.INTERFACE else SettingsPanel.SERVER
        showPanel(initialPanel, focusPanel = false)
        if (firstSetup) showSetupSection(focusControl = false)
        // The layout pass is the only deferred focus request on entry.
        binding.rvCategories.doOnNextLayout {
            if (!isFinishing && !isDestroyed && !binding.pinDialogOverlay.isShown) focusCurrentCategory()
        }
        binding.settingsRailHint.visibility = if (!firstSetup &&
            resources.configuration.screenHeightDp >= 480) View.VISIBLE else View.GONE
        binding.animatedBackground.pauseAnimation()
        if (com.mo.moplayer.util.DevicePerformance.allowAnimatedBackground(this)) {
            binding.root.postDelayed({ binding.animatedBackground.resumeAnimation() }, 240L)
        }
    }

    override fun getAnimatedBackground() = binding.animatedBackground

    private fun setupCategories() {
        val categories = if (firstSetup) listOf(
            SettingsCategory("background", getString(R.string.setup_background), R.drawable.ic_brightness_medium),
            SettingsCategory("accent", getString(R.string.setup_accent), R.drawable.ic_visibility),
            SettingsCategory("weather", getString(R.string.settings_weather_title), R.drawable.ic_weather_partly_cloudy),
            SettingsCategory("football", getString(R.string.settings_football_widget_title), R.drawable.ic_football),
            SettingsCategory("player", getString(R.string.settings_player), R.drawable.ic_play),
            SettingsCategory("parental", getString(R.string.settings_parental), R.drawable.ic_lock),
            SettingsCategory("finish", getString(R.string.setup_enter), R.drawable.ic_home)
        ) else listOf(
            SettingsCategory("server", getString(R.string.settings_server), R.drawable.ic_login_server),
            SettingsCategory("player", getString(R.string.settings_player), R.drawable.ic_play),
            SettingsCategory("parental", getString(R.string.settings_parental), R.drawable.ic_lock),
            SettingsCategory("interface", getString(R.string.settings_ui), R.drawable.ic_settings),
            SettingsCategory("update", getString(R.string.settings_update_center_title), R.drawable.ic_refresh),
            SettingsCategory("about", getString(R.string.settings_about), R.drawable.ic_info)
        )

        categoryAdapter = SettingsCategoryAdapter(
            onCategoryClick = { category ->
                if (firstSetup) {
                    setupSection = category.id
                    categoryAdapter.setSelectedCategory(setupSection)
                }
                when (category.id) {
                    "finish" -> closeSettingsFromRemote()
                    "background", "accent", "weather", "football" -> {
                        showPanel(SettingsPanel.INTERFACE, focusPanel = false)
                        showSetupSection(focusControl = true)
                    }
                    "server" -> showPanel(SettingsPanel.SERVER)
                    "player" -> showPanel(SettingsPanel.PLAYER)
                    "parental" -> showPanel(SettingsPanel.PARENTAL)
                    "interface" -> showPanel(SettingsPanel.INTERFACE)
                    "update" -> showPanel(SettingsPanel.UPDATE)
                    "about" -> showPanel(SettingsPanel.ABOUT)
                }
            }
        )
        categoryAdapter.submitList(categories)

        binding.rvCategories.apply {
            layoutManager = LinearLayoutManager(this@SettingsActivity)
            adapter = categoryAdapter
            itemAnimator = null
            overScrollMode = View.OVER_SCROLL_NEVER
            
            // TV optimization for remote control
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        if (firstSetup) {
            binding.settingsTitle.setText(R.string.setup_title)
            binding.tvVersion.visibility = View.GONE
            return
        }
        val crashSummary = CrashGuard.lastCrashSummary(this)
        val versionLabel = getString(R.string.settings_version_compact, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        binding.tvVersion.text = if (crashSummary.isNullOrBlank()) {
            versionLabel
        } else {
            versionLabel + "\n\n" + getString(R.string.crash_guard_last_crash_short, crashSummary)
        }

        // TV-accessible: version opens the Weather Lab because it was previously hidden behind long-press.
        binding.tvVersion.setOnClickListener {
            showWeatherDebugDialog()
        }
        binding.tvVersion.setOnLongClickListener {
            showWeatherDebugDialog()
            true
        }
    }

    private fun showSetupSection(focusControl: Boolean) {
        val controls = when (setupSection) {
            "accent" -> listOf(binding.accentStrip, binding.optionInterfaceSize, binding.optionLanguage, binding.optionClockFormat, binding.optionLayoutStyle, binding.optionPosterSize)
            "weather" -> listOf(binding.optionWeatherEnabled, binding.optionWeatherEffectsQuality,
                binding.optionWeatherReduceMotion, binding.optionDetectedLocation)
            "football" -> listOf(binding.optionFootballWidget)
            else -> listOf(binding.optionBackground, binding.optionAnimationToggle, binding.btnChooseLocalImage,
                binding.tvCityWallpaperStatus)
        }
        val copy = when (setupSection) {
            "accent" -> R.string.setup_accent to R.string.settings_accent_color_desc
            "weather" -> R.string.settings_weather_title to R.string.settings_weather_description
            "football" -> R.string.settings_football_widget_title to R.string.settings_football_widget_desc
            else -> R.string.setup_background to R.string.setup_background_intro
        }
        binding.setupHeading.setText(copy.first)
        binding.setupIntro.setText(copy.second)
        val stepNumber = when (setupSection) {
            "accent" -> 2
            "weather" -> 3
            "football" -> 4
            else -> 1
        }
        binding.tvSetupStepBadge.text = getString(R.string.setup_step_format, stepNumber)
        val column = binding.setupHeading.parent as ViewGroup
        updateSetupVisibility(
            container = column,
            targets = controls.toSet(),
            keepVisible = setOf(binding.setupPresetBanner, binding.setupHeading, binding.setupIntro)
        )
        binding.btnSetupRecommendedPreset.setOnClickListener {
            applyRecommendedLivingPreset()
        }
        binding.panelInterface.scrollTo(0, 0)
        applyPanelFocusMap(SettingsPanel.INTERFACE, binding.panelInterface)
        val first = if (setupSection == "accent") binding.colorChipBlue else controls.first()
        lastPanelFocusId[SettingsPanel.INTERFACE] = first.id
        if (focusControl) first.requestFocus()
    }

    private fun updateSetupVisibility(
        container: ViewGroup,
        targets: Set<View>,
        keepVisible: Set<View>
    ): Boolean {
        var anyVisible = false
        for (index in 0 until container.childCount) {
            val child = container.getChildAt(index)
            val childVisible = when {
                child in targets || child in keepVisible -> {
                    child.visibility = View.VISIBLE
                    true
                }
                child is ViewGroup -> {
                    val hasVisibleDescendant = updateSetupVisibility(child, targets, keepVisible)
                    child.visibility = if (hasVisibleDescendant) View.VISIBLE else View.GONE
                    hasVisibleDescendant
                }
                else -> {
                    child.visibility = View.GONE
                    false
                }
            }
            if (childVisible) anyVisible = true
        }
        return anyVisible
    }

    private fun applyRecommendedLivingPreset() {
        lifecycleScope.launch {
            themeManager.setThemeAndAccent(ThemeManager.AppThemeId.LIQUID_BLUE, ThemeManager.AccentId.CYAN)
            val accentColor = themeManager.currentAccentColor.value
            backgroundManager.setTheme(BackgroundManager.THEME_CITY_WALLPAPER)
            backgroundManager.setAutoCityWallpaperEnabled(true)
            backgroundManager.setParticleColor(accentColor)
            val allowAnim = com.mo.moplayer.util.DevicePerformance.allowAnimatedBackground(this@SettingsActivity)
            tvUiPreferences.setAnimationsEnabled(allowAnim)
            backgroundManager.setAnimationEnabled(allowAnim)
            weatherService.setWeatherEnabled(true)
            weatherService.setWeatherEffectsQuality(WeatherService.EFFECT_QUALITY_AUTO)
            binding.tvBackgroundValue.text = backgroundManager.getThemeName(BackgroundManager.THEME_CITY_WALLPAPER)
            binding.switchAnimationEnabled.isChecked = allowAnim
            binding.switchWeatherEnabled.isChecked = true
            setCityWallpaperSwitch(true)
            launch { backgroundManager.refreshCityWallpaper(force = false) }
            applyThemeToViews(accentColor)
            Toast.makeText(this@SettingsActivity, getString(R.string.setup_preset_applied), Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupPanelRegistry() {
        panelRoots[SettingsPanel.SERVER] = binding.panelServer
        panelRoots[SettingsPanel.PLAYER] = binding.panelPlayer
        panelRoots[SettingsPanel.PARENTAL] = binding.panelParental
        panelRoots[SettingsPanel.INTERFACE] = binding.panelInterface
        panelRoots[SettingsPanel.UPDATE] = binding.panelUpdate
        panelRoots[SettingsPanel.ABOUT] = binding.panelAbout
    }

    private fun setupServerPanel() {
        sourceStatusAdapter = SourceStatusAdapter(
            onSwitchSource = { item ->
                viewModel.switchSource(item.id)
                Toast.makeText(this, getString(R.string.source_switching, item.name), Toast.LENGTH_SHORT).show()
            },
            onRemoveSource = { item ->
                showDeleteSourceDialog(item)
            }
        )

        binding.rvServers.apply {
            layoutManager = LinearLayoutManager(this@SettingsActivity)
            adapter = sourceStatusAdapter
            isNestedScrollingEnabled = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        // Logout button
        binding.btnLogout.setOnClickListener {
            viewModel.logout()
            val intent = Intent(this, LoginActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            startActivity(intent)
            finish()
        }
        
        // Refresh server button
        binding.btnRefreshServer.setOnClickListener {
            if (serverRefreshInFlight) return@setOnClickListener
            refreshServerSilently()
        }
        
        // Delete server button
        binding.btnDeleteServer.setOnClickListener {
            showDeleteServerDialog()
        }
        
        // Add new server button
        binding.btnAddServer.setOnClickListener {
            val intent = Intent(this, LoginActivity::class.java)
            intent.putExtra("add_new_server", true)
            startActivity(intent)
        }
        
        // Load current server info from ViewModel observer
    }

    private fun showDeleteSourceDialog(item: SourceStatusItem) {
        AlertDialog.Builder(this, R.style.AlertDialogTheme)
            .setTitle(getString(R.string.source_remove_title, item.name))
            .setMessage(R.string.source_remove_message)
            .setPositiveButton(R.string.source_remove) { dialog, _ ->
                dialog.dismiss()
                viewModel.removeSource(item.id)
                Toast.makeText(this, getString(R.string.source_removed), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel) { dialog, _ ->
                dialog.dismiss()
            }
            .show()
    }
    
    private fun showDeleteServerDialog() {
        AlertDialog.Builder(this, R.style.AlertDialogTheme)
            .setTitle(R.string.settings_server_delete_confirm)
            .setMessage(R.string.settings_server_delete_message)
            .setPositiveButton(R.string.settings_server_delete) { dialog, _ ->
                dialog.dismiss()
                viewModel.logout()
                val intent = Intent(this, LoginActivity::class.java)
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                startActivity(intent)
                finish()
            }
            .setNegativeButton(R.string.cancel) { dialog, _ ->
                dialog.dismiss()
            }
            .show()
    }

    private fun setAdvancedPlayer(expanded: Boolean) {
        binding.advancedPlayer.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.toggleAdvancedPlayer.setText(if (expanded) R.string.player_advanced_hide else R.string.player_advanced_show)
        binding.toggleAdvancedPlayer.isSelected = expanded
    }

    private fun setupPlayerPanel() {
        binding.toggleAdvancedPlayer.setOnClickListener {
            setAdvancedPlayer(binding.advancedPlayer.visibility != View.VISIBLE)
            applyPanelFocusMap(SettingsPanel.PLAYER, binding.panelPlayer)
        }

        // Player selection
        binding.optionPlayerSelection?.setOnClickListener {
            showPlayerSelectionDialog()
        }
        
        binding.optionExternalPlayer.setOnClickListener {
            showExternalPlayerInfo()
        }
        
        // Buffer size selection
        binding.optionBufferSize?.setOnClickListener {
            showBufferSizeDialog()
        }
        
        // Playback profile selection
        binding.optionPlaybackProfile.setOnClickListener {
            showPlaybackProfileDialog()
        }

        binding.optionHardwareAccel.setOnClickListener {
            binding.switchHardwareAccel.toggle()
        }
        binding.switchHardwareAccel.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                playerPreferences.setHardwareAcceleration(isChecked)
            }
        }
        
        // Live preview toggle
        binding.optionLivePreview.setOnClickListener {
            binding.switchLivePreview.toggle()
        }
        binding.switchLivePreview.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                playerPreferences.setLivePreviewEnabled(isChecked)
            }
        }
        
        // PIP mode toggle
        binding.optionPipMode.setOnClickListener {
            binding.switchPipMode.toggle()
        }
        binding.switchPipMode.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                playerPreferences.setPipModeEnabled(isChecked)
            }
        }
        
        // Load current player settings
        lifecycleScope.launch {
            playerPreferences.playerType.collect { type ->
                binding.tvPlayerValue?.text = playerPreferences.getPlayerName(type)
            }
        }
        
        lifecycleScope.launch {
            playerPreferences.bufferSize.collect { size ->
                binding.tvBufferValue?.text = playerPreferences.getBufferSizeName(size)
            }
        }
        
        lifecycleScope.launch {
            playerPreferences.playbackProfile.collect { profile ->
                binding.tvPlaybackProfileValue.text = getPlaybackProfileLabel(profile)
            }
        }

        lifecycleScope.launch {
            playerPreferences.hardwareAcceleration.collect { enabled ->
                binding.switchHardwareAccel.isChecked = enabled
            }
        }

        lifecycleScope.launch {
            playerPreferences.livePreviewEnabled.collect { enabled ->
                binding.switchLivePreview.isChecked = enabled
            }
        }
        
        lifecycleScope.launch {
            playerPreferences.pipModeEnabled.collect { enabled ->
                binding.switchPipMode.isChecked = enabled
            }
        }
        
        // Show installed external players
        updateExternalPlayerInfo()
    }

    private fun showPlaybackProfileDialog() {
        val profiles = arrayOf(
            getString(R.string.playback_profile_balanced),
            getString(R.string.playback_profile_performance),
            getString(R.string.playback_profile_quality)
        )
        val values = arrayOf(
            PlayerPreferences.PLAYBACK_PROFILE_BALANCED,
            PlayerPreferences.PLAYBACK_PROFILE_PERFORMANCE,
            PlayerPreferences.PLAYBACK_PROFILE_QUALITY
        )
        
        lifecycleScope.launch {
            val currentValue = playerPreferences.playbackProfile.first()
            val currentIndex = values.indexOf(currentValue).coerceAtLeast(0)
            
            val dialog = AlertDialog.Builder(this@SettingsActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.settings_player_playback_profile)
                .setSingleChoiceItems(profiles, currentIndex) { d, which ->
                    lifecycleScope.launch {
                        playerPreferences.setPlaybackProfile(values[which])
                    }
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel) { d, _ -> d.dismiss() }
                .create()
            dialog.setOnShowListener { applyDialogListFocusStyle(dialog) }
            dialog.show()
        }
    }
    
    private fun getPlaybackProfileLabel(profile: Int): String {
        return when (profile) {
            PlayerPreferences.PLAYBACK_PROFILE_BALANCED -> getString(R.string.playback_profile_balanced)
            PlayerPreferences.PLAYBACK_PROFILE_PERFORMANCE -> getString(R.string.playback_profile_performance)
            PlayerPreferences.PLAYBACK_PROFILE_QUALITY -> getString(R.string.playback_profile_quality)
            else -> getString(R.string.playback_profile_balanced)
        }
    }
    
    private fun showPlayerSelectionDialog() {
        val playerOptions = listOf(
            Pair(playerPreferences.getPlayerName(PlayerPreferences.PLAYER_INTERNAL_VLC), PlayerPreferences.PLAYER_INTERNAL_VLC),
            Pair(playerPreferences.getPlayerName(PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER), PlayerPreferences.PLAYER_INTERNAL_EXOPLAYER),
            Pair(playerPreferences.getPlayerName(PlayerPreferences.PLAYER_MX_PLAYER), PlayerPreferences.PLAYER_MX_PLAYER),
            Pair(playerPreferences.getPlayerName(PlayerPreferences.PLAYER_VLC_EXTERNAL), PlayerPreferences.PLAYER_VLC_EXTERNAL),
            Pair(playerPreferences.getPlayerName(PlayerPreferences.PLAYER_JUST_PLAYER), PlayerPreferences.PLAYER_JUST_PLAYER),
            Pair(playerPreferences.getPlayerName(PlayerPreferences.PLAYER_SYSTEM_DEFAULT), PlayerPreferences.PLAYER_SYSTEM_DEFAULT)
        )
        val displayNames = playerOptions.map { it.first }.toTypedArray()

        lifecycleScope.launch {
            val currentType = playerPreferences.playerType.first()
            val currentIndex = playerOptions.indexOfFirst { it.second == currentType }.coerceAtLeast(0)

            val dialog = AlertDialog.Builder(this@SettingsActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.settings_player_selection)
                .setSingleChoiceItems(displayNames, currentIndex) { d, which ->
                    lifecycleScope.launch {
                        playerPreferences.setPlayerType(playerOptions[which].second)
                    }
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel) { d, _ -> d.dismiss() }
                .create()
            dialog.setOnShowListener { applyDialogListFocusStyle(dialog) }
            dialog.show()
        }
    }
    
    private fun showBufferSizeDialog() {
        val values = arrayOf(
            PlayerPreferences.BUFFER_LOW,
            PlayerPreferences.BUFFER_MEDIUM,
            PlayerPreferences.BUFFER_HIGH,
            PlayerPreferences.BUFFER_VERY_HIGH,
            PlayerPreferences.BUFFER_4K,
            PlayerPreferences.BUFFER_8K,
            PlayerPreferences.BUFFER_ULTRA
        )
        val sizes = values.map { playerPreferences.getBufferSizeName(it) }.toTypedArray()
        
        lifecycleScope.launch {
            val currentSize = playerPreferences.bufferSize.first()
            val currentIndex = values.indexOf(currentSize).coerceAtLeast(0)
            
            val dialog = AlertDialog.Builder(this@SettingsActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.settings_player_buffer)
                .setSingleChoiceItems(sizes, currentIndex) { d, which ->
                    lifecycleScope.launch {
                        playerPreferences.setBufferSize(values[which])
                    }
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel) { d, _ -> d.dismiss() }
                .create()
            dialog.setOnShowListener { applyDialogListFocusStyle(dialog) }
            dialog.show()
        }
    }
    
    /** Apply visible focus style to AlertDialog list (Player, Buffer size, etc.) for TV */
    private fun applyDialogListFocusStyle(dialog: AlertDialog) {
        dialog.listView?.let { listView ->
            ContextCompat.getDrawable(this, R.drawable.selector_dialog_list_item)?.let {
                listView.selector = it
            }
            listView.setDrawSelectorOnTop(true)
            listView.setPadding(20, 16, 20, 16)
        }
    }

    private fun showExternalPlayerInfo() {
        val installed = playerPreferences.getInstalledPlayers()
        if (installed.isEmpty()) {
            Toast.makeText(this, getString(R.string.settings_no_external_players), Toast.LENGTH_SHORT).show()
        } else {
            val names = installed.joinToString(", ") { it.name }
            Toast.makeText(this, getString(R.string.settings_installed_players_format, names), Toast.LENGTH_LONG).show()
        }
    }
    
    private fun updateExternalPlayerInfo() {
        val installed = playerPreferences.getInstalledPlayers()
        binding.tvExternalPlayerValue.text = if (installed.isEmpty()) {
            getString(R.string.settings_none_installed)
        } else {
            installed.joinToString(", ") { it.name }
        }
    }

    private fun setupParentalPanel() {
        binding.optionParentalEnabled.setOnClickListener {
            binding.switchParentalEnabled.toggle()
        }

        binding.switchParentalEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (suppressParentalSwitchListener) return@setOnCheckedChangeListener
            if (isChecked) {
                showPinDialog(PinAction.ENABLE)
            } else {
                showPinDialog(PinAction.DISABLE)
            }
        }

        binding.optionSetPin.setOnClickListener {
            showPinDialog(PinAction.CHANGE)
        }

        binding.optionLockAdult.setOnClickListener {
            binding.switchLockAdult.toggle()
        }

        binding.switchLockAdult.setOnCheckedChangeListener { _, isChecked ->
            if (suppressLockAdultSwitchListener) return@setOnCheckedChangeListener
            lifecycleScope.launch {
                parentalLockManager.setAdultContentLocked(isChecked)
            }
        }

        // Load initial states
        lifecycleScope.launch {
            setParentalSwitchChecked(parentalLockManager.isParentalEnabled.first())
            setLockAdultSwitchChecked(parentalLockManager.isAdultContentLocked.first())
            refreshParentalBlockedSummary()
        }
    }

    private fun setParentalSwitchChecked(checked: Boolean) {
        suppressParentalSwitchListener = true
        binding.switchParentalEnabled.isChecked = checked
        suppressParentalSwitchListener = false
    }

    private fun setLockAdultSwitchChecked(checked: Boolean) {
        suppressLockAdultSwitchListener = true
        binding.switchLockAdult.isChecked = checked
        suppressLockAdultSwitchListener = false
    }

    private fun refreshParentalBlockedSummary() {
        lifecycleScope.launch {
            val serverId = viewModel.activeServer.value?.id
            val count = parentalLockManager.blockedContentCount(serverId)
            binding.tvParentalBlockedSummary.text = getString(R.string.parental_blocked_count, count)
        }
    }

    private fun setupInterfacePanel() {
        binding.optionBackground.setOnClickListener {
            showBackgroundThemeDialog()
        }

        // Load current theme
        lifecycleScope.launch {
            val currentTheme = backgroundManager.currentTheme.first()
            binding.tvBackgroundValue.text = backgroundManager.getThemeName(currentTheme)
        }

        // Animation toggle
        lifecycleScope.launch {
            backgroundManager.animationEnabled.collect { enabled ->
                binding.switchAnimationEnabled.isChecked = enabled
            }
        }
        
        binding.optionAnimationToggle.setOnClickListener {
            binding.switchAnimationEnabled.toggle()
        }

        // TV remote support: allow LEFT/RIGHT to toggle quickly
        binding.optionAnimationToggle.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_UP) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    binding.switchAnimationEnabled.toggle()
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (binding.switchAnimationEnabled.isChecked) {
                        binding.switchAnimationEnabled.isChecked = false
                        true
                    } else false
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!binding.switchAnimationEnabled.isChecked) {
                        binding.switchAnimationEnabled.isChecked = true
                        true
                    } else false
                }
                else -> false
            }
        }
        
        binding.switchAnimationEnabled.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                val allowed = isChecked && com.mo.moplayer.util.DevicePerformance.allowAnimatedBackground(this@SettingsActivity)
                tvUiPreferences.setAnimationsEnabled(allowed)
                backgroundManager.setAnimationEnabled(allowed)
                binding.animatedBackground.setAnimationEnabled(allowed)
                if (!allowed && isChecked) {
                    binding.switchAnimationEnabled.isChecked = false
                    Toast.makeText(this@SettingsActivity, getString(R.string.settings_animations_reduced_auto), Toast.LENGTH_SHORT).show()
                }
            }
        }

        lifecycleScope.launch {
            tvUiPreferences.clockFormat.collect { format ->
                binding.tvClockFormatValue.text = clockFormatLabel(format)
            }
        }

        binding.optionClockFormat.setOnClickListener {
            showClockFormatDialog()
        }

        lifecycleScope.launch {
            tvUiPreferences.screensaverMinutes.collect { minutes ->
                binding.tvScreensaverValue.text = screensaverLabel(minutes)
            }
        }

        binding.optionScreensaver.setOnClickListener {
            showScreensaverDialog()
        }

        lifecycleScope.launch {
            tvUiPreferences.posterSize.collect { size ->
                binding.tvPosterSizeValue.text = posterSizeLabel(size)
            }
        }

        lifecycleScope.launch {
            tvUiPreferences.layoutStyle.collect { style ->
                binding.tvLayoutStyleValue.text = getString(
                    if (style == com.mo.moplayer.util.TvUiPreferences.LayoutStyle.ROWS) R.string.layout_style_rows else R.string.layout_style_grid
                )
            }
        }

        lifecycleScope.launch {
            tvUiPreferences.backgroundBehavior.collect { behavior ->
                binding.tvBackgroundBehaviorValue.text = when (behavior) {
                    com.mo.moplayer.util.TvUiPreferences.BackgroundBehavior.STATIC ->
                        getString(R.string.settings_background_behavior_static)
                    com.mo.moplayer.util.TvUiPreferences.BackgroundBehavior.FOLLOW_PREVIEW ->
                        getString(R.string.settings_background_behavior_follow_preview)
                }
            }
        }

        binding.optionPosterSize.setOnClickListener {
            showPosterSizeDialog()
        }

        binding.optionLayoutStyle.setOnClickListener {
            showLayoutStyleDialog()
        }

        binding.optionBackgroundBehavior.setOnClickListener {
            showBackgroundBehaviorDialog()
        }

        // Setup color chip click handlers
        setupColorChips()

        // Setup custom image input
        setupCustomImageInput()
        setupAutoCityWallpaperControls()
        
        // Setup language selection
        setupLanguageSelection()
        
        // Setup football widget settings
        setupFootballWidgetSettings()
        // Setup weather settings
        setupWeatherSettings()
    }

    /**
     * True while code, not the viewer, sets the city wallpaper switch. Turning the setting on
     * also selects the City Wallpaper theme, so a stored "on" mirrored into the switch must not
     * run that again: it replaced a backdrop chosen later (for example "Living sky" in setup)
     * every time Settings opened.
     */
    private var syncingCityWallpaperSwitch = false

    private fun setCityWallpaperSwitch(checked: Boolean) {
        syncingCityWallpaperSwitch = true
        binding.switchAutoCityWallpaper.isChecked = checked
        syncingCityWallpaperSwitch = false
    }

    private fun setupAutoCityWallpaperControls() {
        lifecycleScope.launch {
            backgroundManager.autoCityWallpaperEnabled.collect { enabled ->
                setCityWallpaperSwitch(enabled)
            }
        }

        lifecycleScope.launch {
            backgroundManager.cityWallpaperState.collect { state ->
                binding.tvCityWallpaperStatus.text = when {
                    state == null -> getString(R.string.settings_city_wallpaper_status_idle)
                    state.status == "ready" && !state.cityName.isBlank() ->
                        getString(R.string.settings_city_wallpaper_status_ready, state.cityName, state.source)
                    state.status == "disabled" ->
                        getString(R.string.settings_city_wallpaper_status_disabled)
                    else -> getString(R.string.settings_city_wallpaper_status_fallback)
                }
            }
        }

        binding.optionAutoCityWallpaper.setOnClickListener {
            binding.switchAutoCityWallpaper.toggle()
        }
        val useCityWallpaperClick = View.OnClickListener {
            lifecycleScope.launch {
                backgroundManager.setAutoCityWallpaperEnabled(true)
                backgroundManager.setTheme(BackgroundManager.THEME_CITY_WALLPAPER)
                setCityWallpaperSwitch(true)
                binding.tvBackgroundValue.text = backgroundManager.getThemeName(BackgroundManager.THEME_CITY_WALLPAPER)
                binding.tvCityWallpaperStatus.setText(R.string.settings_weather_status_updating)
                val result = backgroundManager.refreshCityWallpaper(force = true)
                if (result.isSuccess) {
                    binding.animatedBackground.reloadCityWallpaperIfAvailable()
                }
                binding.tvCityWallpaperStatus.text = result.fold(
                    onSuccess = { state -> getString(R.string.settings_city_wallpaper_status_ready, state.cityName, state.source) },
                    onFailure = { error -> getString(R.string.settings_update_failed, error.message ?: "") }
                )
            }
        }
        binding.btnUseCityWallpaper.setOnClickListener(useCityWallpaperClick)

        binding.switchAutoCityWallpaper.setOnCheckedChangeListener { _, isChecked ->
            if (syncingCityWallpaperSwitch) return@setOnCheckedChangeListener
            lifecycleScope.launch {
                backgroundManager.setAutoCityWallpaperEnabled(isChecked)
                if (isChecked) {
                    backgroundManager.refreshCityWallpaper(force = false)
                } else {
                    backgroundManager.clearCityWallpaper()
                }
            }
        }
    }

    private fun setupFootballWidgetSettings() {
        lifecycleScope.launch {
            val enabled = footballService.footballWidgetEnabled.first()
            binding.switchFootballWidgetEnabled.isChecked = enabled
        }
        binding.optionFootballWidget.setOnClickListener {
            binding.switchFootballWidgetEnabled.toggle()
        }
        binding.switchFootballWidgetEnabled.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                footballService.setFootballWidgetEnabled(isChecked)
            }
        }
    }
    
    private fun setupWeatherSettings() {
        // Weather effects quality spinner (index 0 = Auto adaptive)
        val qualityOptions = listOf(
            getString(R.string.settings_weather_effects_auto),
            getString(R.string.settings_weather_effects_off),
            getString(R.string.settings_weather_effects_low),
            getString(R.string.settings_weather_effects_medium),
            getString(R.string.settings_weather_effects_high)
        )
        val qualityValues = intArrayOf(
            WeatherService.EFFECT_QUALITY_AUTO,
            WeatherService.EFFECT_QUALITY_OFF,
            WeatherService.EFFECT_QUALITY_LOW,
            WeatherService.EFFECT_QUALITY_MEDIUM,
            WeatherService.EFFECT_QUALITY_HIGH
        )
        val qualityAdapter = ArrayAdapter(
            this,
            R.layout.item_spinner_compact,
            qualityOptions
        )
        qualityAdapter.setDropDownViewResource(R.layout.item_spinner_dropdown_premium)
        binding.spinnerWeatherEffectsQuality.adapter = qualityAdapter
        var weatherQualityReady = false

        // Load current weather settings
        lifecycleScope.launch {
            val enabled = weatherService.weatherEnabled.first()
            binding.switchWeatherEnabled.isChecked = enabled

            val quality = weatherService.weatherEffectsQuality.first()
            val selectedIndex = qualityValues.indexOf(quality).let { if (it >= 0) it else 0 }
            binding.spinnerWeatherEffectsQuality.setSelection(selectedIndex, false)
            binding.spinnerWeatherEffectsQuality.post { weatherQualityReady = true }

            val reduceMotion = weatherService.weatherReduceMotion.first()
            binding.switchWeatherReduceMotion.isChecked = reduceMotion

            val disableLightning = weatherService.weatherDisableLightning.first()
            binding.switchWeatherDisableLightning.isChecked = disableLightning

            updateDetectedLocation()
        }

        binding.spinnerWeatherEffectsQuality.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (!weatherQualityReady) return
                val mappedQuality = qualityValues.getOrElse(position) { WeatherService.EFFECT_QUALITY_AUTO }
                lifecycleScope.launch {
                    weatherService.setWeatherEffectsQuality(mappedQuality)
                }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        // Weather enable/disable switch
        binding.switchWeatherEnabled.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                weatherService.setWeatherEnabled(isChecked)
                if (isChecked) {
                    Toast.makeText(this@SettingsActivity, getString(R.string.settings_weather_enabled), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@SettingsActivity, getString(R.string.settings_weather_disabled), Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.optionWeatherEnabled.setOnClickListener {
            binding.switchWeatherEnabled.toggle()
        }

        binding.optionWeatherLab.setOnClickListener {
            showWeatherDebugDialog()
        }

        binding.optionWeatherEffectsQuality.setOnClickListener {
            binding.spinnerWeatherEffectsQuality.performClick()
        }

        // Reduce motion switch
        binding.switchWeatherReduceMotion.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                weatherService.setWeatherReduceMotion(isChecked)
            }
        }
        binding.optionWeatherReduceMotion.setOnClickListener {
            binding.switchWeatherReduceMotion.toggle()
        }

        // Disable lightning switch
        binding.switchWeatherDisableLightning.setOnCheckedChangeListener { _, isChecked ->
            lifecycleScope.launch {
                weatherService.setWeatherDisableLightning(isChecked)
            }
        }
        binding.optionWeatherDisableLightning.setOnClickListener {
            binding.switchWeatherDisableLightning.toggle()
        }

        binding.optionDetectedLocation.setOnClickListener {
            com.mo.moplayer.ui.weather.CitySearchDialogHelper.show(
                context = this,
                scope = lifecycleScope,
                locationService = locationService,
                weatherService = weatherService,
                backgroundManager = backgroundManager
            ) { updatedLocation ->
                renderLocationLabel(updatedLocation)
                if (updatedLocation != null) {
                    binding.tvWeatherStatus.visibility = View.VISIBLE
                    binding.tvWeatherStatus.text = getString(R.string.settings_weather_status_success)
                    binding.tvWeatherStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.htc_accent_green))
                }
            }
        }

        // Refresh location button
        binding.btnRefreshWeatherLocation.setOnClickListener {
            refreshWeatherAndLocation()
        }
    }

    private fun showBackgroundThemeDialog() {
        val themes = backgroundManager.getAvailableThemes()
        lifecycleScope.launch {
            val currentTheme = backgroundManager.currentTheme.first()
            val currentIndex = themes.indexOfFirst { it.first == currentTheme }.coerceAtLeast(0)
            val labels = themes.map { it.second }.toTypedArray()

            val dialog = AlertDialog.Builder(this@SettingsActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.settings_ui_background)
                .setSingleChoiceItems(labels, currentIndex) { d, which ->
                    lifecycleScope.launch {
                        val selected = themes[which]
                        if (selected.first == BackgroundManager.THEME_CUSTOM_IMAGE && !backgroundManager.hasCustomImage()) {
                            openImagePickerWithFallback()
                            return@launch
                        }
                        backgroundManager.setTheme(selected.first)
                        binding.tvBackgroundValue.text = selected.second
                        if (selected.first == BackgroundManager.THEME_CITY_WALLPAPER) {
                            backgroundManager.setAutoCityWallpaperEnabled(true)
                            setCityWallpaperSwitch(true)
                            backgroundManager.refreshCityWallpaper(force = true)
                        }
                    }
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel) { d, _ -> d.dismiss() }
                .create()
            dialog.setOnShowListener { applyDialogListFocusStyle(dialog) }
            dialog.show()
        }
    }

    private fun showWeatherDebugDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_weather_debug, null)

        val switchEnabled = dialogView.findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switchWeatherDebugEnabled)
        val spinnerCategory = dialogView.findViewById<Spinner>(R.id.spinnerWeatherCategory)
        val switchIsDay = dialogView.findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switchWeatherDebugIsDay)

        val tvTempLabel = dialogView.findViewById<TextView>(R.id.tvTempLabel)
        val seekTemp = dialogView.findViewById<SeekBar>(R.id.seekTemp)

        val tvWindLabel = dialogView.findViewById<TextView>(R.id.tvWindLabel)
        val seekWind = dialogView.findViewById<SeekBar>(R.id.seekWind)

        val tvWindDirLabel = dialogView.findViewById<TextView>(R.id.tvWindDirLabel)
        val seekWindDir = dialogView.findViewById<SeekBar>(R.id.seekWindDir)

        val tvHumidityLabel = dialogView.findViewById<TextView>(R.id.tvHumidityLabel)
        val seekHumidity = dialogView.findViewById<SeekBar>(R.id.seekHumidity)

        val tvCloudLabel = dialogView.findViewById<TextView>(R.id.tvCloudLabel)
        val seekCloud = dialogView.findViewById<SeekBar>(R.id.seekCloud)

        val tvPrecipLabel = dialogView.findViewById<TextView>(R.id.tvPrecipLabel)
        val seekPrecip = dialogView.findViewById<SeekBar>(R.id.seekPrecip)
        val btnReset = dialogView.findViewById<android.widget.Button>(R.id.btnWeatherDebugReset)
        val btnCancel = dialogView.findViewById<android.widget.Button>(R.id.btnWeatherDebugCancel)
        val btnApply = dialogView.findViewById<android.widget.Button>(R.id.btnWeatherDebugApply)

        val categories = WeatherService.WeatherCategory.entries.map { it.name }
        spinnerCategory.adapter = ArrayAdapter(this, R.layout.item_spinner_compact, categories).apply {
            setDropDownViewResource(R.layout.item_spinner_dropdown_premium)
        }

        fun updateLabels() {
            val tempC = seekTemp.progress - 40
            tvTempLabel.text = "${getString(R.string.weather_debug_temp)}: ${tempC}°"

            tvWindLabel.text = "${getString(R.string.weather_debug_wind)}: ${seekWind.progress}"
            tvWindDirLabel.text = "${getString(R.string.weather_debug_wind_dir)}: ${seekWindDir.progress}"
            tvHumidityLabel.text = "${getString(R.string.weather_debug_humidity)}: ${seekHumidity.progress}"
            tvCloudLabel.text = "${getString(R.string.weather_debug_cloud)}: ${seekCloud.progress}"
            tvPrecipLabel.text = "${getString(R.string.weather_debug_precip)}: ${seekPrecip.progress / 10.0}"
        }

        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = updateLabels()
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }
        seekTemp.setOnSeekBarChangeListener(listener)
        seekWind.setOnSeekBarChangeListener(listener)
        seekWindDir.setOnSeekBarChangeListener(listener)
        seekHumidity.setOnSeekBarChangeListener(listener)
        seekCloud.setOnSeekBarChangeListener(listener)
        seekPrecip.setOnSeekBarChangeListener(listener)
        mapWeatherDebugFocus(
            switchEnabled,
            spinnerCategory,
            switchIsDay,
            seekTemp,
            seekWind,
            seekWindDir,
            seekHumidity,
            seekCloud,
            seekPrecip,
            btnReset,
            btnCancel,
            btnApply
        )

        // Prefill from current active weather (cached or debug), and current debug enable state.
        lifecycleScope.launch {
            val debugEnabled = weatherService.weatherDebugEnabled.first()
            switchEnabled.isChecked = debugEnabled

            val active = weatherService.cachedWeather.first()
            if (active != null) {
                val idx = categories.indexOf(weatherService.getWeatherCategory(active.conditionCode).name).coerceAtLeast(0)
                spinnerCategory.setSelection(idx)
                switchIsDay.isChecked = active.isDay

                seekTemp.progress = (active.temperature + 40).coerceIn(0, 80)
                seekWind.progress = active.windSpeed.toInt().coerceIn(0, 120)
                seekWindDir.progress = active.windDegree.coerceIn(0, 360)
                seekHumidity.progress = active.humidity.coerceIn(0, 100)
                seekCloud.progress = active.cloud.coerceIn(0, 100)
                seekPrecip.progress = (active.precipMm * 10).toInt().coerceIn(0, 50)
            }
            updateLabels()
        }

        fun applyWeatherDebug(dialog: AlertDialog) {
            lifecycleScope.launch {
                val enabled = switchEnabled.isChecked
                if (!enabled) {
                    weatherService.setWeatherDebugEnabled(false)
                    Toast.makeText(this@SettingsActivity, getString(R.string.weather_debug_disabled), Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    return@launch
                }

                val categoryName = spinnerCategory.selectedItem as String
                val category = runCatching { WeatherService.WeatherCategory.valueOf(categoryName) }
                    .getOrDefault(WeatherService.WeatherCategory.CLEAR)

                val tempC = seekTemp.progress - 40
                val windKph = seekWind.progress.toDouble()
                val windDegree = seekWindDir.progress
                val humidity = seekHumidity.progress
                val cloud = seekCloud.progress
                val precipMm = seekPrecip.progress / 10.0

                weatherService.applyWeatherDebugOverride(
                    WeatherService.WeatherDebugOverride(
                        category = category,
                        isDay = switchIsDay.isChecked,
                        temperature = tempC,
                        feelsLike = tempC,
                        humidity = humidity,
                        windSpeedKph = windKph,
                        windDegree = windDegree,
                        gustSpeedKph = (windKph * 1.4).coerceAtMost(160.0),
                        precipMm = precipMm,
                        cloud = cloud
                    )
                )

                Toast.makeText(this@SettingsActivity, getString(R.string.weather_debug_applied), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }

        fun resetWeatherDebug(dialog: AlertDialog) {
            lifecycleScope.launch {
                weatherService.clearWeatherDebugOverride()
                Toast.makeText(this@SettingsActivity, getString(R.string.weather_debug_reset_done), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }

        val dialog = AlertDialog.Builder(this, R.style.AlertDialogTheme)
            .setView(dialogView)
            .create()

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.78f).toInt(),
                android.view.WindowManager.LayoutParams.WRAP_CONTENT
            )
            btnApply.setOnClickListener { applyWeatherDebug(dialog) }
            btnReset.setOnClickListener { resetWeatherDebug(dialog) }
            btnCancel.setOnClickListener { dialog.dismiss() }
            switchEnabled.requestFocus()
        }

        dialog.show()
    }

    private fun mapWeatherDebugFocus(vararg views: View) {
        views.forEachIndexed { index, view ->
            view.isFocusable = true
            view.isFocusableInTouchMode = false
            view.nextFocusUpId = views.getOrNull(index - 1)?.id ?: view.id
            view.nextFocusDownId = views.getOrNull(index + 1)?.id ?: view.id
            view.setOnFocusChangeListener { focusedView, hasFocus ->
                focusedView.animate()
                    .scaleX(if (hasFocus) 1.015f else 1f)
                    .scaleY(if (hasFocus) 1.015f else 1f)
                    .setDuration(120L)
                    .start()
            }
        }
    }
    
    private fun renderLocationLabel(location: com.mo.moplayer.data.location.IpLocationService.LocationData?) {
        if (location == null) {
            binding.tvDetectedLocation.text = getString(R.string.settings_location_unavailable)
            return
        }
        val displayName = location.getDisplayName()
        binding.tvDetectedLocation.text = if (location.isManual) {
            getString(R.string.settings_weather_location_mode_manual, displayName)
        } else {
            getString(R.string.settings_weather_location_mode_auto, displayName)
        }
    }

    private fun updateDetectedLocation() {
        lifecycleScope.launch {
            try {
                val location = locationService.getCachedLocation()
                if (location != null) {
                    renderLocationLabel(location)
                } else {
                    binding.tvDetectedLocation.text = getString(R.string.settings_detecting_location)
                    // Try to fetch location
                    val result = locationService.fetchLocation()
                    result.onSuccess { loc ->
                        renderLocationLabel(loc)
                    }.onFailure {
                        binding.tvDetectedLocation.text = getString(R.string.settings_location_unavailable)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                binding.tvDetectedLocation.text = getString(R.string.settings_location_detect_error)
            }
        }
    }

    private fun refreshWeatherAndLocation() {
        lifecycleScope.launch {
            try {
                binding.tvWeatherStatus.visibility = View.VISIBLE
                binding.tvWeatherStatus.text = getString(R.string.settings_weather_status_updating)
                binding.tvWeatherStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, com.mo.moplayer.R.color.htc_text_tertiary))

                // Force refresh location
                val locationResult = locationService.fetchLocation(forceRefresh = true)
                locationResult.onSuccess { location ->
                    renderLocationLabel(location)

                    // Force refresh weather
                    val weatherResult = weatherService.fetchWeather(forceRefresh = true)
                    weatherResult.onSuccess {
                        backgroundManager.refreshCityWallpaper(force = true)
                        binding.tvWeatherStatus.text = getString(R.string.settings_weather_status_success)
                        binding.tvWeatherStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, com.mo.moplayer.R.color.htc_accent_green))
                    }.onFailure { error ->
                        binding.tvWeatherStatus.text = getString(R.string.settings_weather_status_failed, error.message ?: "")
                        binding.tvWeatherStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.holo_red_light))
                    }
                }.onFailure { error ->
                    binding.tvWeatherStatus.text = getString(R.string.settings_location_status_failed, error.message ?: "")
                    binding.tvWeatherStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.holo_red_light))
                }
            } catch (e: Exception) {
                e.printStackTrace()
                binding.tvWeatherStatus.text = getString(R.string.settings_update_failed, e.message ?: "")
                binding.tvWeatherStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, android.R.color.holo_red_light))
            }
        }
    }
    
    private fun setupLanguageSelection() {
        binding.tvLanguageValue.text = languageLabel(DisplayScale.language(this))
        binding.optionLanguage.setOnClickListener { showLanguageDialog() }

        binding.tvInterfaceSizeValue.text = interfaceSizeLabel(DisplayScale.interfaceSize(this))
        binding.optionInterfaceSize.setOnClickListener { showInterfaceSizeDialog() }
    }

    private fun languageLabel(code: String): String = when (code) {
        DisplayScale.LANGUAGE_ARABIC -> getString(R.string.language_arabic)
        DisplayScale.LANGUAGE_ENGLISH -> getString(R.string.language_english)
        else -> getString(R.string.language_system)
    }

    private fun interfaceSizeLabel(size: DisplayScale.InterfaceSize): String = when (size) {
        DisplayScale.InterfaceSize.COMPACT -> getString(R.string.settings_interface_size_compact)
        DisplayScale.InterfaceSize.STANDARD -> getString(R.string.settings_interface_size_standard)
        DisplayScale.InterfaceSize.LARGE -> getString(R.string.settings_interface_size_large)
    }

    private fun showLanguageDialog() {
        val codes = arrayOf(DisplayScale.LANGUAGE_SYSTEM, DisplayScale.LANGUAGE_ENGLISH, DisplayScale.LANGUAGE_ARABIC)
        val labels = codes.map { languageLabel(it) }.toTypedArray()
        val currentIndex = codes.indexOf(DisplayScale.language(this)).coerceAtLeast(0)

        val dialog = android.app.AlertDialog.Builder(this, R.style.AlertDialogTheme)
            .setTitle(R.string.settings_language)
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                dialog.dismiss()
                if (which != currentIndex) {
                    DisplayScale.setLanguage(this, codes[which])
                    restartForDisplayChange()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        applyDialogListFocusStyle(dialog)
    }

    private fun showInterfaceSizeDialog() {
        val sizes = DisplayScale.InterfaceSize.entries.toTypedArray()
        val labels = sizes.map { interfaceSizeLabel(it) }.toTypedArray()
        val currentIndex = sizes.indexOf(DisplayScale.interfaceSize(this)).coerceAtLeast(0)

        val dialog = android.app.AlertDialog.Builder(this, R.style.AlertDialogTheme)
            .setTitle(R.string.settings_interface_size)
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                dialog.dismiss()
                if (which != currentIndex) {
                    DisplayScale.setInterfaceSize(this, sizes[which])
                    restartForDisplayChange()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        applyDialogListFocusStyle(dialog)
    }

    /**
     * Language and interface size are applied when each screen attaches its context, so the
     * whole back stack is rebuilt: Home first, then Settings on top, where the viewer was.
     */
    private fun restartForDisplayChange() {
        if (firstSetup) {
            recreate()
            return
        }
        val home = Intent(this, com.mo.moplayer.ui.home.HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val settings = Intent(this, SettingsActivity::class.java)
            .putExtra(EXTRA_OPEN_PANEL, SettingsPanel.INTERFACE.name)
        startActivities(arrayOf(home, settings))
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    private fun setupColorChips() {
        val colorChips = mapOf(
            binding.colorChipGreen to Pair(ThemeManager.AppThemeId.HTC_ORANGE, ThemeManager.AccentId.GREEN),
            binding.colorChipCyan to Pair(ThemeManager.AppThemeId.LIQUID_BLUE, ThemeManager.AccentId.CYAN),
            binding.colorChipPurple to Pair(ThemeManager.AppThemeId.LIQUID_BLUE, ThemeManager.AccentId.PURPLE),
            binding.colorChipOrange to Pair(ThemeManager.AppThemeId.HTC_ORANGE, ThemeManager.AccentId.ORANGE),
            binding.colorChipGold to Pair(ThemeManager.AppThemeId.HTC_ORANGE, ThemeManager.AccentId.GOLD),
            binding.colorChipPink to Pair(ThemeManager.AppThemeId.LIQUID_BLUE, ThemeManager.AccentId.PINK),
            binding.colorChipBlue to Pair(ThemeManager.AppThemeId.LIQUID_BLUE, ThemeManager.AccentId.BLUE),
            binding.colorChipWhite to Pair(ThemeManager.AppThemeId.LIQUID_BLUE, ThemeManager.AccentId.WHITE)
        )
        accentChipViews.clear()
        accentChipViews.putAll(colorChips)

        colorChips.forEach { (chip, selection) ->
            chip.isClickable = true
            chip.isFocusable = true
            chip.setOnFocusChangeListener { view, hasFocus ->
                updateAccentChipVisual(view, selection.second, hasFocus)
            }
            chip.setOnClickListener {
                applyThemeColor(selection.first, selection.second)
            }
        }
        FocusMapRegistry.mapHorizontalStrip(colorChips.keys.toList(), wrap = false, upTarget = binding.optionAnimationToggle, downTarget = binding.etCustomImageUrl)
        
        lifecycleScope.launch {
            themeManager.currentAccentId.collect { selectedAccent ->
                updateAllAccentChipVisuals(selectedAccent)
            }
        }
    }
    
    private fun applyThemeColor(themeId: ThemeManager.AppThemeId, accentId: ThemeManager.AccentId) {
        lifecycleScope.launch {
            themeManager.setThemeAndAccent(themeId, accentId)
            val accentColor = themeManager.currentAccentColor.value
             
            backgroundManager.setParticleColor(accentColor)
            val glowColor = Color.argb(40, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            backgroundManager.setGlowColor(glowColor)
             
             
            val themeName = getString(
                when (themeId) {
                    ThemeManager.AppThemeId.LIQUID_BLUE -> R.string.theme_ink_blue
                    ThemeManager.AppThemeId.HTC_ORANGE -> R.string.theme_cinematic_cyan
                }
            )
            Toast.makeText(
                this@SettingsActivity,
                getString(R.string.theme_applied_format, themeName),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val imagePickerLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri: android.net.Uri? ->
        uri?.let { 
            // Take persistable URI permission for long-term access
            try {
                contentResolver.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                handleSelectedImage(it)
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this, getString(R.string.settings_failed_access_image, e.message ?: ""), Toast.LENGTH_SHORT).show()
            }
        }
    }
    
    // Fallback picker using GetContent (works on more devices)
    private val imagePickerLauncherFallback = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri: android.net.Uri? ->
        uri?.let { handleSelectedImage(it) }
    }

    private fun handleSelectedImage(uri: android.net.Uri) {
        lifecycleScope.launch {
            try {
                Toast.makeText(this@SettingsActivity, getString(R.string.settings_image_loading), Toast.LENGTH_SHORT).show()
                
                val success = withContext(Dispatchers.IO) {
                    val input = contentResolver.openInputStream(uri) ?: return@withContext false
                    val file = java.io.File.createTempFile("wallpaper-picker-", ".image", cacheDir)
                    try {
                        input.use { stream -> file.outputStream().use { output -> stream.copyTo(output) } }
                        backgroundManager.setCustomImageFromPath(file.absolutePath)
                    } finally {
                        file.delete()
                    }
                }
                if (success) {
                    Toast.makeText(this@SettingsActivity, getString(R.string.settings_image_success), Toast.LENGTH_SHORT).show()
                    binding.tvBackgroundValue.text = getString(R.string.theme_custom_image)

                } else {
                    Toast.makeText(this@SettingsActivity, getString(R.string.settings_image_failed), Toast.LENGTH_SHORT).show()
                }
            } catch (e: SecurityException) {
                e.printStackTrace()
                Toast.makeText(this@SettingsActivity, getString(R.string.settings_permission_denied, e.message ?: ""), Toast.LENGTH_SHORT).show()
            } catch (e: java.io.FileNotFoundException) {
                e.printStackTrace()
                Toast.makeText(this@SettingsActivity, getString(R.string.settings_image_file_not_found), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this@SettingsActivity, getString(R.string.settings_error_loading_image, e.message ?: ""), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupCustomImageInput() {
        // Choose from device button
        binding.btnChooseLocalImage.setOnClickListener {
            openImagePickerWithFallback()
        }

        // Apply URL button
        binding.btnApplyImage.setOnClickListener {
            val imageUrl = binding.etCustomImageUrl.text.toString().trim()
            if (imageUrl.isEmpty()) {
                Toast.makeText(this, getString(R.string.settings_enter_image_url), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (!imageUrl.startsWith("http://") && !imageUrl.startsWith("https://")) {
                Toast.makeText(this, getString(R.string.settings_enter_valid_url), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            lifecycleScope.launch {
                Toast.makeText(this@SettingsActivity, getString(R.string.settings_image_loading), Toast.LENGTH_SHORT).show()
                val success = backgroundManager.setCustomImageFromUrl(imageUrl)
                if (success) {
                    Toast.makeText(this@SettingsActivity, getString(R.string.settings_image_success), Toast.LENGTH_SHORT).show()
                    binding.tvBackgroundValue.text = getString(R.string.theme_custom_image)
                } else {
                    Toast.makeText(this@SettingsActivity, getString(R.string.settings_image_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.btnClearImage.setOnClickListener {
            lifecycleScope.launch {
                backgroundManager.clearCustomImage()
                binding.etCustomImageUrl.text?.clear()
                binding.tvBackgroundValue.text = backgroundManager.getThemeName(BackgroundManager.THEME_SOLID)
                Toast.makeText(this@SettingsActivity, getString(R.string.settings_image_cleared), Toast.LENGTH_SHORT).show()
            }
        }
    }
    
    private fun openImagePickerWithFallback() {
        // Try OpenDocument first (best option - persistent URI)
        try {
            imagePickerLauncher.launch(arrayOf("image/*"))
        } catch (e: android.content.ActivityNotFoundException) {
            // Fallback to GetContent if OpenDocument is not supported
            try {
                imagePickerLauncherFallback.launch("image/*")
            } catch (e2: android.content.ActivityNotFoundException) {
                // Final fallback: use Intent directly
                try {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "image/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                    val chooser = Intent.createChooser(intent, getString(R.string.settings_select_image))
                    @Suppress("DEPRECATION")
                    startActivityForResult(chooser, REQUEST_CODE_IMAGE_PICKER)
                } catch (e3: android.content.ActivityNotFoundException) {
                    Toast.makeText(
                        this,
                        getString(R.string.settings_no_image_picker_app),
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e3: Exception) {
                    Toast.makeText(
                        this,
                        getString(R.string.settings_failed_open_image_picker, e3.message ?: ""),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e2: Exception) {
                Toast.makeText(
                    this,
                    getString(R.string.settings_failed_open_image_picker, e2.message ?: ""),
                    Toast.LENGTH_SHORT
                ).show()
            }
        } catch (e: Exception) {
            // Try fallback on any exception
            try {
                imagePickerLauncherFallback.launch("image/*")
            } catch (e2: Exception) {
                Toast.makeText(
                    this,
                    getString(R.string.settings_failed_open_image_picker, e2.message ?: ""),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    
    private fun setupUpdatePanel() {
        if (!BuildConfig.SIDELOAD_UPDATES) {
            binding.tvInstalledVersion.text = getString(R.string.settings_update_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
            binding.tvUpdateHeroStatus.text = getString(R.string.update_play_managed_title)
            binding.tvAppUpdateNotes.text = getString(R.string.update_play_managed_body)
            (binding.tvAvailableVersion.parent as? View)?.visibility = View.GONE
            (binding.tvUpdateSize.parent as? View)?.visibility = View.GONE
            binding.btnInstallAppUpdate.visibility = View.GONE
            binding.btnOpenAppDownload.visibility = View.GONE
            binding.btnCheckAppUpdate.text = getString(R.string.update_open_play_store)
            binding.btnCheckAppUpdate.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_external, 0, 0, 0)
            binding.btnCheckAppUpdate.setOnClickListener {
                if (!com.mo.moplayer.util.openPlayStore(this)) Toast.makeText(this, R.string.update_play_store_unavailable, Toast.LENGTH_LONG).show()
            }
            return
        }
        binding.tvInstalledVersion.text = getString(
            R.string.settings_update_version_value,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        binding.btnCheckAppUpdate.setOnClickListener {
            checkLatestAppUpdate(manual = true)
        }
        binding.btnInstallAppUpdate.setOnClickListener {
            val info = updateInfo
            if (info == null) {
                checkLatestAppUpdate(manual = true)
            } else {
                startSettingsUpdateDownload(info)
            }
        }
        binding.btnOpenAppDownload.setOnClickListener {
            updateRepository.openDownloadInBrowser(updateInfo ?: AppUpdateInfo())
        }
        renderUpdateCheckingState()
        checkLatestAppUpdate(manual = false)
    }

    private fun setupAboutPanel() {
        binding.tvAboutVersion.text = getString(
            R.string.settings_update_version_value,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        lifecycleScope.launch {
            runCatching { appRemoteConfigService.fetchConfig() }
        }
        // WhatsApp button
        binding.btnWhatsApp?.setOnClickListener {
            openWhatsApp()
        }
        
        // Email button
        binding.btnEmail?.setOnClickListener {
            openEmail()
        }

        binding.btnWebsite?.setOnClickListener {
            openWebsite("https://moalfarras.de/apps/moplayer")
        }

        binding.btnPrivacyPolicy.setOnClickListener {
            val url = appRemoteConfigService.cachedConfig().privacyUrl
                .ifBlank { "https://moalfarras.de/privacy" }
            openWebsite(url)
        }
    }

    private fun checkLatestAppUpdate(manual: Boolean) {
        if (updateDownloadInFlight || updateCheckInFlight) return
        updateCheckInFlight = true
        renderUpdateCheckingState()
        lifecycleScope.launch {
            runCatching { updateRepository.fetchUpdateInfo(forceRefresh = manual) }
                .onSuccess { info ->
                    updateInfo = info
                    renderUpdateInfo(info)
                }
                .onFailure { error ->
                    updateInfo = null
                    renderUpdateError(error.message ?: getString(R.string.error_generic))
                }
            updateCheckInFlight = false
            binding.btnCheckAppUpdate.isEnabled = true
            binding.btnInstallAppUpdate.isEnabled = updateInfo?.newerThanPublished == false
        }
    }

    private fun renderUpdateCheckingState() {
        binding.tvUpdateHeroStatus.setText(R.string.settings_app_update_checking)
        binding.tvUpdateHeroStatus.setTextColor(ContextCompat.getColor(this, R.color.cinematic_cyan))
        binding.tvAvailableVersion.text = getString(R.string.settings_update_available_unknown)
        binding.tvUpdateSize.text = getString(R.string.settings_update_size_unknown)
        binding.tvAppUpdateNotes.setText(R.string.settings_app_update_desc)
        binding.updateProgressContainer.visibility = View.GONE
        binding.btnCheckAppUpdate.isEnabled = false
        binding.btnInstallAppUpdate.isEnabled = false
    }

    private fun renderUpdateInfo(info: AppUpdateInfo) {
        binding.tvAvailableVersion.text = getString(
            R.string.settings_update_version_value,
            info.latestVersionName,
            info.latestVersionCode
        )
        binding.tvUpdateSize.text = info.apkSizeBytes?.let {
            getString(R.string.settings_update_size_value, formatFileSize(it))
        } ?: getString(R.string.settings_update_size_unknown)
        binding.tvAppUpdateNotes.text = info.releaseNotes.ifBlank {
            getString(R.string.settings_app_update_desc)
        }
        if (info.updateAvailable) {
            binding.tvUpdateHeroStatus.text = getString(
                R.string.settings_update_ready,
                info.latestVersionName
            )
            binding.tvUpdateHeroStatus.setTextColor(ContextCompat.getColor(this, R.color.cinematic_cyan))
            binding.btnInstallAppUpdate.setText(R.string.settings_app_update_install)
            binding.btnInstallAppUpdate.isEnabled = true
        } else if (info.newerThanPublished) {
            binding.tvUpdateHeroStatus.text = getString(
                R.string.settings_update_ahead_of_published,
                info.latestVersionName
            )
            binding.tvUpdateHeroStatus.setTextColor(ContextCompat.getColor(this, R.color.htc_warning))
            binding.btnInstallAppUpdate.setText(R.string.settings_update_published_older)
            binding.btnInstallAppUpdate.isEnabled = false
        } else {
            binding.tvUpdateHeroStatus.text = getString(
                R.string.settings_app_update_current,
                info.latestVersionName
            )
            binding.tvUpdateHeroStatus.setTextColor(ContextCompat.getColor(this, R.color.htc_success))
            binding.btnInstallAppUpdate.setText(R.string.settings_app_update_reinstall)
            binding.btnInstallAppUpdate.isEnabled = true
        }
        binding.btnCheckAppUpdate.setText(R.string.settings_update_check_again)
    }

    private fun renderUpdateError(message: String) {
        binding.tvUpdateHeroStatus.text = getString(R.string.settings_update_check_failed, message)
        binding.tvUpdateHeroStatus.setTextColor(ContextCompat.getColor(this, R.color.htc_error))
        binding.tvAvailableVersion.setText(R.string.settings_update_available_unknown)
        binding.tvUpdateSize.setText(R.string.settings_update_size_unknown)
        binding.tvAppUpdateNotes.setText(R.string.settings_update_check_failed_hint)
        binding.btnCheckAppUpdate.setText(R.string.settings_update_try_again)
        if (updateInfo == null) {
            binding.btnInstallAppUpdate.isEnabled = false
        }
    }

    private fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return getString(R.string.settings_update_size_unknown)
        val megabytes = bytes / (1024.0 * 1024.0)
        return String.format(Locale.ROOT, "%.1f MB", megabytes)
    }

    private fun startSettingsUpdateDownload(info: AppUpdateInfo) {
        if (updateDownloadInFlight) return
        updateDownloadInFlight = true
        binding.btnCheckAppUpdate.isEnabled = false
        binding.btnInstallAppUpdate.isEnabled = false
        binding.btnOpenAppDownload.isEnabled = false
        binding.updateProgressContainer.visibility = View.VISIBLE
        binding.updateProgressBar.progress = 0
        binding.tvUpdateProgress.setText(R.string.update_downloading)
        binding.tvUpdateHeroStatus.setText(R.string.update_downloading)
        lifecycleScope.launch {
            val result = updateRepository.downloadAndOpenInstaller(info) { progress ->
                runOnUiThread {
                    binding.updateProgressBar.progress = progress
                    binding.tvUpdateProgress.text = getString(R.string.settings_app_update_progress, progress)
                    binding.tvUpdateHeroStatus.text = getString(R.string.settings_app_update_progress, progress)
                }
            }
            updateDownloadInFlight = false
            binding.btnCheckAppUpdate.isEnabled = true
            binding.btnInstallAppUpdate.isEnabled = true
            binding.btnOpenAppDownload.isEnabled = true
            when (result) {
                UpdateInstallResult.InstallerOpened -> {
                    binding.tvUpdateHeroStatus.setText(R.string.settings_app_update_installer_opened)
                    binding.tvUpdateProgress.setText(R.string.settings_app_update_installer_opened)
                }
                UpdateInstallResult.InstallPermissionRequired -> {
                    binding.tvUpdateHeroStatus.setText(R.string.update_permission_required)
                    binding.tvUpdateProgress.setText(R.string.update_permission_required)
                    Toast.makeText(this@SettingsActivity, R.string.update_permission_required, Toast.LENGTH_LONG).show()
                }
                is UpdateInstallResult.Failed -> {
                    val errorText = getString(R.string.update_failed, result.message)
                    binding.tvUpdateHeroStatus.text = errorText
                    binding.tvUpdateProgress.text = errorText
                    Toast.makeText(this@SettingsActivity, getString(R.string.update_failed, result.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    
    private fun openWhatsApp() {
        try {
            val phoneNumber = "004917623419358"
            val message = "Hello, I'm using MoPlayer IPTV app"
            val url = "https://wa.me/$phoneNumber?text=${Uri.encode(message)}"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.about_whatsapp_not_installed), Toast.LENGTH_SHORT).show()
        }
    }
    
    private fun openEmail() {
        try {
            val intent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:")
                putExtra(Intent.EXTRA_EMAIL, arrayOf("Mohammad.alfarras@gmail.com"))
                putExtra(Intent.EXTRA_SUBJECT, "MoPlayer IPTV - Feedback")
            }
            startActivity(Intent.createChooser(intent, getString(R.string.about_send_email)))
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.about_no_email_app), Toast.LENGTH_SHORT).show()
        }
    }

    private fun openWebsite(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, url, Toast.LENGTH_SHORT).show()
        }
    }

    private enum class PinAction {
        ENABLE, DISABLE, CHANGE
    }

    private var currentPinAction = PinAction.ENABLE

    private fun setupPinDialog() {
        binding.btnPinCancel.setOnClickListener {
            hidePinDialog()
            // Reset switch if cancelled
            lifecycleScope.launch {
                setParentalSwitchChecked(parentalLockManager.isParentalEnabled.first())
            }
        }

        binding.btnPinConfirm.setOnClickListener {
            val pin = binding.etPin.text.toString()
            handlePinInput(pin)
        }
    }

    private fun showPinDialog(action: PinAction) {
        currentPinAction = action
        binding.etPin.text?.clear()

        binding.tvPinTitle.text = when (action) {
            PinAction.ENABLE -> getString(R.string.parental_set_new_pin)
            PinAction.DISABLE -> getString(R.string.parental_enter_current_pin)
            PinAction.CHANGE -> getString(R.string.parental_enter_new_pin)
        }

        binding.pinDialogOverlay.visibility = View.VISIBLE
        binding.pinDialogOverlay.post { binding.etPin.requestFocus() }
    }

    private fun hidePinDialog() {
        binding.pinDialogOverlay.visibility = View.GONE
    }

    private fun handlePinInput(pin: String) {
        if (pin.length != 4) {
            Toast.makeText(this, getString(R.string.parental_pin_invalid), Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            when (currentPinAction) {
                PinAction.ENABLE, PinAction.CHANGE -> {
                    val success = parentalLockManager.setPin(pin)
                    if (success) {
                        Toast.makeText(this@SettingsActivity, getString(R.string.parental_pin_set_success), Toast.LENGTH_SHORT).show()
                        hidePinDialog()
                    } else {
                        Toast.makeText(this@SettingsActivity, getString(R.string.parental_pin_set_failed), Toast.LENGTH_SHORT).show()
                    }
                }
                PinAction.DISABLE -> {
                    val verified = parentalLockManager.verifyPin(pin)
                    if (verified) {
                        parentalLockManager.setParentalEnabled(false)
                        Toast.makeText(this@SettingsActivity, getString(R.string.parental_lock_disabled), Toast.LENGTH_SHORT).show()
                        hidePinDialog()
                    } else {
                        Toast.makeText(this@SettingsActivity, getString(R.string.parental_pin_incorrect), Toast.LENGTH_SHORT).show()
                        setParentalSwitchChecked(true)
                    }
                }
            }
        }
    }

    private fun showPanel(panel: SettingsPanel, focusPanel: Boolean = true) {
        val switchStartMs = System.currentTimeMillis()

        // A highlight is not a selection. Commit only from click, OK or an explicit
        // move into the pane. Never detach the visible pane just to enter it again.
        currentPanel = panel
        val panelView = getCurrentPanelView()
        panelRoots.forEach { (key, root) ->
            root.visibility = if (key == panel) View.VISIBLE else View.GONE
        }

        // Update category selection
        val categoryId = when (panel) {
            SettingsPanel.SERVER -> "server"
            SettingsPanel.PLAYER -> "player"
            SettingsPanel.PARENTAL -> "parental"
            SettingsPanel.INTERFACE -> "interface"
            SettingsPanel.UPDATE -> "update"
            SettingsPanel.ABOUT -> "about"
        }
        categoryAdapter.setSelectedCategory(if (firstSetup) setupSection else categoryId)
        // Explicit links depend on logical XML order, not the first layout frame.
        applyPanelFocusMap(panel, panelView)
        
        if (focusPanel) restorePanelFocus(panel, panelView)
        Log.d("SettingsPanelPerf", "panel=$panel switchDurationMs=${System.currentTimeMillis() - switchStartMs}")
    }

    private fun enterHighlightedCategory() {
        val rail = binding.rvCategories
        val row = rail.findFocus()?.let(rail::findContainingItemView)
        val position = row?.let(rail::getChildAdapterPosition) ?: RecyclerView.NO_POSITION
        val category = categoryAdapter.currentList.getOrNull(position)
        if (row != null && category != null && category.id != "finish") {
            row.performClick()
        } else {
            restorePanelFocus(currentPanel, getCurrentPanelView())
        }
    }

    // RecyclerView can temporarily detach the next row while scrolling on a short screen.
    // Cancel an older target as soon as the user requests another row or enters a pane.
    private var railTarget = RecyclerView.NO_POSITION
    private fun focusRailRow(position: Int) {
        val rail = binding.rvCategories
        railTarget = position
        val row = rail.findViewHolderForAdapterPosition(position)?.itemView
        if (row?.requestFocus() == true) {
            railTarget = RecyclerView.NO_POSITION
            return
        }
        rail.doOnNextLayout {
            if (railTarget == position && rail.isShown && !binding.pinDialogOverlay.isShown) {
                railTarget = RecyclerView.NO_POSITION
                rail.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
            }
        }
        rail.scrollToPosition(position)
    }

    private fun moveOnRail(delta: Int): Boolean {
        val rail = binding.rvCategories
        if (binding.tvVersion.hasFocus()) {
            if (delta < 0 && categoryAdapter.itemCount > 0) focusRailRow(categoryAdapter.itemCount - 1)
            return true
        }
        if (!rail.hasFocus()) return false
        val row = rail.findFocus()?.let(rail::findContainingItemView)
        val position = railTarget.takeIf { it >= 0 } ?: row?.let(rail::getChildAdapterPosition) ?: 0
        val next = position + delta
        if (next in 0 until categoryAdapter.itemCount) {
            focusRailRow(next)
        } else if (next >= categoryAdapter.itemCount && binding.tvVersion.isShown) {
            railTarget = RecyclerView.NO_POSITION
            binding.tvVersion.requestFocus()
        }
        return true
    }

    private fun focusCurrentCategory() {
        val targetPosition = if (firstSetup) categoryAdapter.currentList.indexOfFirst { it.id == setupSection }.coerceAtLeast(0) else when (currentPanel) {
            SettingsPanel.SERVER -> 0
            SettingsPanel.PLAYER -> 1
            SettingsPanel.PARENTAL -> 2
            SettingsPanel.INTERFACE -> 3
            SettingsPanel.UPDATE -> 4
            SettingsPanel.ABOUT -> 5
        }
        focusRailRow(targetPosition)
    }

    private fun restorePanelFocus(panel: SettingsPanel, panelView: View) {
        railTarget = RecyclerView.NO_POSITION
        // Try to restore last focused view in this panel
        val savedFocusId = lastPanelFocusId[panel]
        if (savedFocusId != null && savedFocusId != View.NO_ID) {
            val savedView = panelView.findViewById<View>(savedFocusId)
            if (savedView != null && savedView.isFocusable && savedView.isEnabled && savedView.isShown && savedView.requestFocus()) return
        }
        
        // Otherwise, focus on first element in panel
        val firstFocusable = getPanelPreferredFirstFocusable(panel)
        firstFocusable?.requestFocus()
    }

    private fun applyPanelFocusMap(panel: SettingsPanel, panelView: View) {
        if (getPanelPreferredFirstFocusable(panel) == null) return
        val focusables = collectVisibleFocusableViews(panelView)
            .filter { it.id != View.NO_ID }
            .distinctBy { it.id }

        if (focusables.isEmpty()) return

        val rtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
        FocusMapRegistry.mapVerticalChain(focusables)
        focusables.forEach { view ->
            view.nextFocusLeftId = if (rtl) view.id else binding.rvCategories.id
            view.nextFocusRightId = if (rtl) binding.rvCategories.id else view.id
        }
        if (panel == SettingsPanel.SERVER) {
            val serverTopButtons = listOf(binding.btnRefreshServer, binding.btnDeleteServer).filter { it.isShown }
            if (serverTopButtons.size == 2) {
                FocusMapRegistry.mapHorizontalStrip(
                    serverTopButtons,
                    wrap = false,
                    upTarget = binding.rvCategories,
                    downTarget = binding.btnAddServer
                )
                binding.btnAddServer.nextFocusUpId = binding.btnRefreshServer.id
            }
        } else if (panel == SettingsPanel.INTERFACE) {
            if (firstSetup) {
                focusables.first().nextFocusUpId = View.NO_ID
                focusables.last().nextFocusDownId = View.NO_ID
                if (setupSection == "accent") {
                    val chips = listOf(
                        binding.colorChipGreen,
                        binding.colorChipCyan,
                        binding.colorChipPurple,
                        binding.colorChipOrange,
                        binding.colorChipGold,
                        binding.colorChipPink,
                        binding.colorChipBlue,
                        binding.colorChipWhite
                    )
                    binding.btnSetupRecommendedPreset.nextFocusUpId = View.NO_ID
                    binding.btnSetupRecommendedPreset.nextFocusDownId = binding.colorChipBlue.id
                    FocusMapRegistry.mapHorizontalStrip(
                        chips,
                        wrap = false,
                        upTarget = binding.btnSetupRecommendedPreset,
                        downTarget = binding.optionInterfaceSize
                    )
                    binding.optionInterfaceSize.nextFocusUpId = binding.colorChipBlue.id
                }
            } else {
                FocusMapRegistry.mapHorizontalStrip(
                    listOf(
                        binding.btnAppearanceStyle,
                        binding.btnLivingSetup
                    ),
                    wrap = false,
                    downTarget = binding.optionBackground
                )
                binding.optionBackground.nextFocusUpId = binding.btnAppearanceStyle.id

                // The vertical chain follows logical layout order; Arabic must still enter
                // the first color at the logical start of the strip, rather than the left edge.
                binding.optionPosterSize.nextFocusDownId = binding.optionLayoutStyle.id
                binding.optionLayoutStyle.nextFocusDownId = binding.colorChipGreen.id
                FocusMapRegistry.mapHorizontalStrip(
                    listOf(
                        binding.colorChipGreen,
                        binding.colorChipCyan,
                        binding.colorChipPurple,
                        binding.colorChipOrange,
                        binding.colorChipGold,
                        binding.colorChipPink,
                        binding.colorChipBlue,
                        binding.colorChipWhite
                    ),
                    wrap = false,
                    upTarget = binding.optionLayoutStyle,
                    downTarget = binding.etCustomImageUrl
                )
                FocusMapRegistry.mapHorizontalStrip(
                    listOf(
                        binding.etCustomImageUrl,
                        binding.btnApplyImage
                    ),
                    wrap = false,
                    upTarget = binding.colorChipGreen,
                    downTarget = binding.btnChooseLocalImage
                )
                FocusMapRegistry.mapHorizontalStrip(
                    listOf(
                        binding.btnChooseLocalImage,
                        binding.btnClearImage
                    ),
                    wrap = false,
                    upTarget = binding.etCustomImageUrl,
                    downTarget = binding.optionAutoCityWallpaper
                )
                binding.etCustomImageUrl.nextFocusDownId = binding.btnChooseLocalImage.id
                binding.btnApplyImage.nextFocusDownId = binding.btnChooseLocalImage.id
                binding.optionAutoCityWallpaper.nextFocusUpId = binding.btnChooseLocalImage.id
            }
        } else if (panel == SettingsPanel.UPDATE) {
            FocusMapRegistry.mapHorizontalStrip(
                listOf(
                    binding.btnCheckAppUpdate,
                    binding.btnInstallAppUpdate,
                    binding.btnOpenAppDownload
                ),
                wrap = false
            )
        } else if (panel == SettingsPanel.ABOUT) {
            val aboutButtons = listOfNotNull(
                binding.btnWhatsApp,
                binding.btnWebsite,
                binding.btnEmail
            )
            FocusMapRegistry.mapHorizontalStrip(
                aboutButtons,
                wrap = false,
                downTarget = binding.btnPrivacyPolicy
            )
            binding.btnPrivacyPolicy.nextFocusUpId = binding.btnWhatsApp?.id ?: View.NO_ID
        }

        // Horizontal strips keep their neighbors; their leading edge returns to the rail.
        focusables.forEach { view ->
            if (view.nextFocusLeftId == View.NO_ID) view.nextFocusLeftId = if (rtl) view.id else binding.rvCategories.id
            if (view.nextFocusRightId == View.NO_ID) view.nextFocusRightId = if (rtl) binding.rvCategories.id else view.id
        }
    }

    private fun getPanelPreferredFirstFocusable(panel: SettingsPanel): View? {
        val preferred = when (panel) {
            SettingsPanel.SERVER -> binding.btnRefreshServer
            SettingsPanel.PLAYER -> binding.optionPlaybackProfile
            SettingsPanel.PARENTAL -> binding.optionParentalEnabled
            SettingsPanel.INTERFACE -> binding.optionBackground
            SettingsPanel.UPDATE -> binding.btnCheckAppUpdate
            SettingsPanel.ABOUT -> binding.btnWhatsApp
        }
        if (preferred.isShown && preferred.isEnabled && preferred.isFocusable) return preferred
        return collectVisibleFocusableViews(getCurrentPanelView()).firstOrNull { it.isEnabled }
    }

    private fun collectVisibleFocusableViews(root: View): List<View> {
        val result = mutableListOf<View>()

        fun walk(node: View) {
            if (node.visibility != View.VISIBLE) return
            if (node.isFocusable && node.id != View.NO_ID && node !== root &&
                node !is android.widget.HorizontalScrollView && node !is RecyclerView) {
                result.add(node)
            }
            if (node is ViewGroup) {
                for (i in 0 until node.childCount) {
                    walk(node.getChildAt(i))
                }
            }
        }

        walk(root)
        return result
    }

    private fun observeViewModel() {
        viewModel.activeServer.observe(this) { server ->
            if (server == null) {
                binding.tvServerName.text = getString(R.string.source_no_active)
                binding.tvServerUrl.text = getString(R.string.source_add_to_start)
                binding.serverStatusChips.visibility = View.GONE
                binding.serverCounts.visibility = View.GONE
                binding.tvServerLastRefresh.visibility = View.GONE
                binding.tvServerExpiry.visibility = View.GONE
                binding.btnRefreshServer.visibility = View.GONE
                binding.btnDeleteServer.visibility = View.GONE
            } else {
                binding.tvServerName.text = com.mo.moplayer.data.util.ProviderSourceUrlParser.displayName(server.name, server.serverUrl)
                binding.tvServerUrl.text = maskEndpointForDisplay(server)
                binding.tvServerExpiry.text = buildActiveSourceMeta(server)
                binding.tvServerExpiry.visibility = if (binding.tvServerExpiry.text.isNullOrBlank()) View.GONE else View.VISIBLE
                binding.btnRefreshServer.visibility = View.VISIBLE
                binding.btnDeleteServer.visibility = View.VISIBLE
            }
        }
        viewModel.sourceStatusItems.observe(this) { items ->
            // The active source already has the full card above; list only the others so the
            // same server is never shown twice.
            val others = items.filterNot { it.isActive }
            sourceStatusAdapter.submitList(others)
            val hasOthers = others.isNotEmpty()
            binding.rvServers.visibility = if (hasOthers) View.VISIBLE else View.GONE
            binding.tvSavedServersTitle.visibility = if (hasOthers) View.VISIBLE else View.GONE
            binding.tvSavedServersDesc.visibility = if (hasOthers) View.VISIBLE else View.GONE
            renderActiveSourceStatus(items.firstOrNull { it.isActive })
        }
    }

    private fun renderActiveSourceStatus(item: SourceStatusItem?) {
        if (item == null) {
            binding.serverStatusChips.visibility = View.GONE
            binding.serverCounts.visibility = View.GONE
            binding.tvServerLastRefresh.visibility = View.GONE
            return
        }

        binding.serverStatusChips.visibility = View.VISIBLE
        binding.serverCounts.visibility = View.VISIBLE
        binding.tvServerType.text = item.type.uppercase(Locale.US)
        binding.tvServerStatus.text = buildSourceStatusLabel(item)
        binding.tvServerStatus.setTextColor(sourceStatusColor(item))
        val numbers = java.text.NumberFormat.getIntegerInstance(Locale.US)
        fun bindCount(tile: com.mo.moplayer.databinding.ItemLibraryStatBinding, label: Int, count: Int) {
            tile.countLabel.setText(label)
            tile.countValue.text = numbers.format(count)
        }
        bindCount(binding.countLive, R.string.search_channels, item.channels)
        bindCount(binding.countMovies, R.string.search_movies, item.movies)
        bindCount(binding.countSeries, R.string.search_series, item.series)
        bindCount(binding.countGroups, R.string.groups, item.categories)
        binding.tvServerLastRefresh.text = buildSourceLastRefresh(item)
        binding.tvServerLastRefresh.visibility = View.VISIBLE
    }

    private fun buildSourceStatusLabel(item: SourceStatusItem): String {
        val state = item.syncState?.lastStatus?.uppercase(Locale.US)
        return when (state) {
            "SUCCESS" -> getString(R.string.source_status_success)
            "RUNNING" -> getString(R.string.source_status_running)
            "ERROR" -> getString(R.string.source_status_error)
            else -> if (item.isActive) getString(R.string.source_active) else getString(R.string.source_status_idle)
        }
    }

    private fun sourceStatusColor(item: SourceStatusItem): Int {
        val status = item.syncState?.lastStatus?.uppercase(Locale.US)
        val color = when (status) {
            "SUCCESS" -> R.color.htc_accent_green
            "RUNNING" -> R.color.moplayer_orange
            "ERROR" -> R.color.htc_error
            else -> R.color.htc_text_secondary
        }
        return ContextCompat.getColor(this, color)
    }

    private fun buildSourceLastRefresh(item: SourceStatusItem): String {
        val lastSyncAt = item.syncState?.lastSyncAt ?: return getString(R.string.source_never_refreshed)
        val relative = DateUtils.getRelativeTimeSpanString(
            lastSyncAt,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE
        )
        return getString(R.string.source_last_refresh_format, relative)
    }

    private fun maskEndpointForDisplay(server: com.mo.moplayer.data.local.entity.ServerEntity): String {
        if (server.serverUrl.isBlank()) {
            return if (server.serverType.equals("m3u", ignoreCase = true)) {
                getString(R.string.source_local_playlist)
            } else {
                getString(R.string.source_no_endpoint)
            }
        }

        return runCatching {
            val uri = java.net.URI(server.serverUrl)
            val port = if (uri.port != -1) ":${uri.port}" else ""
            val host = uri.host.orEmpty().ifBlank {
                uri.authority.orEmpty()
                    .substringAfter("@")
                    .substringBefore("/")
                    .substringBefore("?")
            }
            if (host.isNotBlank()) "$host$port" else getString(R.string.source_no_endpoint)
        }.getOrDefault(
            server.serverUrl
                .substringBefore("?")
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore("/")
                .replace(Regex("(username|password|token)=([^&]+)", RegexOption.IGNORE_CASE), "\$1=masked")
        )
    }

    private fun buildActiveSourceMeta(server: com.mo.moplayer.data.local.entity.ServerEntity): String {
        val expiryText = server.expirationDate?.takeIf { it.isNotBlank() }?.let {
            getString(R.string.source_expiry_format, formatProviderDate(it))
        }
        val connectionText = when {
            server.activeConnections != null && server.maxConnections != null ->
                getString(R.string.source_connections_format, server.activeConnections, server.maxConnections)
            server.maxConnections != null ->
                getString(R.string.source_max_connections_format, server.maxConnections)
            else -> null
        }
        return listOfNotNull(expiryText, connectionText).joinToString("  -  ")
    }

    private fun formatProviderDate(raw: String): String {
        val trimmed = raw.trim()
        val epoch = trimmed.toLongOrNull()
        if (epoch != null && epoch > 1_000_000_000L) {
            val millis = if (epoch < 10_000_000_000L) epoch * 1000L else epoch
            return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))
        }
        return trimmed
    }

    private fun refreshServerSilently() {
        serverRefreshInFlight = true
        binding.btnRefreshServer.isEnabled = false
        binding.btnRefreshServer.text = getString(R.string.settings_server_refreshing)

        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    smartRefreshManager.forceRefresh()
                }
            }.onSuccess {
                viewModel.reloadServerInfo()
            }.onFailure { error ->
                Toast.makeText(
                    this@SettingsActivity,
                    getString(R.string.settings_update_failed, error.message ?: getString(R.string.error_generic)),
                    Toast.LENGTH_SHORT
                ).show()
            }

            binding.btnRefreshServer.text = getString(R.string.settings_server_refresh)
            binding.btnRefreshServer.isEnabled = true
            serverRefreshInFlight = false
        }
    }

    // Give the rail priority over ScrollView's spatial focus search, which can
    // cross columns before Activity.onKeyDown sees the remote event.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && !binding.pinDialogOverlay.isShown) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> if (moveOnRail(-1)) return true
                KeyEvent.KEYCODE_DPAD_DOWN -> if (moveOnRail(1)) return true
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (binding.rvCategories.hasFocus()) return handleHorizontalKey(event.keyCode)
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun handleTvKeyEvent(keyCode: Int, event: KeyEvent?): Boolean {
        if (event?.action != KeyEvent.ACTION_DOWN || binding.pinDialogOverlay.isShown) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (currentFocus == null) {
                    restorePanelFocus(currentPanel, getCurrentPanelView())
                    return true
                }
                val focused = currentFocus
                if (!binding.pinDialogOverlay.isShown && !binding.rvCategories.hasFocus() &&
                    focused !is android.widget.EditText && focused !is SeekBar && focused !is Spinner) {
                    val targetId = if (keyCode == KeyEvent.KEYCODE_DPAD_UP) focused?.nextFocusUpId else focused?.nextFocusDownId
                    val target = targetId?.takeIf { it != View.NO_ID }?.let { getCurrentPanelView().findViewById<View>(it) }
                    if (target != null && target.isShown && target.isEnabled && target.isFocusable) return target.requestFocus()
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                return handleHorizontalKey(keyCode)
            }
            KeyEvent.KEYCODE_MENU -> {
                // Toggle between categories and content
                if (binding.rvCategories.hasFocus()) {
                    restorePanelFocus(currentPanel, getCurrentPanelView())
                } else {
                    focusCurrentCategory()
                }
                return true
            }

        }
        return false
    }

    override fun handleBackNavigation() {
        if (binding.pinDialogOverlay.visibility == View.VISIBLE) {
            hidePinDialog()
            lifecycleScope.launch {
                setParentalSwitchChecked(parentalLockManager.isParentalEnabled.first())
            }
            return
        }
        if (!firstSetup && getCurrentPanelView().hasFocus()) {
            focusCurrentCategory()
            return
        }
        closeSettingsFromRemote()
    }

    private fun closeSettingsFromRemote() {
        if (firstSetup) {
            completePersonalization(this)
        }
        if (!isTaskRoot) {
            finish()
            return
        }
        val intent = Intent(this, com.mo.moplayer.ui.home.HomeActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
        finish()
    }
    
    private fun handleHorizontalKey(keyCode: Int): Boolean {
        if (binding.pinDialogOverlay.isShown) return false
        val rtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val towardPanel = keyCode == if (rtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        if (binding.rvCategories.hasFocus()) {
            if (towardPanel) enterHighlightedCategory()
            return true
        }
        val focused = currentFocus ?: return false
        val panel = getCurrentPanelView()
        // Let editable text and neighboring controls handle their own physical arrow keys.
        if (!isViewInPanel(focused, panel) || focused is android.widget.EditText) return false
        val direction = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) View.FOCUS_LEFT else View.FOCUS_RIGHT
        val next = focused.focusSearch(direction)
        if (next != null && next !== focused && next.isShown && isViewInPanel(next, panel)) return false
        if (!towardPanel) focusCurrentCategory()
        return true
    }
    
    private fun isViewInPanel(view: View?, panel: View): Boolean {
        if (view == null) return false
        var parent = view.parent
        while (parent != null) {
            if (parent == panel) return true
            parent = parent.parent
        }
        return false
    }
    
    private fun getCurrentPanelView(): View {
        return panelRoots[currentPanel] ?: binding.panelServer
    }

    private fun setupSettingsInteractionPolish() {
        makeSwitchRowsRemoteFriendly(binding.root)
        markPrimaryButtonsDynamic()
    }

    private fun makeSwitchRowsRemoteFriendly(root: View) {
        if (root is SwitchCompat) {
            root.isFocusable = false
            root.isFocusableInTouchMode = false
            root.isClickable = false
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) makeSwitchRowsRemoteFriendly(root.getChildAt(i))
        }
    }

    private fun markPrimaryButtonsDynamic() {
        listOf(
            binding.btnRefreshServer,
            binding.btnAddServer,
            binding.btnApplyImage,
            binding.btnChooseLocalImage,
            binding.btnRefreshWeatherLocation,
            binding.btnPinConfirm
        ).forEach { it.tag = "dynamic_button" }
        applyThemeToViews(themeManager.currentAccentColor.value)
    }

    override fun onAppearanceChanged(appearance: ClassicAppearance) {
        val color = themeManager.currentAccentColor.value
        if (::categoryAdapter.isInitialized) {
            categoryAdapter.updateTheme(color, appearance)
        }
        if (::sourceStatusAdapter.isInitialized) {
            sourceStatusAdapter.updateTheme(color, appearance)
        }
    }

    override fun applyThemeToViews(color: Int) {
        super.applyThemeToViews(color)
        val appearance = themeManager.appearance.value
        if (::categoryAdapter.isInitialized) {
            categoryAdapter.updateTheme(color, appearance)
        }
        if (::sourceStatusAdapter.isInitialized) {
            sourceStatusAdapter.updateTheme(color, appearance)
        }
        val tint = ColorStateList.valueOf(color)
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_checked), intArrayOf())
        val thumbTint = ColorStateList(states, intArrayOf(
            getColor(R.color.cinematic_text_secondary), color, getColor(R.color.cinematic_text_primary)
        ))
        val trackTint = ColorStateList(states, intArrayOf(
            withAlpha(Color.WHITE, 24), withAlpha(color, 90), withAlpha(Color.WHITE, 55)
        ))

        val density = resources.displayMetrics.density
        val brightAccent = ColorUtils.blendARGB(color, Color.WHITE, 0.35f)
        listOf(binding.tvServerType, binding.tvSetupStepBadge, binding.tvAboutVersion).forEach { badge ->
            val pL = badge.paddingLeft
            val pT = badge.paddingTop
            val pR = badge.paddingRight
            val pB = badge.paddingBottom
            badge.background = FocusStyleHelper.createBadgePill(
                accentColor = color,
                fillAlpha = 44,
                strokeAlpha = 140,
                cornerRadiusDp = 8f,
                density = density
            )
            badge.setPadding(pL, pT, pR, pB)
            badge.setTextColor(brightAccent)
        }

        listOf(
            binding.tvServerExpiry,
            binding.tvWeatherStatus
        ).forEach { it.setTextColor(brightAccent) }

        listOf(
            binding.switchAnimationEnabled,
            binding.switchAutoCityWallpaper,
            binding.switchFootballWidgetEnabled,
            binding.switchWeatherEnabled,
            binding.switchWeatherReduceMotion,
            binding.switchWeatherDisableLightning,
            binding.switchHardwareAccel,
            binding.switchLivePreview,
            binding.switchPipMode,
            binding.switchParentalEnabled,
            binding.switchLockAdult
        ).forEach { switch ->
            switch.thumbTintList = thumbTint
            switch.trackTintList = trackTint
        }

        binding.spinnerWeatherEffectsQuality.backgroundTintList = tint
        updateAllAccentChipVisuals(themeManager.currentAccentId.value)
    }

    private fun clockFormatLabel(format: com.mo.moplayer.util.TvUiPreferences.ClockFormat): String =
        getString(
            if (format == com.mo.moplayer.util.TvUiPreferences.ClockFormat.HOUR_12)
                R.string.settings_clock_format_12
            else
                R.string.settings_clock_format_24
        )

    private fun screensaverLabel(minutes: Int): String =
        if (minutes <= 0) getString(R.string.settings_screensaver_off)
        else resources.getQuantityString(R.plurals.settings_screensaver_after, minutes, minutes)

    private fun showScreensaverDialog() {
        val choices = com.mo.moplayer.util.TvUiPreferences.SCREENSAVER_CHOICES
        val labels = choices.map { screensaverLabel(it) }.toTypedArray()
        lifecycleScope.launch {
            val current = tvUiPreferences.screensaverMinutes.first()
            // Android TV lets the viewer pick MoPlayer's sky as the system screensaver too.
            val dreamSettings = android.content.Intent(android.provider.Settings.ACTION_DREAM_SETTINGS)
            val canPickSystem = dreamSettings.resolveActivity(packageManager) != null
            val dialog = AlertDialog.Builder(this@SettingsActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.settings_screensaver)
                .setSingleChoiceItems(labels, choices.indexOf(current).coerceAtLeast(0)) { d, which ->
                    lifecycleScope.launch { tvUiPreferences.setScreensaverMinutes(choices[which]) }
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel) { d, _ -> d.dismiss() }
                .apply {
                    if (canPickSystem) setNeutralButton(R.string.settings_screensaver_system) { d, _ ->
                        d.dismiss()
                        runCatching { startActivity(dreamSettings) }
                    }
                }
                .create()
            dialog.setOnShowListener { applyDialogListFocusStyle(dialog) }
            dialog.show()
        }
    }

    private fun showClockFormatDialog() {
        val formats = arrayOf(
            com.mo.moplayer.util.TvUiPreferences.ClockFormat.HOUR_24,
            com.mo.moplayer.util.TvUiPreferences.ClockFormat.HOUR_12
        )
        val labels = formats.map { clockFormatLabel(it) }.toTypedArray()
        lifecycleScope.launch {
            val current = tvUiPreferences.clockFormat.first()
            val currentIndex = formats.indexOf(current).coerceAtLeast(0)
            val dialog = AlertDialog.Builder(this@SettingsActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.settings_ui_clock_format)
                .setSingleChoiceItems(labels, currentIndex) { d, which ->
                    lifecycleScope.launch {
                        tvUiPreferences.setClockFormat(formats[which])
                    }
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel) { d, _ -> d.dismiss() }
                .create()
            dialog.setOnShowListener { applyDialogListFocusStyle(dialog) }
            dialog.show()
        }
    }

    private fun posterSizeLabel(size: com.mo.moplayer.util.TvUiPreferences.PosterSize): String =
        getString(
            when (size) {
                com.mo.moplayer.util.TvUiPreferences.PosterSize.SMALL -> R.string.poster_size_small
                com.mo.moplayer.util.TvUiPreferences.PosterSize.MEDIUM -> R.string.poster_size_medium
                com.mo.moplayer.util.TvUiPreferences.PosterSize.LARGE -> R.string.poster_size_large
            }
        )

    private fun showPosterSizeDialog() {
        val values = com.mo.moplayer.util.TvUiPreferences.PosterSize.entries.toTypedArray()
        val labels = values.map { posterSizeLabel(it) }.toTypedArray()
        lifecycleScope.launch {
            val current = tvUiPreferences.posterSize.first()
            val currentIndex = values.indexOf(current).coerceAtLeast(0)
            val dialog = AlertDialog.Builder(this@SettingsActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.settings_poster_size)
                .setSingleChoiceItems(labels, currentIndex) { d, which ->
                    lifecycleScope.launch {
                        tvUiPreferences.setPosterSize(values[which])
                    }
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel) { d, _ -> d.dismiss() }
                .create()
            dialog.setOnShowListener { applyDialogListFocusStyle(dialog) }
            dialog.show()
        }
    }

    private fun showLayoutStyleDialog() {
        val labels = arrayOf(getString(R.string.layout_style_rows), getString(R.string.layout_style_grid))
        val values = com.mo.moplayer.util.TvUiPreferences.LayoutStyle.entries.toTypedArray()
        lifecycleScope.launch {
            val current = tvUiPreferences.layoutStyle.first()
            val currentIndex = values.indexOf(current).coerceAtLeast(0)
            val dialog = AlertDialog.Builder(this@SettingsActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.settings_layout_style)
                .setSingleChoiceItems(labels, currentIndex) { d, which ->
                    lifecycleScope.launch {
                        tvUiPreferences.setLayoutStyle(values[which])
                    }
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel) { d, _ -> d.dismiss() }
                .create()
            dialog.setOnShowListener { applyDialogListFocusStyle(dialog) }
            dialog.show()
        }
    }

    private fun showBackgroundBehaviorDialog() {
        val labels = arrayOf(
            getString(R.string.settings_background_behavior_static),
            getString(R.string.settings_background_behavior_follow_preview)
        )
        val values = com.mo.moplayer.util.TvUiPreferences.BackgroundBehavior.entries.toTypedArray()
        lifecycleScope.launch {
            val current = tvUiPreferences.backgroundBehavior.first()
            val currentIndex = values.indexOf(current).coerceAtLeast(0)
            val dialog = AlertDialog.Builder(this@SettingsActivity, R.style.AlertDialogTheme)
                .setTitle(R.string.settings_background_behavior_title)
                .setSingleChoiceItems(labels, currentIndex) { d, which ->
                    lifecycleScope.launch {
                        tvUiPreferences.setBackgroundBehavior(values[which])
                    }
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel) { d, _ -> d.dismiss() }
                .create()
            dialog.setOnShowListener { applyDialogListFocusStyle(dialog) }
            dialog.show()
        }
    }

    private fun updateAllAccentChipVisuals(selectedAccent: ThemeManager.AccentId) {
        accentChipViews.forEach { (view, selection) ->
            updateAccentChipVisual(view, selection.second, view.hasFocus(), selection.second == selectedAccent)
        }
    }

    private fun updateAccentChipVisual(
        view: View,
        accentId: ThemeManager.AccentId,
        hasFocus: Boolean,
        isSelected: Boolean = accentId == themeManager.currentAccentId.value
    ) {
        val option = themeManager.getAccentOption(accentId) ?: return
        view.isSelected = isSelected
        view.background = createAccentChipDrawable(option.color, hasFocus, isSelected)
        view.scaleX = if (hasFocus || isSelected) 1.12f else 1f
        view.scaleY = if (hasFocus || isSelected) 1.12f else 1f
    }

    private fun createAccentChipDrawable(color: Int, hasFocus: Boolean, isSelected: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            val strokeWidth = when {
                hasFocus -> 4
                isSelected -> 3
                else -> 2
            }
            val strokeColor = when {
                hasFocus -> Color.WHITE
                isSelected -> themeManager.currentAccentColor.value
                else -> Color.argb(86, 255, 255, 255)
            }
            setStroke(strokeWidth, strokeColor)
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_IMAGE_PICKER && resultCode == android.app.Activity.RESULT_OK) {
            data?.data?.let { uri ->
                handleSelectedImage(uri)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.reloadServerInfo()
        lifecycleScope.launch {
            val currentTheme = backgroundManager.currentTheme.first()
            val cityWallpaperPath = if (currentTheme == BackgroundManager.THEME_CITY_WALLPAPER) {
                withContext(Dispatchers.IO) {
                    backgroundManager.getCityWallpaperFile().takeIf { it.exists() }?.absolutePath
                }
            } else {
                null
            }
            val animEnabled = backgroundManager.animationEnabled.first()
            if (cityWallpaperPath != null) {
                binding.animatedBackground.loadCustomImageFromFile(cityWallpaperPath, blurAmount = 0)
                binding.animatedBackground.pauseAnimation()
            } else if (animEnabled && com.mo.moplayer.util.DevicePerformance.allowAnimatedBackground(this@SettingsActivity)) {
                binding.animatedBackground.resumeAnimation()
            } else {
                binding.animatedBackground.pauseAnimation()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        binding.animatedBackground.pauseAnimation()
    }

    data class SettingsCategory(
        val id: String,
        val name: String,
        val iconRes: Int
    )
}
