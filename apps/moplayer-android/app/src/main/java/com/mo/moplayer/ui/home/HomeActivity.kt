package com.mo.moplayer.ui.home

import com.mo.moplayer.ui.common.design.ClassicControlStyle
import android.content.Intent
import android.os.Bundle
import com.mo.moplayer.ui.common.design.ClassicAppearance
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.mo.moplayer.R
import com.mo.moplayer.data.config.AppRemoteConfigService
import com.mo.moplayer.data.football.FootballService
import com.mo.moplayer.data.location.IpLocationService
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.data.repository.UnifiedContentType
import com.mo.moplayer.data.weather.WeatherService
import com.mo.moplayer.databinding.ActivityHomeBinding
import com.mo.moplayer.ui.common.BaseTvActivity
import com.mo.moplayer.ui.common.ContentMenuDetails
import com.mo.moplayer.ui.common.ContentMenuHelper
import com.mo.moplayer.ui.common.background.BackgroundVisualMode
import com.mo.moplayer.ui.common.design.TvCinematicTokens
import com.mo.moplayer.ui.favorites.FavoritesActivity
import com.mo.moplayer.ui.home.adapters.ContentRowAdapter
import com.mo.moplayer.ui.home.controllers.HomeAmbientController
import com.mo.moplayer.ui.home.controllers.HomeBillboardController
import com.mo.moplayer.ui.home.controllers.HomeChromeController
import com.mo.moplayer.ui.home.controllers.HomeFocusController
import com.mo.moplayer.ui.home.controllers.HomeSpotlightController
import com.mo.moplayer.ui.home.controllers.HomeStartupController
import com.mo.moplayer.ui.livetv.LiveTvActivity
import com.mo.moplayer.ui.movies.MovieDetailActivity
import com.mo.moplayer.ui.movies.MoviesActivity
import com.mo.moplayer.ui.player.PlayerActivity
import com.mo.moplayer.ui.search.SearchActivity
import com.mo.moplayer.ui.series.SeriesActivity
import com.mo.moplayer.ui.series.SeriesDetailActivity
import com.mo.moplayer.ui.settings.SettingsActivity
import com.mo.moplayer.util.CrashGuard
import com.mo.moplayer.util.DevicePerformance
import com.mo.moplayer.util.ParentalLockManager
import com.mo.moplayer.util.RecyclerViewOptimizer
import com.mo.moplayer.util.SmartRefreshManager
import com.mo.moplayer.util.TvNavigationManager
import com.mo.moplayer.util.TvUiPreferences
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class HomeActivity : BaseTvActivity() {

    override val screenId: String = "home"

    // Home picks its own focus target (first or last-focused card); the generic id-based restore
    // would land on a dock item or a header widget instead.
    override val restoreFocusOnResume: Boolean = false

    private lateinit var binding: ActivityHomeBinding
    private val viewModel: HomeViewModel by viewModels()

    @Inject lateinit var weatherService: WeatherService
    @Inject lateinit var locationService: IpLocationService
    @Inject lateinit var footballService: FootballService
    @Inject lateinit var repository: IptvRepository
    @Inject lateinit var smartRefreshManager: SmartRefreshManager
    @Inject lateinit var recyclerViewOptimizer: RecyclerViewOptimizer
    @Inject lateinit var tvUiPreferences: TvUiPreferences
    @Inject lateinit var appRemoteConfigService: AppRemoteConfigService
    @Inject lateinit var parentalLockManager: ParentalLockManager

    private lateinit var contentAdapter: ContentRowAdapter
    private lateinit var startupController: HomeStartupController
    private lateinit var chromeController: HomeChromeController
    private lateinit var ambientController: HomeAmbientController
    private lateinit var focusController: HomeFocusController
    private lateinit var spotlightController: HomeSpotlightController
    private lateinit var screensaverController: com.mo.moplayer.ui.home.controllers.HomeScreensaverController
    private lateinit var billboardController: HomeBillboardController
    private var homeMotionEnabled = false

    private var newContentObserverJob: Job? = null
    private var homeRowsEmpty = true
    private var homeRowsLoading = true
    private var activeSourceName: String? = null
    private var backgroundBehavior = TvUiPreferences.BackgroundBehavior.FOLLOW_PREVIEW

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initControllers()
        applyWindowInsets()
        setupRecyclerView()
        setupDockAndSpotlight()
        setupSenseLenses()
        setupSearchButton()
        setupSurpriseMe()
        focusController.setupFocusMap()
        startupController.prepareDeferredStartupState()
        ambientController.observeHomeCityWallpaper()
        startupController.applyRemoteConfig()
        observeViewModel()

        focusController.updateDockSelection(0)

        binding.root.post {
            TvNavigationManager.restoreFocusState(screenId, binding.root)
            focusController.ensureHomeFocus()
        }
        focusController.installFocusGuard()
        startupController.scheduleDeferredStartup()
    }

    private fun initControllers() {
        lateinit var chromeRef: HomeChromeController
        startupController = HomeStartupController(
            activity = this,
            binding = binding,
            appRemoteConfigService = appRemoteConfigService,
            smartRefreshManager = smartRefreshManager,
            isChromeInitialized = { chromeRef.isChromeInitialized() },
            shouldUseReducedStartupVisuals = ::shouldUseReducedStartupVisuals,
            onInitializeChrome = { chromeRef.initializeChrome() },
            onVisualEffectsUnlocked = ::onVisualEffectsUnlocked,
            onSilentRefreshStarted = { viewModel.refreshSubscriptionOnce() },
            onFocusMapDirty = { focusController.setupFocusMap() }
        )
        chromeController = HomeChromeController(
            activity = this,
            binding = binding,
            weatherService = weatherService,
            appearance = themeManager.appearance,
            animationsEnabled = tvUiPreferences.animationsEnabled,
            locationService = locationService,
            footballService = footballService,
            backgroundManager = backgroundManager,
            widgetConfig = startupController.widgetConfig,
            shouldUseReducedStartupVisuals = ::shouldUseReducedStartupVisuals,
            isVisualFxStarted = { startupController.visualFxStarted },
            onFocusMapDirty = { focusController.setupFocusMap() }
        )
        chromeRef = chromeController
        ambientController = HomeAmbientController(
            activity = this,
            binding = binding,
            backgroundManager = backgroundManager,
            themeManager = themeManager,
            shouldUseReducedStartupVisuals = ::shouldUseReducedStartupVisuals,
            isVisualFxStarted = { startupController.visualFxStarted },
            onWallpaperModeChanged = {
                if (startupController.visualFxStarted) {
                    refreshBackgroundProfile()
                }
            }
        )
        focusController = HomeFocusController(
            activity = this,
            binding = binding,
            themeManager = themeManager,
            isHomeRowsEmpty = { homeRowsEmpty },
            activeLensButton = ::activeLensButton,
            onDockAction = ::navigateTo
        )
        spotlightController = HomeSpotlightController(
            activity = this,
            binding = binding,
            repository = repository,
            themeManager = themeManager,
            shouldUseReducedStartupVisuals = ::shouldUseReducedStartupVisuals,
            onSpotlightClick = ::handleItemClick,
            onSpotlightLongPress = ::showContentContextMenu,
            onFocusMapDirty = { focusController.setupFocusMap() }
        )

        screensaverController = com.mo.moplayer.ui.home.controllers.HomeScreensaverController(
            activity = this,
            homeRoot = binding.root,
            tvUiPreferences = tvUiPreferences,
            weatherService = weatherService,
            chrome = chromeController,
            appearance = { themeManager.appearance.value },
            accentColor = { themeManager.currentAccentColor.value },
            candidates = {
                if (::contentAdapter.isInitialized) contentAdapter.currentList.flatMap { it.items } else emptyList()
            },
            isAllowed = { item ->
                val server = repository.getActiveServerSync()
                server == null || !parentalLockManager.isContentBlocked(server.id, parentalContentType(item), parentalContentId(item))
            },
            onOpen = ::openScreensaverTitle,
            onVisibilityChanged = { showing ->
                chromeController.setSkyRunning(!showing && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            }
        )
        screensaverController.setup()
        billboardController = HomeBillboardController(
            activity = this,
            layerA = binding.ivBillboardA,
            layerB = binding.ivBillboardB,
            scrim = binding.billboardScrim,
            animationsEnabled = { homeMotionEnabled },
            onActiveChanged = chromeController::setBillboardActive
        )
        spotlightController.onArtwork = billboardController::showItem
        billboardController.applyLook(themeManager.appearance.value)

        lifecycle.addObserver(startupController)
        lifecycle.addObserver(chromeController)
        lifecycle.addObserver(ambientController)
        lifecycle.addObserver(spotlightController)
        lifecycle.addObserver(billboardController)
    }

    private fun setupDockAndSpotlight() {
        focusController.setupDockNavigation()
        spotlightController.setup()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            binding.root.post { focusController.ensureHomeFocus() }
            focusController.scheduleInitialContentFocus()
        }
    }

    override fun getAnimatedBackground() = binding.animatedBackground

    override fun getWeatherOverlayView() = binding.weatherOverlay

    override fun onBackgroundProfileApplied() {
        if (::chromeController.isInitialized) chromeController.refreshSkyLayer()
    }

    override fun getBackgroundWallpaperView() = binding.ivHomeCityWallpaper

    override fun getBackgroundScrimView() = binding.homeWallpaperScrim

    override fun getBackgroundVisualMode(): BackgroundVisualMode =
        if (startupController.deferHeavyVisuals) BackgroundVisualMode.REDUCED_MOTION
        else if (ambientController.homeCityWallpaperSelected) BackgroundVisualMode.HOME_CITY_WALLPAPER
        else BackgroundVisualMode.WEATHER_REACTIVE

    override fun onAppearanceChanged(appearance: ClassicAppearance) {
        binding.ambientStageGlow.alpha = appearance.atmosphere
        spotlightController.updateAppearance(appearance)
        if (::billboardController.isInitialized) billboardController.applyLook(appearance)
        if (::contentAdapter.isInitialized) contentAdapter.updateAppearance()
        styleHomeControls(appearance, themeManager.currentAccentColor.value)
    }

    private fun styleHomeControls(look: ClassicAppearance, accent: Int) {
        applyDockSurface(look)
        focusController.updateDockColors(accent)
        val style = ClassicControlStyle(look, accent)
        listOf(binding.btnLensOverview, binding.btnLensForYou, binding.btnLensLiveSaved,
            binding.btnSearch, binding.btnSurprise).forEach { style.applyTo(it, pill = true) }
        binding.spotlightActionPill.apply {
            style.applyTo(this, pill = true)
            isSelected = true
            for (i in 0 until childCount) {
                style.foreground(getChildAt(i))
            }
        }
        // Keep clouds and wallpaper visible, with a continuous falloff under both header rows.
        val shade = androidx.core.graphics.ColorUtils.blendARGB(look.background, look.surface, 0.22f)
        fun veil(start: Int, end: Int) = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(androidx.core.graphics.ColorUtils.setAlphaComponent(shade, start),
                androidx.core.graphics.ColorUtils.setAlphaComponent(shade, end))
        )
        binding.topSignalBar.background = veil(98, 148)
        binding.topBar.background = veil(148, 218)
    }

    /** The dock follows the look: its own dark ground, corner scale and edge strength. */
    private fun applyDockSurface(look: ClassicAppearance) {
        val density = resources.displayMetrics.density
        val baseCorner = resources.getDimension(R.dimen.dock_corner_radius)
        val corner = (baseCorner * (look.panelCornerDp / 18f)).coerceIn(6f * density, baseCorner * 1.4f)
        val accent = themeManager.currentAccentColor.value
        val ground = androidx.core.graphics.ColorUtils.blendARGB(look.background, look.surface, 0.28f)
        val fill = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(
                androidx.core.graphics.ColorUtils.setAlphaComponent(look.background, 0xF0),
                androidx.core.graphics.ColorUtils.setAlphaComponent(ground, 0xEE),
                androidx.core.graphics.ColorUtils.setAlphaComponent(
                    androidx.core.graphics.ColorUtils.blendARGB(ground, accent, look.accentTintStrength), 0xF2)
            )
        ).apply {
            cornerRadius = corner
            setStroke(
                density.toInt().coerceAtLeast(1),
                androidx.core.graphics.ColorUtils.setAlphaComponent(
                    androidx.core.graphics.ColorUtils.blendARGB(android.graphics.Color.WHITE, accent, 0.4f),
                    (look.panelBorderAlpha * 170).toInt().coerceIn(20, 130)
                )
            )
        }
        val rim = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0x00FFFFFF, 0x34FFFFFF, 0x00FFFFFF)
        )
        binding.bottomDock.background = android.graphics.drawable.LayerDrawable(arrayOf(fill, rim)).apply {
            val inset = (28 * density).toInt()
            setLayerInset(1, inset, density.toInt(), inset, 0)
            setLayerHeight(1, density.toInt().coerceAtLeast(1))
            setLayerGravity(1, android.view.Gravity.TOP or android.view.Gravity.FILL_HORIZONTAL)
        }
    }

    override fun applyThemeToViews(color: Int) {
        super.applyThemeToViews(color)
        styleHomeControls(themeManager.appearance.value, color)
        if (::contentAdapter.isInitialized) {
            contentAdapter.updateThemeColor(color)
        }
        chromeController.updateAccentColor(color)
        if (::spotlightController.isInitialized) {
            spotlightController.applyAccentColor(color)
        }
    }

    private fun shouldUseReducedStartupVisuals(): Boolean {
        return DevicePerformance.isLow(this) || CrashGuard.shouldUseSafeMode(this)
    }

    private fun onVisualEffectsUnlocked() {
        refreshBackgroundProfile()
        if (binding.weatherOverlay.isShown) {
            binding.weatherOverlay.startAnimation()
        }
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainContentContainer) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun setupRecyclerView() {
        contentAdapter = ContentRowAdapter(
            onItemClick = { item -> handleItemClick(item) },
            onItemFocused = { item -> handleItemFocused(item) },
            onItemLongPress = { item -> showContentContextMenu(item) },
            onFavoriteShortcut = { item -> toggleItemFavorite(item) },
            themeManager = themeManager,
            tvUiPreferences = tvUiPreferences,
            recyclerViewOptimizer = recyclerViewOptimizer
        )

        binding.rvContent.apply {
            layoutManager = object : LinearLayoutManager(this@HomeActivity) {
                // Bring the whole shelf into view (its heading too), not only the focused card;
                // otherwise moving up from a lower shelf leaves the heading scrolled away.
                override fun requestChildRectangleOnScreen(
                    parent: androidx.recyclerview.widget.RecyclerView,
                    child: View,
                    rect: android.graphics.Rect,
                    immediate: Boolean,
                    focusedChildVisible: Boolean
                ): Boolean {
                    rect.set(0, 0, child.width, child.height)
                    return super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
                }
            }
            adapter = contentAdapter
            itemAnimator = null
            preserveFocusAfterLayout = true
            recyclerViewOptimizer.optimizeContentRowList(this)
            onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    post { focusController.requestPrimaryContentFocus() }
                }
            }
        }

        lifecycleScope.launch {
            combine(tvUiPreferences.posterSize, tvUiPreferences.animationsEnabled, themeManager.appearance) { posterSize, animationsEnabled, appearance ->
                posterSize to (animationsEnabled && appearance.decorative && !DevicePerformance.isLow(this@HomeActivity))
            }.collect { (posterSize, animationsEnabled) ->
                homeMotionEnabled = animationsEnabled
                contentAdapter.updateUiPreferences(posterSize, animationsEnabled)
                spotlightController.updateAnimationsEnabled(animationsEnabled)
            }
        }
        lifecycleScope.launch {
            tvUiPreferences.backgroundBehavior.collect { behavior ->
                backgroundBehavior = behavior
                if (behavior == TvUiPreferences.BackgroundBehavior.STATIC) {
                    ambientController.hidePreviewBackdrop()
                }
            }
        }
        lifecycleScope.launch {
            tvUiPreferences.clockFormat.collect { format ->
                chromeController.updateClockFormat(format)
            }
        }
    }

    private fun toggleItemFavorite(item: ContentItem) {
        lifecycleScope.launch {
            val server = repository.getActiveServerSync() ?: return@launch
            when (item.type) {
                ContentType.MOVIE -> repository.toggleFavorite(
                    serverId = server.id,
                    contentId = item.id,
                    contentType = "movie",
                    name = item.title,
                    iconUrl = item.posterUrl
                )
                ContentType.SERIES -> repository.toggleFavorite(
                    serverId = server.id,
                    contentId = item.id,
                    contentType = "series",
                    name = item.title,
                    iconUrl = item.posterUrl
                )
                ContentType.CHANNEL -> repository.toggleFavorite(
                    serverId = server.id,
                    contentId = item.id,
                    contentType = "channel",
                    name = item.title,
                    iconUrl = item.posterUrl
                )
                ContentType.EPISODE -> {
                    val seriesId = item.seriesId ?: item.id
                    repository.toggleFavorite(
                        serverId = server.id,
                        contentId = seriesId,
                        contentType = "series",
                        name = item.title,
                        iconUrl = item.posterUrl
                    )
                }
            }
        }
    }

    private fun setupSenseLenses() {
        binding.topLensScroll.isFocusable = false
        binding.topLensScroll.isFocusableInTouchMode = false
        binding.btnLensOverview.setOnClickListener { switchHomeLens(HomeLens.OVERVIEW) }
        binding.btnLensForYou.setOnClickListener { switchHomeLens(HomeLens.FOR_YOU) }
        binding.btnLensLiveSaved.setOnClickListener { switchHomeLens(HomeLens.LIVE_AND_SAVED) }
        updateLensSelectionVisuals(viewModel.selectedLens.value)
    }

    private fun switchHomeLens(lens: HomeLens) {
        if (viewModel.selectedLens.value == lens) return
        focusController.onLensSwitched()
        viewModel.selectLens(lens)
        updateLensSelectionVisuals(lens)
        spotlightController.onLensChanged(viewModel.contentRows.value?.firstOrNull()?.items?.firstOrNull())
    }

    private fun updateLensSelectionVisuals(lens: HomeLens) {
        val pills = listOf(
            HomeLens.OVERVIEW to binding.btnLensOverview,
            HomeLens.FOR_YOU to binding.btnLensForYou,
            HomeLens.LIVE_AND_SAVED to binding.btnLensLiveSaved
        )
        pills.forEach { (pillLens, view) -> view.isSelected = pillLens == lens }
    }

    private fun activeLensButton(): View = when (viewModel.selectedLens.value) {
        HomeLens.OVERVIEW -> binding.btnLensOverview
        HomeLens.FOR_YOU -> binding.btnLensForYou
        HomeLens.LIVE_AND_SAVED -> binding.btnLensLiveSaved
    }

    private fun setupSurpriseMe() {
        binding.btnSurprise.setOnClickListener {
            it.animate().rotationBy(180f).setDuration(TvCinematicTokens.ENTER_EXIT_DURATION_MS).start()
            viewModel.onSurpriseMeClicked()
        }
    }

    private fun setupSearchButton() {
        binding.btnSearch.setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
        }
        binding.btnSearch.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER && event.action == KeyEvent.ACTION_UP) {
                startActivity(Intent(this, SearchActivity::class.java))
                true
            } else false
        }
    }

    private fun navigateTo(item: DockItem) {
        when (item) {
            DockItem.HOME -> {
                focusController.updateDockSelection(0)
                if (!focusController.requestPrimaryContentFocus()) {
                    focusController.focusDockHomeFallback()
                }
            }
            DockItem.LIVE -> startReorderedActivity(LiveTvActivity::class.java)
            DockItem.MOVIES -> startReorderedActivity(MoviesActivity::class.java)
            DockItem.SERIES -> startReorderedActivity(SeriesActivity::class.java)
            DockItem.FAVORITES -> startReorderedActivity(FavoritesActivity::class.java)
            DockItem.SEARCH -> startReorderedActivity(SearchActivity::class.java)
            DockItem.SETTINGS -> startReorderedActivity(SettingsActivity::class.java)
        }
    }

    private fun startReorderedActivity(clazz: Class<*>) {
        startActivity(
            Intent(this, clazz).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        )
    }

    private fun observeViewModel() {
        viewModel.contentRows.observe(this) { rows ->
            spotlightController.updateResumeItems(
                rows?.firstOrNull { it.type == ContentRowType.CONTINUE_WATCHING }?.items.orEmpty()
            )
            spotlightController.updateShelfDensity(rows.orEmpty().maxOfOrNull { it.items.size } ?: 0)
            contentAdapter.submitList(rows?.let { ArrayList(it) })
            homeRowsEmpty = rows.isNullOrEmpty()
            renderHomeEmptyState()
            if (!rows.isNullOrEmpty()) {
                focusController.scheduleInitialContentFocus()
            }
            if (!rows.isNullOrEmpty() && ambientController.currentBackdropUrl == null) {
                rows.first().items.firstOrNull()?.let { ambientController.showPreviewBackdrop(it) }
            }
            spotlightController.onFeaturedSpotlightUpdated(
                featured = viewModel.featuredSpotlight.value,
                fallbackFirstRowItem = rows?.firstOrNull()?.items?.firstOrNull()
            )
        }

        viewModel.isLoading.observe(this) { isLoading ->
            homeRowsLoading = isLoading
            renderHomeEmptyState()
        }

        viewModel.activeServerLiveData.observe(this) { server ->
            activeSourceName = server?.name
            chromeController.onServerUpdated(server)
            if (homeRowsEmpty && !homeRowsLoading) {
                renderHomeEmptyCopy(viewModel.dashboardState.value)
            }
        }

        lifecycleScope.launch {
            viewModel.selectedLens.collect { lens ->
                updateLensSelectionVisuals(lens)
                focusController.setupFocusMap()
            }
        }

        lifecycleScope.launch {
            viewModel.featuredSpotlight.collect { spotlight ->
                spotlightController.onFeaturedSpotlightUpdated(
                    featured = spotlight,
                    fallbackFirstRowItem = viewModel.contentRows.value?.firstOrNull()?.items?.firstOrNull()
                )
            }
        }

        lifecycleScope.launch {
            viewModel.surpriseEvent.collect { item ->
                Toast.makeText(
                    this@HomeActivity,
                    getString(R.string.surprise_preview_ready, item.title),
                    Toast.LENGTH_SHORT
                ).show()
                ambientController.showPreviewBackdrop(item)
                binding.root.postDelayed({ handleItemClick(item) }, 220L)
            }
        }

        lifecycleScope.launch {
            viewModel.dashboardState.collect { state ->
                renderDashboardStatus(state)
            }
        }
    }

    private fun renderHomeEmptyState() {
        val showEmpty = homeRowsEmpty && !homeRowsLoading
        binding.homeEmptyState.isVisible = showEmpty
        binding.homeShowcaseSplit.isVisible = !showEmpty
        binding.rvContent.isVisible = !showEmpty
        if (showEmpty) {
            val state = viewModel.dashboardState.value
            renderHomeEmptyCopy(state)
            renderDashboardStatus(state)
            focusController.maybeFocusDockForEmptyHome()
        } else {
            focusController.resetEmptyDockFocus()
        }
    }

    private fun renderHomeEmptyCopy(state: HomeDashboardState) {
        val sourceName = state.sourceName?.takeIf { it.isNotBlank() } ?: activeSourceName
        if (sourceName.isNullOrBlank()) {
            binding.tvHomeEmptyTitle.setText(R.string.home_empty_title)
            binding.tvHomeEmptySubtitle.setText(R.string.home_empty_subtitle)
            return
        }

        val hasAnyContent = state.liveCount > 0 || state.movieCount > 0 || state.seriesCount > 0
        binding.tvHomeEmptyTitle.setText(R.string.home_source_ready_title)
        binding.tvHomeEmptySubtitle.text = if (hasAnyContent) {
            getString(
                R.string.home_source_ready_subtitle,
                state.liveCount,
                state.movieCount,
                state.seriesCount
            )
        } else {
            getString(R.string.home_source_ready_pending_subtitle, sourceName)
        }
    }

    private fun renderDashboardStatus(state: HomeDashboardState) {
        if (ambientController.currentBackdropUrl != null) return
        val sourceName = state.sourceName?.takeIf { it.isNotBlank() } ?: activeSourceName
        if (sourceName.isNullOrBlank()) {
            binding.tvPreviewTitle.setText(R.string.home_empty_title)
            binding.tvPreviewDescription.setText(R.string.home_empty_subtitle)
            binding.tvPreviewDescription.isVisible = true
            return
        }

        val hasAnyContent = state.liveCount > 0 || state.movieCount > 0 || state.seriesCount > 0
        if (homeRowsEmpty && hasAnyContent) {
            binding.tvPreviewTitle.setText(R.string.home_source_ready_title)
            binding.tvPreviewDescription.text = getString(
                R.string.home_source_ready_subtitle,
                state.liveCount,
                state.movieCount,
                state.seriesCount
            )
            binding.tvPreviewDescription.isVisible = true
        } else if (homeRowsEmpty) {
            binding.tvPreviewTitle.setText(R.string.home_source_ready_title)
            binding.tvPreviewDescription.text = getString(
                R.string.home_source_ready_pending_subtitle,
                sourceName
            )
            binding.tvPreviewDescription.isVisible = true
        }
    }

    private fun observeNewContent() {
        if (newContentObserverJob != null) return
        newContentObserverJob = lifecycleScope.launch {
            smartRefreshManager.newContentAvailable.collect { changes ->
                changes?.let {
                    if (it.hasNewContent && it.totalNewContent > 0) {
                        binding.newContentBadge.isVisible = false
                        smartRefreshManager.clearNewContentNotification()
                    }
                }
            }
        }
    }

    private fun handleItemClick(item: ContentItem) {
        lifecycleScope.launch {
            val server = repository.getActiveServerSync()
            if (server != null && parentalLockManager.isContentBlocked(server.id, parentalContentType(item), parentalContentId(item))) {
                Toast.makeText(this@HomeActivity, R.string.parental_content_blocked, Toast.LENGTH_SHORT).show()
                return@launch
            }
            handleAllowedItemClick(item)
        }
    }

    private fun handleAllowedItemClick(item: ContentItem) {
        item.favoriteId?.let { favoriteId ->
            handleFavoriteHomeItem(favoriteId, item)
            return
        }

        when (item.type) {
            ContentType.MOVIE -> {
                if (!item.streamUrl.isNullOrEmpty()) {
                    startActivity(Intent(this, PlayerActivity::class.java).apply {
                        putExtra(PlayerActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlayerActivity.EXTRA_TITLE, item.title)
                        putExtra(PlayerActivity.EXTRA_TYPE, item.type.name)
                        putExtra(PlayerActivity.EXTRA_CONTENT_ID, item.id)
                        item.savedPosition?.let { putExtra(PlayerActivity.EXTRA_RESUME_POSITION, it) }
                    })
                } else {
                    playMovieFromCatalog(item)
                }
            }
            ContentType.SERIES -> {
                startActivity(Intent(this, SeriesDetailActivity::class.java).apply {
                    putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, item.id)
                })
            }
            ContentType.EPISODE -> {
                if (!item.streamUrl.isNullOrEmpty()) {
                    startEpisodeOverSeries(item.seriesId, Intent(this, PlayerActivity::class.java).apply {
                        putExtra(PlayerActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlayerActivity.EXTRA_TITLE, item.title)
                        putExtra(PlayerActivity.EXTRA_TYPE, item.type.name)
                        putExtra(PlayerActivity.EXTRA_CONTENT_ID, item.id)
                        item.savedPosition?.let { putExtra(PlayerActivity.EXTRA_RESUME_POSITION, it) }
                        item.seriesId?.let { putExtra(PlayerActivity.EXTRA_SERIES_ID, it) }
                        item.seasonNumber?.let { putExtra(PlayerActivity.EXTRA_SEASON_NUMBER, it) }
                        item.episodeNumber?.let { putExtra(PlayerActivity.EXTRA_EPISODE_NUMBER, it) }
                    })
                } else {
                    playEpisodeFromCatalog(item)
                }
            }
            ContentType.CHANNEL -> {
                val channelId = item.id
                if (channelId.isNotBlank()) {
                    startActivity(Intent(this, LiveTvActivity::class.java).apply {
                        putExtra(LiveTvActivity.EXTRA_CHANNEL_ID, channelId)
                    })
                } else if (!item.streamUrl.isNullOrEmpty()) {
                    startActivity(Intent(this, PlayerActivity::class.java).apply {
                        putExtra(PlayerActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlayerActivity.EXTRA_TITLE, item.title)
                        putExtra(PlayerActivity.EXTRA_TYPE, item.type.name)
                    })
                }
            }
        }
    }

    private fun parentalContentType(item: ContentItem): String = when (item.type) {
        ContentType.MOVIE -> "movie"
        ContentType.SERIES -> "series"
        ContentType.CHANNEL -> "channel"
        ContentType.EPISODE -> "series"
    }

    private fun parentalContentId(item: ContentItem): String =
        if (item.type == ContentType.EPISODE) item.seriesId ?: item.id else item.id

    private fun playMovieFromCatalog(item: ContentItem) {
        lifecycleScope.launch {
            val movie = repository.getMovieById(item.id)
            if (movie == null) {
                Toast.makeText(this@HomeActivity, getString(R.string.error_stream_failed), Toast.LENGTH_SHORT).show()
                return@launch
            }
            startActivity(Intent(this@HomeActivity, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_STREAM_URL, movie.streamUrl)
                putExtra(PlayerActivity.EXTRA_TITLE, movie.name)
                putExtra(PlayerActivity.EXTRA_TYPE, ContentType.MOVIE.name)
                putExtra(PlayerActivity.EXTRA_CONTENT_ID, movie.movieId)
                putExtra(PlayerActivity.EXTRA_POSTER_URL, movie.streamIcon)
                item.savedPosition?.let { putExtra(PlayerActivity.EXTRA_RESUME_POSITION, it) }
            })
        }
    }

    /**
     * An episode resumed from Home opens over its series page, so Back from the player lands on
     * the season and episode list (where the viewer picks the next one) instead of Home.
     */
    private fun startEpisodeOverSeries(seriesId: String?, player: Intent) {
        if (seriesId.isNullOrBlank()) {
            startActivity(player)
            return
        }
        val series = Intent(this, SeriesDetailActivity::class.java).putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, seriesId)
        startActivities(arrayOf(series, player))
    }

    private fun playEpisodeFromCatalog(item: ContentItem) {
        lifecycleScope.launch {
            val episode = repository.getEpisodeById(item.id)
            if (episode == null) {
                Toast.makeText(this@HomeActivity, getString(R.string.error_stream_failed), Toast.LENGTH_SHORT).show()
                return@launch
            }
            startEpisodeOverSeries(episode.seriesId, Intent(this@HomeActivity, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_STREAM_URL, episode.streamUrl)
                putExtra(PlayerActivity.EXTRA_TITLE, episode.title ?: item.title)
                putExtra(PlayerActivity.EXTRA_TYPE, ContentType.EPISODE.name)
                putExtra(PlayerActivity.EXTRA_CONTENT_ID, episode.episodeId)
                putExtra(PlayerActivity.EXTRA_POSTER_URL, episode.cover ?: item.posterUrl)
                putExtra(PlayerActivity.EXTRA_SERIES_ID, episode.seriesId)
                putExtra(PlayerActivity.EXTRA_SEASON_NUMBER, episode.seasonNumber)
                putExtra(PlayerActivity.EXTRA_EPISODE_NUMBER, episode.episodeNumber)
                item.savedPosition?.let { putExtra(PlayerActivity.EXTRA_RESUME_POSITION, it) }
            })
        }
    }

    private fun handleFavoriteHomeItem(favoriteId: Long, item: ContentItem) {
        if (item.type == ContentType.SERIES) {
            startActivity(
                Intent(this, SeriesDetailActivity::class.java)
                    .putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, item.id)
            )
            return
        }

        lifecycleScope.launch {
            val playable = repository.resolvePlayableByFavorite(favoriteId)
            if (playable == null) {
                Toast.makeText(this@HomeActivity, getString(R.string.error_stream_failed), Toast.LENGTH_SHORT).show()
                return@launch
            }

            if (playable.type == UnifiedContentType.SERIES) {
                startActivity(
                    Intent(this@HomeActivity, SeriesDetailActivity::class.java)
                        .putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, playable.contentId)
                )
            } else {
                startActivity(Intent(this@HomeActivity, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_STREAM_URL, playable.streamUrl)
                    putExtra(PlayerActivity.EXTRA_TITLE, playable.title)
                    putExtra(PlayerActivity.EXTRA_TYPE, playable.type.name)
                    putExtra(PlayerActivity.EXTRA_CONTENT_ID, playable.contentId)
                    putExtra(PlayerActivity.EXTRA_POSTER_URL, playable.posterUrl)
                })
            }
        }
    }

    private fun handleItemFocused(item: ContentItem) {
        focusController.updateLastContentFocus(currentFocus)
        spotlightController.onContentFocused(item)
        if (backgroundBehavior == TvUiPreferences.BackgroundBehavior.FOLLOW_PREVIEW) ambientController.onContentFocused(item)
    }

    private fun showContentContextMenu(item: ContentItem) {
        lifecycleScope.launch {
            val server = repository.getActiveServerSync() ?: return@launch
            val contentType = parentalContentType(item)
            val contentId = parentalContentId(item)
            val isBlocked = parentalLockManager.isContentBlocked(server.id, contentType, contentId)

            when (item.type) {
                ContentType.MOVIE -> {
                    val movie = repository.getMovieById(item.id)
                    val isFavorite = repository.isFavorite(server.id, item.id).first()
                    ContentMenuHelper(this@HomeActivity).showContentMenu(
                        title = item.title,
                        thumbnailUrl = item.posterUrl,
                        isFavorite = isFavorite,
                        details = movie?.let {
                            ContentMenuDetails(
                                description = it.plot,
                                duration = it.duration ?: ContentMenuDetails.formatDuration(this@HomeActivity, it.durationSeconds),
                                rating = it.rating,
                                year = it.year ?: it.releaseDate,
                                genre = it.genre
                            )
                        },
                        onPlay = { handleItemClick(item) },
                        onToggleFavorite = { toggleItemFavorite(item) },
                        onInfo = {
                            startActivity(
                                Intent(this@HomeActivity, MovieDetailActivity::class.java)
                                    .putExtra(MovieDetailActivity.EXTRA_MOVIE_ID, item.id)
                            )
                        },
                        isBlocked = isBlocked,
                        onToggleBlocked = { toggleParentalBlock(server.id, contentType, contentId, item.title, isBlocked) }
                    )
                }
                ContentType.SERIES -> {
                    val series = repository.getSeriesById(item.id)
                    val isFavorite = repository.isFavorite(server.id, item.id).first()
                    ContentMenuHelper(this@HomeActivity).showContentMenu(
                        title = item.title,
                        thumbnailUrl = item.posterUrl,
                        isFavorite = isFavorite,
                        details = series?.let {
                            ContentMenuDetails(
                                description = it.plot,
                                rating = it.rating,
                                year = it.releaseDate,
                                genre = it.genre
                            )
                        },
                        onPlay = { handleItemClick(item) },
                        onToggleFavorite = { toggleItemFavorite(item) },
                        onInfo = { handleItemClick(item) },
                        isBlocked = isBlocked,
                        onToggleBlocked = { toggleParentalBlock(server.id, contentType, contentId, item.title, isBlocked) }
                    )
                }
                ContentType.CHANNEL -> {
                    val isFavorite = repository.isFavorite(server.id, item.id).first()
                    ContentMenuHelper(this@HomeActivity).showContentMenu(
                        title = item.title,
                        thumbnailUrl = item.posterUrl,
                        isFavorite = isFavorite,
                        onPlay = { handleItemClick(item) },
                        onToggleFavorite = { toggleItemFavorite(item) },
                        onInfo = { handleItemClick(item) },
                        isBlocked = isBlocked,
                        onToggleBlocked = { toggleParentalBlock(server.id, contentType, contentId, item.title, isBlocked) }
                    )
                }
                ContentType.EPISODE -> {
                    val seriesId = item.seriesId ?: item.id
                    val series = repository.getSeriesById(seriesId)
                    val isFavorite = repository.isFavorite(server.id, seriesId).first()
                    ContentMenuHelper(this@HomeActivity).showContentMenu(
                        title = item.title,
                        thumbnailUrl = item.posterUrl,
                        isFavorite = isFavorite,
                        details = series?.let { ContentMenuDetails(description = it.plot, genre = it.genre) },
                        onPlay = { handleItemClick(item) },
                        onToggleFavorite = { toggleItemFavorite(item) },
                        onInfo = { handleItemClick(item) },
                        isBlocked = isBlocked,
                        onToggleBlocked = { toggleParentalBlock(server.id, contentType, contentId, item.title, isBlocked) }
                    )
                }
            }
        }
    }

    private fun toggleParentalBlock(
        serverId: Long,
        contentType: String,
        contentId: String,
        title: String,
        currentlyBlocked: Boolean
    ) {
        lifecycleScope.launch {
            parentalLockManager.setContentBlocked(serverId, contentType, contentId, !currentlyBlocked)
            val message = if (currentlyBlocked) {
                getString(R.string.parental_content_unblocked_toast, title)
            } else {
                getString(R.string.parental_content_blocked_toast, title)
            }
            Toast.makeText(this@HomeActivity, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun handleTvKeyEvent(keyCode: Int, event: KeyEvent?): Boolean {
        if (binding.weatherDetailsOverlay.isVisible) return false
        when (keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                return true
            }
            KeyEvent.KEYCODE_SEARCH -> {
                startActivity(Intent(this, SearchActivity::class.java))
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> return focusController.handleUpKey()
            KeyEvent.KEYCODE_DPAD_DOWN -> return focusController.handleDownKey()
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT -> return focusController.handleDockHorizontalKey(keyCode, event?.repeatCount)
        }
        return false
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        com.mo.moplayer.ui.common.focus.FocusMotion.record(event)
        if (::screensaverController.isInitialized && screensaverController.handleKey(event)) return true
        // Modal navigation is still user input. Do not let initial Home focus steal
        // the cursor when the first interaction was opening weather by touch.
        if (event.action == KeyEvent.ACTION_DOWN) focusController.recordUserNavigation()
        if (binding.weatherDetailsOverlay.isVisible) {
            // An asynchronous Home rebind must never move the cursor behind a modal sheet.
            if (event.action == KeyEvent.ACTION_DOWN && !binding.weatherDetailsOverlay.hasFocus()) {
                binding.weatherDetailsOverlay.findViewById<View>(R.id.btnWeatherDetailsClose)?.requestFocusFromTouch()
            }
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        ) {
            if (handleTvKeyEvent(event.keyCode, event)) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun handleBackNavigation() {
        if (chromeController.handleBack()) return
        super.handleBackNavigation()
    }

    override fun onResume() {
        super.onResume()
        focusController.setupFocusMap()
        focusController.onResumed()
        observeNewContent()
        screensaverController.onResume()
    }

    override fun onPause() {
        screensaverController.onPause()
        super.onPause()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::screensaverController.isInitialized) screensaverController.onUserInteraction()
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (::screensaverController.isInitialized && screensaverController.handleTouch(ev)) return true
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && ::focusController.isInitialized) {
            focusController.recordUserNavigation()
        }
        return super.dispatchTouchEvent(ev)
    }

    /** Shows the screensaver immediately; used by instrumentation tests. */
    @androidx.annotation.VisibleForTesting
    fun showScreensaverNow() = screensaverController.show()

    @androidx.annotation.VisibleForTesting
    fun isScreensaverShowing(): Boolean = screensaverController.isShowing

    /** OK on the screensaver opens the title's details, never straight playback. */
    private fun openScreensaverTitle(item: ContentItem) {
        when (item.type) {
            ContentType.MOVIE -> startActivity(Intent(this, com.mo.moplayer.ui.movies.MovieDetailActivity::class.java)
                .putExtra(com.mo.moplayer.ui.movies.MovieDetailActivity.EXTRA_MOVIE_ID, item.id))
            ContentType.SERIES -> startActivity(Intent(this, SeriesDetailActivity::class.java)
                .putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, item.id))
            else -> Unit
        }
    }

    override fun onDestroy() {
        if (::screensaverController.isInitialized) screensaverController.release()
        super.onDestroy()
        newContentObserverJob?.cancel()
        newContentObserverJob = null
    }

    enum class DockItem {
        HOME, LIVE, MOVIES, SERIES, FAVORITES, SEARCH, SETTINGS
    }
}
