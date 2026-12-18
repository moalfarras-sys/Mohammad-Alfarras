package com.mo.moplayer.ui.home.controllers

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.mo.moplayer.R
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.databinding.ActivityHomeBinding
import com.mo.moplayer.ui.common.PosterPlaceholderDrawable
import com.mo.moplayer.ui.common.focus.LiquidFocusDelegate
import com.mo.moplayer.ui.home.ContentItem
import com.mo.moplayer.ui.home.ContentType
import com.mo.moplayer.ui.common.design.ClassicAppearance
import android.widget.LinearLayout
import com.mo.moplayer.util.GlideHelper
import com.mo.moplayer.util.ThemeManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

class HomeSpotlightController(
    private val activity: AppCompatActivity,
    private val binding: ActivityHomeBinding,
    private val repository: IptvRepository,
    themeManager: ThemeManager,
    private val shouldUseReducedStartupVisuals: () -> Boolean,
    private val onSpotlightClick: (ContentItem) -> Unit,
    private val onSpotlightLongPress: (ContentItem) -> Unit,
    private val onFocusMapDirty: () -> Unit
) : DefaultLifecycleObserver {

    private var appearance = themeManager.appearance.value
    private var currentItem: ContentItem? = null
    private var resumeItems: List<ContentItem> = emptyList()
    private var defaultSpotlightItem: ContentItem? = null
    private var userBrowsingItem: Boolean = false
    private var animationsEnabled: Boolean = true
    private var accentColor: Int = themeManager.currentAccentColor.value

    private var debounceJob: Job? = null
    private var enrichJob: Job? = null
    private var driftAnimator: ValueAnimator? = null
    /**
     * Glide owns the bitmap behind each target: once a target is cleared its bitmap returns to
     * the pool and may be recycled. A target is therefore only cleared after no view draws its
     * drawable any more; clearing it earlier crashed Home on 2 GB TVs with
     * "Canvas: trying to use a recycled bitmap" when the screen was drawn again.
     */
    private var activeGlideTarget: CustomTarget<Drawable>? = null // loading, not on screen yet
    private var shownGlideTarget: CustomTarget<Drawable>? = null // owns spotlightArt's drawable
    private var fadingGlideTarget: CustomTarget<Drawable>? = null // owns spotlightArtBack's drawable
    private var activeRequestSeq: Long = 0L
    private var lastLoadedPosterUrl: String? = null
    private var lastLoadedType: ContentType? = null

    fun setup() {
        binding.btnSpotlightPill.clipToOutline = true
        binding.btnSpotlightPill.setOnClickListener {
            currentItem?.let(onSpotlightClick)
        }
        binding.btnSpotlightPill.setOnLongClickListener {
            currentItem?.let {
                onSpotlightLongPress(it)
                true
            } ?: false
        }
        binding.btnSpotlightPill.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN) {
                currentItem?.let {
                    onSpotlightLongPress(it)
                    true
                } ?: false
            } else {
                false
            }
        }
        binding.btnSpotlightPill.setOnFocusChangeListener { _, hasFocus ->
            if (canAnimate()) {
                LiquidFocusDelegate.animateCardFocus(
                    target = binding.btnSpotlightPill,
                    hasFocus = hasFocus,
                    focusRing = binding.spotlightFocusRing,
                    translationYFocused = -3f,
                    focusedScale = 1.03f
                )
            } else {
                binding.btnSpotlightPill.animate().cancel()
                binding.btnSpotlightPill.scaleX = 1f
                binding.btnSpotlightPill.scaleY = 1f
                binding.btnSpotlightPill.translationY = 0f
                binding.spotlightFocusRing.animate().cancel()
                binding.spotlightFocusRing.alpha = if (hasFocus) 1f else 0f
            }
            applyFocusStrokeColor(accentColor)
        }
        applyAccentColor(accentColor)
    }

    private var sparse = false

    fun updateShelfDensity(largestRow: Int) {
        val next = largestRow in 1..2
        if (next == sparse) return
        sparse = next
        updateShowcaseWidth()
    }

    private fun updateShowcaseWidth() {
        val params = binding.btnSpotlightPill.layoutParams as LinearLayout.LayoutParams
        val weight = if (sparse) maxOf(0.78f, appearance.spotlightWeight) else appearance.spotlightWeight
        if (params.weight != weight) {
            params.weight = weight
            binding.btnSpotlightPill.layoutParams = params
        }
        val roomy = activity.resources.configuration.screenHeightDp >= 480
        binding.spotlightTitle.textSize = if (sparse && roomy) 24f else if (roomy) 20f else 17f
        binding.spotlightActionLabel.textSize = if (roomy) 14f else 12f
    }

    fun updateAppearance(mode: ClassicAppearance) {
        appearance = mode
        applySpotlightSurface()
        updateShowcaseWidth()
        if (!mode.decorative && binding.btnSpotlightPill.isVisible) {
            scheduleUpdate(null, fromUserFocus = false, delayMs = 0L)
        } else if (mode.decorative && currentItem == null && defaultSpotlightItem != null) {
            scheduleUpdate(defaultSpotlightItem, fromUserFocus = false, delayMs = 0L)
        }
    }

    fun updateAnimationsEnabled(enabled: Boolean) {
        if (animationsEnabled == enabled) return
        animationsEnabled = enabled
        if (!canAnimate()) {
            stopDrift()
            binding.spotlightArt.scaleX = 1f
            binding.spotlightArt.scaleY = 1f
        } else if (binding.btnSpotlightPill.isVisible && currentItem != null) {
            startDriftIfAppropriate(currentItem?.type)
        }
    }

    fun applyAccentColor(color: Int) {
        accentColor = color
        applyFocusStrokeColor(color)
        applySpotlightSurface()
        val highlight = ColorUtils.blendARGB(color, Color.WHITE, 0.35f)
        binding.spotlightEyebrow.setTextColor(highlight)
        binding.spotlightProgress.progressTintList = ColorStateList.valueOf(color)
        currentItem?.let { applyTypeBadgeStyle(it.type) }
    }

    fun onLensChanged(firstLensItem: ContentItem?) {
        userBrowsingItem = false
        val target = firstLensItem ?: defaultSpotlightItem
        scheduleUpdate(target, fromUserFocus = false, delayMs = 0L)
    }

    fun onFeaturedSpotlightUpdated(featured: ContentItem?, fallbackFirstRowItem: ContentItem?) {
        defaultSpotlightItem = featured ?: fallbackFirstRowItem
        if (!userBrowsingItem || currentItem == null) {
            scheduleUpdate(defaultSpotlightItem, fromUserFocus = false, delayMs = 0L)
        }
    }

    // History can change while focus is on the dock. Update playback without
    // requesting focus, starting a transition or dropping the artwork's Glide owner.
    fun updateResumeItems(items: List<ContentItem>) {
        resumeItems = items
        val selected = currentItem ?: return
        val updated = selected.withLatestPosition()
        if (updated === selected) return
        currentItem = updated
        if (debounceJob?.isActive != true) bindPlaybackAction(updated)
    }

    private fun ContentItem.withLatestPosition(): ContentItem {
        val resume = resumeItems.firstOrNull { it.type == type && it.id == id }
        if (progress == resume?.progress && savedPosition == resume?.savedPosition) return this
        return copy(progress = resume?.progress, savedPosition = resume?.savedPosition)
    }

    fun onContentFocused(item: ContentItem) {
        userBrowsingItem = true
        scheduleUpdate(item, fromUserFocus = true, delayMs = if (shouldUseReducedStartupVisuals()) 165L else 75L)
    }

    override fun onResume(owner: LifecycleOwner) {
        if (binding.btnSpotlightPill.isVisible && currentItem != null) {
            startDriftIfAppropriate(currentItem?.type)
        }
    }

    override fun onPause(owner: LifecycleOwner) {
        debounceJob?.cancel()
        enrichJob?.cancel()
        stopDrift()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        debounceJob?.cancel()
        debounceJob = null
        enrichJob?.cancel()
        enrichJob = null
        stopDrift()
        releaseSpotlightArt()
    }

    private fun scheduleUpdate(selection: ContentItem?, fromUserFocus: Boolean, delayMs: Long) {
        val item = selection?.withLatestPosition()
        onArtwork?.invoke(item?.takeIf { appearance.decorative })
        if (!appearance.decorative || item == null || activity.resources.configuration.screenWidthDp < 560) {
            activeRequestSeq += 1L
            debounceJob?.cancel()
            enrichJob?.cancel()
            currentItem = null
            lastLoadedPosterUrl = null
            lastLoadedType = null
            stopDrift()
            releaseSpotlightArt()
            if (binding.btnSpotlightPill.isVisible) {
                binding.btnSpotlightPill.isVisible = false
                onFocusMapDirty()
            }
            return
        }

        val wasHidden = !binding.btnSpotlightPill.isVisible
        if (wasHidden) {
            binding.btnSpotlightPill.isVisible = true
            onFocusMapDirty()
        }

        val previous = currentItem
        val sameIdentity = previous != null &&
            previous.id == item.id &&
            previous.type == item.type &&
            previous.progress == item.progress &&
            previous.savedPosition == item.savedPosition &&
            previous.title == item.title &&
            previous.posterUrl == item.posterUrl &&
            !wasHidden
        if (sameIdentity) return

        currentItem = item
        val seq = ++activeRequestSeq
        debounceJob?.cancel()
        enrichJob?.cancel()
        if (delayMs <= 0L || wasHidden) {
            renderSpotlight(item, fromUserFocus, seq)
        } else {
            debounceJob = activity.lifecycleScope.launch {
                delay(delayMs)
                if (!activity.isFinishing && !activity.isDestroyed) {
                    currentItem?.let { renderSpotlight(it, fromUserFocus, seq) }
                }
            }
        }
    }

    private fun renderSpotlight(item: ContentItem, fromUserFocus: Boolean, seq: Long) {
        bindMetadata(item, fromUserFocus, animateText = !wasInitialBlank())
        loadPosterArtwork(item, seq)
        enrichMetadataIfNeeded(item, seq)
    }

    private fun wasInitialBlank(): Boolean = binding.spotlightTitle.text.isNullOrBlank()

    private fun bindMetadata(item: ContentItem, fromUserFocus: Boolean, animateText: Boolean) {
        binding.btnSpotlightPill.contentDescription =
            activity.getString(R.string.home_spotlight_prefix, item.title)

        binding.spotlightEyebrow.setText(
            if (fromUserFocus) R.string.spotlight_eyebrow_browsing else R.string.spotlight_eyebrow_featured
        )
        binding.spotlightTitle.text = item.title.ifBlank { activity.getString(R.string.unknown_title) }

        binding.spotlightTypeBadge.text = when (item.type) {
            ContentType.MOVIE -> activity.getString(R.string.spotlight_type_movie)
            ContentType.SERIES -> activity.getString(R.string.spotlight_type_series)
            ContentType.CHANNEL -> activity.getString(R.string.spotlight_type_live)
            ContentType.EPISODE -> activity.getString(R.string.spotlight_type_episode)
        }
        applyTypeBadgeStyle(item.type)

        val rating = item.rating
        if (rating != null && rating > 0.0) {
            binding.spotlightRatingBadge.isVisible = true
            binding.spotlightRatingText.text = String.format(Locale.ROOT, "%.1f", rating)
        } else {
            binding.spotlightRatingBadge.isVisible = false
        }

        val metaParts = buildMetaParts(item)
        if (metaParts.isNotEmpty()) {
            binding.spotlightMetaLine.text = metaParts.joinToString(" • ")
            binding.spotlightMetaLine.isVisible = true
        } else {
            binding.spotlightMetaLine.isVisible = false
        }

        val plotText = item.plot?.trim()?.takeIf { it.isNotBlank() }
        val showPlot = activity.resources.configuration.screenHeightDp >= 440 && plotText != null
        if (showPlot) {
            binding.spotlightPlot.text = plotText
            binding.spotlightPlot.isVisible = true
        } else {
            binding.spotlightPlot.isVisible = false
        }

        bindPlaybackAction(item)

        if (animateText && canAnimate()) {
            binding.spotlightMetaContainer.animate().cancel()
            binding.spotlightMetaContainer.alpha = 0.62f
            binding.spotlightMetaContainer.translationY = 10f * activity.resources.displayMetrics.density
            binding.spotlightMetaContainer.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        } else {
            binding.spotlightMetaContainer.animate().cancel()
            binding.spotlightMetaContainer.alpha = 1f
            binding.spotlightMetaContainer.translationY = 0f
        }
    }

    private fun bindPlaybackAction(item: ContentItem) {
        val progress = item.progress ?: 0
        val hasResume = progress in 1..94
        binding.spotlightProgress.isVisible = hasResume
        if (hasResume) {
            binding.spotlightProgress.progress = progress
        }

        binding.spotlightActionLabel.text = when {
            hasResume -> activity.getString(R.string.spotlight_cta_resume, progress)
            item.type == ContentType.SERIES -> activity.getString(R.string.spotlight_cta_details)
            item.type == ContentType.CHANNEL -> activity.getString(R.string.spotlight_cta_live)
            else -> activity.getString(R.string.spotlight_cta_watch)
        }
    }

    private fun buildMetaParts(item: ContentItem): List<String> {
        val parts = mutableListOf<String>()
        if (item.type == ContentType.EPISODE && item.seasonNumber != null && item.episodeNumber != null) {
            parts.add(
                activity.getString(
                    R.string.spotlight_season_episode_format,
                    item.seasonNumber,
                    item.episodeNumber
                )
            )
        }
        item.year?.trim()?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        item.duration?.trim()?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        item.genre?.split(",", "/", "|")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.take(2)
            ?.takeIf { it.isNotEmpty() }
            ?.let { parts.add(it.joinToString(", ")) }
        return parts
    }

    /** Receives the title whose artwork the spotlight is about to show (already enriched). */
    var onArtwork: ((ContentItem?) -> Unit)? = null

    private fun loadPosterArtwork(item: ContentItem, seq: Long) {
        val url = item.posterUrl?.takeIf { it.isNotBlank() }
        if (currentItem?.id == item.id && currentItem?.type == item.type) onArtwork?.invoke(item)
        if (url != null && url == lastLoadedPosterUrl && item.type == lastLoadedType && binding.spotlightArt.drawable != null) {
            startDriftIfAppropriate(item.type)
            return
        }

        if (!GlideHelper.isValidContextForGlide(activity)) return
        // Only the request still in flight is dropped; the art on screen keeps its owner.
        releaseGlideTarget(activeGlideTarget)
        activeGlideTarget = null

        if (url == null) {
            val fallback = PosterPlaceholderDrawable(item.title)
            applyArtWithTransition(fallback, item.type, null, owner = null)
            return
        }

        val targetWidth = binding.btnSpotlightPill.width.takeIf { it > 0 } ?: 420
        val targetHeight = binding.btnSpotlightPill.height.takeIf { it > 0 } ?: 620

        val compact = shouldUseReducedStartupVisuals()
        val target = object : CustomTarget<Drawable>(
            targetWidth.coerceIn(320, if (compact) 480 else 640),
            targetHeight.coerceIn(420, if (compact) 660 else 900)
        ) {
            override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                if (activeGlideTarget === this) activeGlideTarget = null
                if (seq != activeRequestSeq || activity.isFinishing || activity.isDestroyed) {
                    releaseGlideTarget(this)
                    return
                }
                applyArtWithTransition(resource, item.type, url, owner = this)
            }

            override fun onLoadFailed(errorDrawable: Drawable?) {
                if (activeGlideTarget === this) activeGlideTarget = null
                releaseGlideTarget(this)
                if (seq != activeRequestSeq || activity.isFinishing || activity.isDestroyed) return
                val fallback = PosterPlaceholderDrawable(item.title)
                applyArtWithTransition(fallback, item.type, null, owner = null)
            }

            // Glide cleared this target itself (for example when the activity is destroyed):
            // stop drawing its bitmap before it can be recycled.
            override fun onLoadCleared(placeholder: Drawable?) {
                if (shownGlideTarget === this) {
                    shownGlideTarget = null
                    binding.spotlightArt.setImageDrawable(null)
                    lastLoadedPosterUrl = null
                }
                if (fadingGlideTarget === this) {
                    fadingGlideTarget = null
                    binding.spotlightArtBack.animate().cancel()
                    binding.spotlightArtBack.setImageDrawable(null)
                }
            }
        }
        activeGlideTarget = target

        Glide.with(activity)
            .load(url)
            .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
            .into(target)
    }

    /** [owner] is the Glide target behind [drawable], or null for app resources. */
    private fun applyArtWithTransition(
        drawable: Drawable?,
        type: ContentType,
        loadedUrl: String?,
        owner: CustomTarget<Drawable>?
    ) {
        lastLoadedPosterUrl = loadedUrl
        lastLoadedType = type

        val isChannel = type == ContentType.CHANNEL
        val density = activity.resources.displayMetrics.density
        val padPx = if (isChannel) (24f * density).roundToInt() else 0

        val previousDrawable = binding.spotlightArt.drawable
        val previousOwner = shownGlideTarget
        // The back view stops drawing its old art here, so that art's owner can go.
        val oldFading = fadingGlideTarget
        if (canAnimate() && previousDrawable != null && previousDrawable !== drawable) {
            binding.spotlightArtBack.scaleType = binding.spotlightArt.scaleType
            binding.spotlightArtBack.setPadding(
                binding.spotlightArt.paddingLeft,
                binding.spotlightArt.paddingTop,
                binding.spotlightArt.paddingRight,
                binding.spotlightArt.paddingBottom
            )
            binding.spotlightArtBack.animate().cancel()
            binding.spotlightArtBack.setImageDrawable(previousDrawable)
            fadingGlideTarget = previousOwner
            binding.spotlightArtBack.alpha = 1f
            binding.spotlightArtBack.animate()
                .alpha(0f)
                .setDuration(260L)
                .withEndAction {
                    binding.spotlightArtBack.setImageDrawable(null)
                    val faded = fadingGlideTarget
                    fadingGlideTarget = null
                    releaseGlideTarget(faded)
                }
                .start()
        } else {
            binding.spotlightArtBack.animate().cancel()
            binding.spotlightArtBack.alpha = 0f
            binding.spotlightArtBack.setImageDrawable(null)
            fadingGlideTarget = null
            if (previousOwner !== owner) releaseGlideTarget(previousOwner)
        }
        if (oldFading !== fadingGlideTarget && oldFading !== owner) releaseGlideTarget(oldFading)

        stopDrift()
        binding.spotlightArt.animate().cancel()
        binding.spotlightArt.scaleType = if (isChannel) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        binding.spotlightArt.setPadding(padPx, padPx, padPx, padPx)
        binding.spotlightArt.setImageDrawable(drawable)
        shownGlideTarget = owner

        if (canAnimate()) {
            val startScale = if (isChannel) 0.94f else 1.07f
            binding.spotlightArt.alpha = 0f
            binding.spotlightArt.scaleX = startScale
            binding.spotlightArt.scaleY = startScale
            binding.spotlightArt.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator(1.5f))
                .withEndAction { startDriftIfAppropriate(type) }
                .start()
        } else {
            binding.spotlightArt.alpha = 1f
            binding.spotlightArt.scaleX = 1f
            binding.spotlightArt.scaleY = 1f
        }
    }

    private fun startDriftIfAppropriate(type: ContentType?) {
        if (!canAnimate() || type == ContentType.CHANNEL || type == null) return
        // The endless zoom redraws the artwork every frame; low-tier TVs need an idle screen.
        if (com.mo.moplayer.util.DevicePerformance.isLow(activity)) return
        stopDrift()
        driftAnimator = ValueAnimator.ofFloat(1.0f, 1.055f).apply {
            duration = 14_000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val s = anim.animatedValue as Float
                binding.spotlightArt.scaleX = s
                binding.spotlightArt.scaleY = s
            }
            start()
        }
    }

    private fun stopDrift() {
        driftAnimator?.cancel()
        driftAnimator = null
    }

    private fun enrichMetadataIfNeeded(item: ContentItem, seq: Long) {
        enrichJob?.cancel()
        val needsEnrich = item.plot.isNullOrBlank() ||
            (item.year.isNullOrBlank() && item.genre.isNullOrBlank()) ||
            item.rating == null
        if (!needsEnrich || item.type == ContentType.CHANNEL) return

        enrichJob = activity.lifecycleScope.launch {
            if (userBrowsingItem && shouldUseReducedStartupVisuals()) delay(300L)
            val enriched: ContentItem = when (item.type) {
                ContentType.MOVIE -> {
                    val movie = repository.getMovieById(item.id) ?: return@launch
                    item.copy(
                        rating = item.rating ?: movie.rating,
                        year = item.year ?: movie.year?.takeIf { it.isNotBlank() }
                            ?: movie.releaseDate?.take(4)?.takeIf { it.isNotBlank() },
                        genre = item.genre ?: movie.genre?.takeIf { it.isNotBlank() },
                        plot = item.plot ?: movie.plot?.takeIf { it.isNotBlank() },
                        duration = item.duration ?: movie.duration?.takeIf { it.isNotBlank() },
                        posterUrl = item.posterUrl?.takeIf { it.isNotBlank() } ?: movie.streamIcon
                    )
                }
                ContentType.SERIES, ContentType.EPISODE -> {
                    val seriesId = if (item.type == ContentType.EPISODE) item.seriesId ?: item.id else item.id
                    val series = repository.getSeriesById(seriesId) ?: return@launch
                    item.copy(
                        rating = item.rating ?: series.rating,
                        year = item.year ?: series.releaseDate?.take(4)?.takeIf { it.isNotBlank() },
                        genre = item.genre ?: series.genre?.takeIf { it.isNotBlank() },
                        plot = item.plot ?: series.plot?.takeIf { it.isNotBlank() },
                        posterUrl = item.posterUrl?.takeIf { it.isNotBlank() } ?: series.cover
                    )
                }
                ContentType.CHANNEL -> return@launch
            }

            if (seq != activeRequestSeq || activity.isFinishing || activity.isDestroyed) return@launch
            val latest = enriched.withLatestPosition()
            currentItem = latest
            bindMetadata(latest, fromUserFocus = userBrowsingItem, animateText = false)
            if (lastLoadedPosterUrl.isNullOrBlank() && !enriched.posterUrl.isNullOrBlank()) {
                loadPosterArtwork(latest, seq)
            }
        }
    }

    /**
     * Returns a target's bitmap to Glide. Posted because Glide forbids clearing a request from
     * inside its own callbacks; by then no view draws the target's drawable.
     */
    private fun releaseGlideTarget(target: CustomTarget<Drawable>?) {
        target ?: return
        binding.root.post {
            if (GlideHelper.isValidContextForGlide(activity)) Glide.with(activity).clear(target)
        }
    }

    /** Takes the art off both views first, then releases every target behind it. */
    private fun releaseSpotlightArt() {
        binding.spotlightArtBack.animate().cancel()
        binding.spotlightArtBack.setImageDrawable(null)
        binding.spotlightArt.setImageDrawable(null)
        val targets = listOf(activeGlideTarget, shownGlideTarget, fadingGlideTarget)
        activeGlideTarget = null
        shownGlideTarget = null
        fadingGlideTarget = null
        targets.forEach(::releaseGlideTarget)
    }

    private fun applyTypeBadgeStyle(type: ContentType) {
        val bg = binding.spotlightTypeBadge.background?.mutate() as? GradientDrawable
        when (type) {
            ContentType.CHANNEL -> {
                val liveTint = ContextCompat.getColor(activity, R.color.accent_red)
                binding.spotlightTypeBadge.setTextColor(ColorUtils.blendARGB(liveTint, Color.WHITE, 0.65f))
                bg?.setStroke((1f * activity.resources.displayMetrics.density).roundToInt(), ColorUtils.setAlphaComponent(liveTint, 0x90))
            }
            ContentType.SERIES -> {
                val seriesBase = ContextCompat.getColor(activity, R.color.accent_violet)
                val tint = ColorUtils.blendARGB(accentColor, seriesBase, 0.5f)
                binding.spotlightTypeBadge.setTextColor(ColorUtils.blendARGB(tint, Color.WHITE, 0.35f))
                bg?.setStroke((1f * activity.resources.displayMetrics.density).roundToInt(), ColorUtils.setAlphaComponent(tint, 0x80))
            }
            ContentType.MOVIE, ContentType.EPISODE -> {
                val highlight = ColorUtils.blendARGB(accentColor, Color.WHITE, 0.4f)
                binding.spotlightTypeBadge.setTextColor(highlight)
                bg?.setStroke((1f * activity.resources.displayMetrics.density).roundToInt(), ColorUtils.setAlphaComponent(accentColor, 0x80))
            }
        }
    }

    private fun applyFocusStrokeColor(color: Int) {
        val ringDrawable = binding.spotlightFocusRing.background?.mutate() as? GradientDrawable
        val density = activity.resources.displayMetrics.density
        val widthPx = (2.5f * density).roundToInt().coerceAtLeast(2)
        ringDrawable?.setStroke(widthPx, ColorUtils.blendARGB(color, Color.WHITE, 0.25f))
        ringDrawable?.cornerRadius = appearance.panelCornerDp * density
    }

    private var spotlightSurfaceKey: Pair<ClassicAppearance, Int>? = null

    /** The spotlight card is the look's signature surface: its gradient, corner and edge. */
    private fun applySpotlightSurface() {
        val key = appearance to accentColor
        if (spotlightSurfaceKey == key) return
        spotlightSurfaceKey = key
        val look = appearance
        val density = activity.resources.displayMetrics.density
        val lit = ColorUtils.blendARGB(look.surface, accentColor, look.accentTintStrength * 1.5f)
        val billboard = look.homeStyle == com.mo.moplayer.ui.common.design.HomeStyle.BILLBOARD
        // Billboard looks: the stage already shows the title, so the card turns to clear glass.
        binding.spotlightArt.visibility = if (billboard) View.INVISIBLE else View.VISIBLE
        binding.spotlightArtBack.visibility = if (billboard) View.INVISIBLE else View.VISIBLE
        val colors = if (billboard) intArrayOf(
            ColorUtils.setAlphaComponent(look.background, 0x14),
            ColorUtils.setAlphaComponent(look.background, 0x40),
            ColorUtils.setAlphaComponent(look.background, 0x99)
        ) else intArrayOf(
            ColorUtils.setAlphaComponent(ColorUtils.blendARGB(look.background, lit, 0.62f), 0xEB),
            ColorUtils.setAlphaComponent(ColorUtils.blendARGB(look.background, lit, 0.24f), 0xF0),
            ColorUtils.setAlphaComponent(look.background, 0xF5)
        )
        val edge = ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(Color.WHITE, accentColor, 0.45f),
            (look.panelBorderAlpha * 200).roundToInt().coerceIn(24, 150)
        )
        binding.btnSpotlightPill.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = look.panelCornerDp * density
            setStroke(density.roundToInt().coerceAtLeast(1), edge)
        }
        applyFocusStrokeColor(accentColor)
    }

    private fun canAnimate(): Boolean {
        if (!animationsEnabled || shouldUseReducedStartupVisuals()) return false
        return Settings.Global.getFloat(
            activity.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) > 0f
    }
}
