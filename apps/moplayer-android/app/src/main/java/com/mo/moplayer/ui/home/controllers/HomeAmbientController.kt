package com.mo.moplayer.ui.home.controllers

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.mo.moplayer.databinding.ActivityHomeBinding
import com.mo.moplayer.ui.home.ContentItem
import com.mo.moplayer.util.ArtworkPaletteExtractor
import com.mo.moplayer.util.BackgroundManager
import com.mo.moplayer.util.CrashGuard
import com.mo.moplayer.util.ThemeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class HomeAmbientController(
    private val activity: AppCompatActivity,
    private val binding: ActivityHomeBinding,
    private val backgroundManager: BackgroundManager,
    private val themeManager: ThemeManager,
    private val shouldUseReducedStartupVisuals: () -> Boolean,
    private val isVisualFxStarted: () -> Boolean,
    private val onWallpaperModeChanged: () -> Unit = {}
) : DefaultLifecycleObserver {

    private var paletteJob: Job? = null
    private var ambientAnimator: ValueAnimator? = null
    private var currentGlowPrimary: Int = Color.parseColor("#1B4C84")
    private var currentGlowHorizon: Int = Color.parseColor("#0D264C")
    private var cityWallpaperRefreshInFlight = false

    var homeCityWallpaperSelected: Boolean = false
        private set

    var currentBackdropUrl: String? = null
        private set

    fun observeHomeCityWallpaper() {
        activity.lifecycleScope.launch {
            combine(
                backgroundManager.currentTheme,
                backgroundManager.cityWallpaperState
            ) { theme, state -> theme to state }
                .collect { (theme, state) ->
                    val previousWallpaperSelected = homeCityWallpaperSelected
                    homeCityWallpaperSelected = theme == BackgroundManager.THEME_CITY_WALLPAPER
                    val imagePath = state?.imagePath
                    val hasUsableWallpaper = withContext(Dispatchers.IO) {
                        !imagePath.isNullOrBlank() && File(imagePath).exists()
                    }
                    renderHomeCityWallpaper(state, hasUsableWallpaper)
                    if (previousWallpaperSelected != homeCityWallpaperSelected) {
                        onWallpaperModeChanged()
                    }
                    if (homeCityWallpaperSelected && !hasUsableWallpaper) {
                        refreshHomeCityWallpaper()
                    }
                }
        }
    }

    fun onContentFocused(item: ContentItem) {
        if (CrashGuard.shouldUseSafeMode(activity)) return
        paletteJob?.cancel()
        paletteJob = activity.lifecycleScope.launch {
            // Avoid extracting a fresh palette and repainting the full screen for skipped posters.
            delay(if (shouldUseReducedStartupVisuals()) 460L else 90L)
            val fallback = themeManager.currentAccentColor.value
            val palette = ArtworkPaletteExtractor.extract(activity, item.posterUrl, fallback)
            applyAmbientPalette(palette)
        }
    }

    fun showPreviewBackdrop(item: ContentItem) {
        currentBackdropUrl = item.posterUrl
        binding.previewContainer.isVisible = false
        binding.previewInfoPanel.isVisible = false
    }

    fun hidePreviewBackdrop() {
        paletteJob?.cancel()
        ambientAnimator?.cancel()
        currentBackdropUrl = null
        binding.previewContainer.isVisible = false
        binding.previewInfoPanel.isVisible = false
        binding.ivPreviewBackdrop.setImageDrawable(null)
        binding.animatedBackground.alpha = 1f
    }

    override fun onResume(owner: LifecycleOwner) {
        if (isVisualFxStarted()) {
            binding.animatedBackground.resumeAnimation()
            if (binding.weatherOverlay.isShown) {
                binding.weatherOverlay.startAnimation()
            }
        }
    }

    override fun onPause(owner: LifecycleOwner) {
        paletteJob?.cancel()
        ambientAnimator?.cancel()
        binding.animatedBackground.pauseAnimation()
        binding.weatherOverlay.pauseAnimation()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        paletteJob?.cancel()
        paletteJob = null
        ambientAnimator?.cancel()
        ambientAnimator = null
    }

    private fun renderHomeCityWallpaper(
        state: BackgroundManager.CityWallpaperState?,
        hasUsableWallpaper: Boolean
    ) {
        if (!homeCityWallpaperSelected) {
            binding.animatedBackground.alpha = 1f
            Glide.with(activity).clear(binding.ivHomeCityWallpaper)
            binding.ivHomeCityWallpaper.tag = null
            binding.ivHomeCityWallpaper.visibility = View.GONE
            binding.homeWallpaperScrim.visibility = View.GONE
            return
        }

        val imagePath = state?.imagePath
        if (imagePath.isNullOrBlank() || !hasUsableWallpaper) {
            binding.animatedBackground.alpha = 1f
            Glide.with(activity).clear(binding.ivHomeCityWallpaper)
            binding.ivHomeCityWallpaper.tag = null
            binding.ivHomeCityWallpaper.alpha = 0f
            binding.ivHomeCityWallpaper.visibility = View.GONE
            binding.homeWallpaperScrim.visibility = View.GONE
            return
        }

        binding.ivHomeCityWallpaper.alpha = 1f
        binding.ivHomeCityWallpaper.visibility = View.VISIBLE
        binding.homeWallpaperScrim.visibility = View.VISIBLE
        binding.animatedBackground.alpha = 0f
        binding.animatedBackground.setAnimationEnabled(false)
        binding.animatedBackground.pauseAnimation()
        val revision = imagePath to state.lastUpdatedEpochMs
        if (binding.ivHomeCityWallpaper.tag != revision) {
            binding.ivHomeCityWallpaper.tag = revision
            Glide.with(activity)
                .load(File(imagePath))
                .signature(com.bumptech.glide.signature.ObjectKey(revision))
                .centerCrop()
                .into(binding.ivHomeCityWallpaper)
        }
    }

    private fun refreshHomeCityWallpaper() {
        if (cityWallpaperRefreshInFlight) return
        cityWallpaperRefreshInFlight = true
        activity.lifecycleScope.launch {
            runCatching { backgroundManager.refreshCityWallpaper(force = false) }
            cityWallpaperRefreshInFlight = false
        }
    }

    private fun applyAmbientPalette(palette: ArtworkPaletteExtractor.ExtractedPalette) {
        if (activity.isFinishing || activity.isDestroyed) return
        binding.weatherOverlay.setAccentPalette(palette.primaryGlow, palette.horizonTint)
        val glowDrawable = binding.ambientStageGlow.background?.mutate() as? GradientDrawable ?: return
        val targetPrimary = palette.primaryGlow
        val targetHorizon = palette.horizonTint
        ambientAnimator?.cancel()
        if (shouldUseReducedStartupVisuals()) {
            currentGlowPrimary = targetPrimary
            currentGlowHorizon = targetHorizon
            glowDrawable.colors = intArrayOf(
                ColorUtils.setAlphaComponent(targetPrimary, 0x56),
                ColorUtils.setAlphaComponent(targetHorizon, 0x26),
                Color.TRANSPARENT
            )
            return
        }
        val startPrimary = currentGlowPrimary
        val startHorizon = currentGlowHorizon
        ambientAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val blendedPrimary = ColorUtils.blendARGB(startPrimary, targetPrimary, f)
                val blendedHorizon = ColorUtils.blendARGB(startHorizon, targetHorizon, f)
                currentGlowPrimary = blendedPrimary
                currentGlowHorizon = blendedHorizon
                glowDrawable.colors = intArrayOf(
                    ColorUtils.setAlphaComponent(blendedPrimary, 0x56),
                    ColorUtils.setAlphaComponent(blendedHorizon, 0x26),
                    Color.TRANSPARENT
                )
            }
            start()
        }
    }
}
