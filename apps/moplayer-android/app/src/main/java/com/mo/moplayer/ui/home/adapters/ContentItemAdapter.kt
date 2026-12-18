package com.mo.moplayer.ui.home.adapters

import com.mo.moplayer.ui.common.PosterPlaceholderDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.mo.moplayer.ui.common.design.highlight
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.mo.moplayer.R
import com.mo.moplayer.databinding.ItemHomeCompactCardBinding
import com.mo.moplayer.ui.common.RemoteShortcutManager
import com.mo.moplayer.ui.common.focus.LiquidFocusDelegate
import com.mo.moplayer.ui.home.ContentItem
import com.mo.moplayer.util.GlideHelper
import com.mo.moplayer.util.ThemeManager
import com.mo.moplayer.util.TvUiPreferences
import kotlin.math.roundToInt

/** Small, stable Home cards. Library grids retain their full portrait posters. */
class ContentItemAdapter(
    private val onItemClick: (ContentItem) -> Unit,
    private val onItemFocused: (ContentItem) -> Unit,
    private val onItemLongPress: ((ContentItem) -> Unit)? = null,
    private val onFavoriteShortcut: ((ContentItem) -> Unit)? = null,
    private val themeManager: ThemeManager,
    private val tvUiPreferences: TvUiPreferences,
) : ListAdapter<ContentItem, ContentItemAdapter.ItemViewHolder>(ItemDiffCallback()) {
    private var recyclerView: RecyclerView? = null
    private var animationsEnabled = true
    private var posterSize = TvUiPreferences.PosterSize.MEDIUM
    private var cardHeightPx = 0

    fun updateCardHeight(height: Int) {
        if (height <= 0 || cardHeightPx == height) return
        cardHeightPx = height
        visibleHolders { it.applyMetrics() }
    }

    init { setHasStableIds(true) }

    override fun getItemId(position: Int): Long {
        val item = getItem(position)
        return (item.type.name + ":" + item.id).fold(-3750763034362895579L) { hash, char ->
            (hash xor char.code.toLong()) * 1099511628211L
        }
    }

    // A compact holder must never be recycled into a portrait Movie/Series adapter.
    override fun getItemViewType(position: Int) = com.mo.moplayer.util.RecyclerViewOptimizer.VIEW_TYPE_HOME_COMPACT_CARD
    override fun onAttachedToRecyclerView(view: RecyclerView) { super.onAttachedToRecyclerView(view); recyclerView = view }
    override fun onDetachedFromRecyclerView(view: RecyclerView) { recyclerView = null; super.onDetachedFromRecyclerView(view) }
    override fun onCreateViewHolder(parent: ViewGroup, type: Int) = ItemViewHolder(
        ItemHomeCompactCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    override fun onBindViewHolder(holder: ItemViewHolder, position: Int) = holder.bind(getItem(position), position)
    override fun onViewRecycled(holder: ItemViewHolder) { holder.recycle(); super.onViewRecycled(holder) }

    fun updateThemeColor(color: Int) = visibleHolders { it.updateFocusColors(color) }
    fun updateAppearance() = visibleHolders { it.applyAppearance(); it.updateFocusColors(themeManager.currentAccentColor.value) }
    fun updateUiPreferences(newPosterSize: TvUiPreferences.PosterSize, newAnimationsEnabled: Boolean) {
        if (posterSize == newPosterSize && animationsEnabled == newAnimationsEnabled) return
        posterSize = newPosterSize
        animationsEnabled = newAnimationsEnabled
        visibleHolders { it.applyMetrics(); it.applyFocus(it.itemView.hasFocus(), false) }
    }

    private fun visibleHolders(action: (ItemViewHolder) -> Unit) {
        recyclerView?.let { view ->
            for (index in 0 until view.childCount) (view.getChildViewHolder(view.getChildAt(index)) as? ItemViewHolder)?.let(action)
        }
    }

    inner class ItemViewHolder(private val binding: ItemHomeCompactCardBinding) : RecyclerView.ViewHolder(binding.root) {
        private val density = binding.root.resources.displayMetrics.density
        private var boundPoster: String? = null
        private var boundId: String? = null
        private var shortcut: RemoteShortcutManager? = null
        private var lastAppliedHeightPx = -1
        private var lastAppliedPosterSize: TvUiPreferences.PosterSize? = null
        private var lastStrokeColor = Int.MIN_VALUE
        private var lastStrokeWidth = -1
        private var lastProgressTintColor = Int.MIN_VALUE
        private var lastAppearance: com.mo.moplayer.ui.common.design.ClassicAppearance? = null

        /** Card fill, corner and resting edge come from the look, so each theme reads differently. */
        fun applyAppearance() {
            val look = themeManager.appearance.value
            if (look == lastAppearance) return
            lastAppearance = look
            lastStrokeColor = Int.MIN_VALUE
            // Keep text contrast over a bright sky: never let the fill drop below ~90% opacity.
            val alpha = maxOf(android.graphics.Color.alpha(look.cardBackground), 0xE6)
            binding.root.setCardBackgroundColor(ColorUtils.setAlphaComponent(look.cardBackground, alpha))
            binding.root.radius = (look.panelCornerDp * 0.7f).coerceIn(6f, 18f) * density
        }

        fun bind(item: ContentItem, @Suppress("UNUSED_PARAMETER") position: Int) {
            applyMetrics()
            applyAppearance()
            binding.tvTitle.text = item.title.ifBlank { binding.root.context.getString(R.string.unknown_title) }
            val progress = item.progress ?: 0
            binding.progressWatch.visibility = if (progress in 1..94) View.VISIBLE else View.GONE
            binding.progressWatch.progress = progress
            binding.tvCardInfo.text = compactInfo(item)
            updateCaption()
            // A watch-progress/rating update must not clear and reload the same poster.
            if (boundId != item.id || boundPoster != item.posterUrl) {
                boundId = item.id
                boundPoster = item.posterUrl
                if (GlideHelper.isValidContextForGlide(binding.ivPoster.context)) {
                    Glide.with(binding.ivPoster).clear(binding.ivPoster)
                    val width = (112 * density).roundToInt().coerceIn(112, 320)
                    val placeholder = PosterPlaceholderDrawable(item.title)
                    Glide.with(binding.ivPoster).load(item.posterUrl)
                        .override(width, width * 3 / 2).centerCrop().dontAnimate()
                        .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                        .placeholder(placeholder)
                        .error(placeholder)
                        .into(binding.ivPoster)
                }
            }
            shortcut?.reset()
            shortcut = RemoteShortcutManager(
                onShortOk = { onItemClick(item) }, onTripleOk = { onFavoriteShortcut?.invoke(item) },
                onLongOk = { onItemLongPress?.invoke(item) })
            binding.root.setOnClickListener { onItemClick(item) }
            binding.root.setOnKeyListener { _, code, event ->
                val horizontal = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                val rtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
                val towardEnd = code == if (rtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                val position = bindingAdapterPosition
                if (horizontal && position != RecyclerView.NO_POSITION &&
                    ((towardEnd && position == itemCount - 1) || (!towardEnd && position == 0))) {
                    // At the rail edges, keep focus on the card instead of jumping to the dock.
                    true
                } else if (code == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN) {
                    onItemLongPress?.invoke(item); true
                } else shortcut?.onKeyEvent(code, event) == true
            }
            binding.root.setOnFocusChangeListener { _, focused ->
                if (focused) onItemFocused(item)
                applyFocus(focused, animationsEnabled)
            }
            applyFocus(binding.root.hasFocus(), false)
        }

        private fun compactInfo(item: ContentItem): String {
            val context = binding.root.context
            val progress = item.progress ?: 0
            if (progress in 1..94) return context.getString(R.string.spotlight_cta_resume, progress)
            val season = item.seasonNumber
            val episode = item.episodeNumber
            if (season != null && episode != null) {
                return context.getString(R.string.series_season_episode_short_format, season, episode)
            }
            val year = item.year?.takeIf { it.length == 4 && it.all(Char::isDigit) }
            val rating = item.rating?.takeIf { it > 0 && it <= 10 }
                ?.let { "★ " + (it * 10).roundToInt() / 10.0 }
            return when {
                year != null && rating != null -> "$year  ·  $rating"
                else -> year ?: rating.orEmpty()
            }
        }

        /** Keep the title intact on short shelves and when the user enlarges text. */
        private fun updateCaption() {
            val height = lastAppliedHeightPx
            val caption = binding.captionBlock
            val title = binding.tvTitle
            val info = binding.tvCardInfo
            val capacity = height - caption.paddingTop - caption.paddingBottom
            title.maxLines = if (capacity >= title.lineHeight * 2) 2 else 1
            val available = binding.root.layoutParams.width - binding.ivPoster.layoutParams.width -
                caption.paddingLeft - caption.paddingRight
            val showInfo = info.text.isNotEmpty() && height < 96 * density &&
                capacity >= title.lineHeight + info.lineHeight + 4 * density &&
                (capacity >= title.lineHeight * 2 + info.lineHeight + 4 * density ||
                    title.paint.measureText(title.text.toString()) + 4 * density <= available)
            info.visibility = if (showInfo) View.VISIBLE else View.GONE
            binding.root.contentDescription = if (showInfo) "${title.text}, ${info.text}" else title.text
        }

        fun applyMetrics() {
            val heightPx = cardHeightPx.takeIf { it > 0 } ?: (72 * density).roundToInt()
            if (lastAppliedHeightPx == heightPx && lastAppliedPosterSize == posterSize) return
            lastAppliedHeightPx = heightPx
            lastAppliedPosterSize = posterSize
            val width = when (posterSize) {
                TvUiPreferences.PosterSize.SMALL -> 176
                TvUiPreferences.PosterSize.MEDIUM -> 192
                TvUiPreferences.PosterSize.LARGE -> 208
            }
            val posterLayout = heightPx >= 96 * density
            // Tall shelves are true 2:3 posters; the poster-size setting nudges their width.
            val posterRatio = when (posterSize) {
                TvUiPreferences.PosterSize.SMALL -> 0.62f
                TvUiPreferences.PosterSize.MEDIUM -> 0.667f
                TvUiPreferences.PosterSize.LARGE -> 0.72f
            }
            val widthPx = if (posterLayout) (heightPx * posterRatio).roundToInt() else (width * density).roundToInt()
            val cardParams = binding.root.layoutParams
            if (cardParams.width != widthPx || cardParams.height != heightPx) {
                cardParams.width = widthPx
                cardParams.height = heightPx
                binding.root.layoutParams = cardParams
            }
            val imageWidth = if (posterLayout) ViewGroup.LayoutParams.MATCH_PARENT else (heightPx * 2f / 3f).roundToInt()
            if (binding.ivPoster.layoutParams.width != imageWidth) {
                binding.ivPoster.layoutParams = binding.ivPoster.layoutParams.apply { this.width = imageWidth }
            }
            val titleParams = binding.captionBlock.layoutParams as FrameLayout.LayoutParams
            val start = if (posterLayout) 0 else imageWidth
            val gravity = if (posterLayout) Gravity.BOTTOM else Gravity.CENTER_VERTICAL
            if (titleParams.marginStart != start || titleParams.gravity != gravity) {
                titleParams.marginStart = start
                titleParams.gravity = gravity
                binding.captionBlock.layoutParams = titleParams
                binding.captionBlock.setBackgroundResource(if (posterLayout) R.drawable.living_caption else 0)
                lastStrokeColor = Int.MIN_VALUE
            }
            val verticalPad = if (heightPx < (56 * density).roundToInt()) (3 * density).roundToInt() else (6 * density).roundToInt()
            val horizontalPad = (10 * density).roundToInt()
            if (binding.captionBlock.paddingLeft != horizontalPad || binding.captionBlock.paddingTop != verticalPad) {
                binding.captionBlock.setPadding(horizontalPad, verticalPad, horizontalPad, verticalPad)
            }
            binding.tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (posterSize == TvUiPreferences.PosterSize.LARGE) 13.5f else 13f)
            updateCaption()
        }

        fun applyFocus(focused: Boolean, animate: Boolean) {
            updateFocusColors(themeManager.currentAccentColor.value)
            if (animate) LiquidFocusDelegate.animateCardFocus(binding.root, focused)
            else {
                binding.root.animate().cancel()
                binding.root.alpha = 1f
                binding.root.scaleX = 1f; binding.root.scaleY = 1f; binding.root.translationY = 0f
                binding.root.rotationX = 0f
                binding.root.rotationY = 0f
                binding.root.elevation = 0f
            }
        }

        fun updateFocusColors(color: Int) {
            val focused = binding.root.hasFocus()
            val restingAlpha = (themeManager.appearance.value.panelBorderAlpha * 160).roundToInt().coerceIn(24, 110)
            val tone = themeManager.appearance.value.highlight(color)
            val targetStrokeColor = if (focused) ColorUtils.blendARGB(tone, android.graphics.Color.WHITE, 0.75f)
                else ColorUtils.setAlphaComponent(tone, restingAlpha)
            val targetStrokeWidth = ((if (focused) 2.5f else 1f) * density).roundToInt()
            if (lastStrokeColor != targetStrokeColor) {
                lastStrokeColor = targetStrokeColor
                binding.root.strokeColor = targetStrokeColor
                val surface = themeManager.appearance.value.cardBackground
                val fill = ColorUtils.setAlphaComponent(surface, maxOf(android.graphics.Color.alpha(surface), 0xE6))
                val lightCaption = focused && binding.captionBlock.background == null
                binding.root.setCardBackgroundColor(when {
                    lightCaption -> ColorUtils.blendARGB(android.graphics.Color.WHITE, tone, 0.20f)
                    focused -> ColorUtils.blendARGB(fill, tone, 0.26f)
                    else -> fill
                })
                binding.tvCardInfo.setTextColor(if (lightCaption) 0xff243c55.toInt()
                    else ColorUtils.blendARGB(tone, android.graphics.Color.WHITE, 0.58f))
                binding.tvTitle.setTextColor(if (lightCaption) 0xff081525.toInt() else android.graphics.Color.WHITE)
            }
            if (lastStrokeWidth != targetStrokeWidth) {
                lastStrokeWidth = targetStrokeWidth
                binding.root.strokeWidth = targetStrokeWidth
            }
            if (lastProgressTintColor != color) {
                lastProgressTintColor = color
                binding.progressWatch.progressTintList = ColorStateList.valueOf(color)
            }
        }

        fun recycle() {
            shortcut?.reset(); shortcut = null
            boundId = null; boundPoster = null
            binding.root.animate().cancel()
            if (GlideHelper.isValidContextForGlide(binding.ivPoster.context)) Glide.with(binding.ivPoster).clear(binding.ivPoster)
        }
    }

    class ItemDiffCallback : DiffUtil.ItemCallback<ContentItem>() {
        override fun areItemsTheSame(old: ContentItem, new: ContentItem) = old.id == new.id && old.type == new.type
        override fun areContentsTheSame(old: ContentItem, new: ContentItem) = old == new
    }
}
