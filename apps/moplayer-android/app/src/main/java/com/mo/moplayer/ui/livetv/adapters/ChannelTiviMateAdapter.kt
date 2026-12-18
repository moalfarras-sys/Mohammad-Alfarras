package com.mo.moplayer.ui.livetv.adapters

import com.mo.moplayer.ui.common.design.ClassicControlStyle
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.mo.moplayer.R
import com.mo.moplayer.data.local.entity.ChannelEntity
import com.mo.moplayer.data.local.entity.EpgEntity
import com.mo.moplayer.databinding.ItemChannelTivimateBinding
import com.mo.moplayer.ui.common.RemoteShortcutManager
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.common.focus.LiquidFocusDelegate
import com.mo.moplayer.util.FocusStyleHelper

/**
 * Wrapper class that includes both channel data and its playing state.
 * This allows DiffUtil to detect playing state changes without manual notifications.
 */
data class ChannelItem(
    val channel: ChannelEntity,
    val isPlaying: Boolean
)

/**
 * TiviMate-style adapter for channels with inline Room EPG, quality badges, favorites,
 * and unified ClassicAppearance + ThemeManager accent support.
 */
class ChannelTiviMateAdapter(
    private val onChannelClick: (ChannelEntity) -> Unit,
    private val onChannelFocused: (ChannelEntity) -> Unit,
    private val onFavoriteClick: ((ChannelEntity) -> Unit)? = null,
    private val onChannelLongClick: ((ChannelEntity) -> Unit)? = null,
    private val themeManager: com.mo.moplayer.util.ThemeManager
) : ListAdapter<ChannelItem, ChannelTiviMateAdapter.ChannelViewHolder>(
    ChannelItemDiffCallback()
) {

    companion object {
        private const val PAYLOAD_PLAYING_STATE = "playing_state"
        private const val PAYLOAD_FAVORITE_STATE = "favorite_state"
        private const val PAYLOAD_EPG_STATE = "epg_state"
        private val QUALITY_REGEX = Regex("\\b(8K|4K|UHD|FHD|1080P|HEVC|H\\.?265|HD|720P)\\b", RegexOption.IGNORE_CASE)
    }

    private var favoriteIds: Set<String> = emptySet()
    private var epgByChannelId: Map<String, EpgEntity> = emptyMap()
    private var appearance: ClassicAppearance = ClassicAppearance.LIVING
    private var recyclerView: RecyclerView? = null

    init {
        setHasStableIds(true)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        this.recyclerView = null
    }

    fun updateAppearance(newAppearance: ClassicAppearance) {
        if (appearance == newAppearance) return
        appearance = newAppearance
        updateThemeColor(themeManager.currentAccentColor.value)
    }

    /**
     * Update theme colors for all visible items when theme or appearance changes.
     */
    fun updateThemeColor(color: Int) {
        recyclerView?.let { rv ->
            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i)
                val viewHolder = rv.getChildViewHolder(child)
                if (viewHolder is ChannelViewHolder) {
                    viewHolder.updateFocusColors(color)
                }
            }
        }
    }

    override fun getItemId(position: Int): Long {
        return getItem(position).channel.channelId.hashCode().toLong()
    }

    override fun getItemViewType(position: Int): Int =
        com.mo.moplayer.util.RecyclerViewOptimizer.VIEW_TYPE_CHANNEL

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelViewHolder {
        val binding = ItemChannelTivimateBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ChannelViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ChannelViewHolder, position: Int) {
        val item = getItem(position)
        holder.bind(item.channel, position, item.isPlaying)
    }

    override fun onViewRecycled(holder: ChannelViewHolder) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    override fun onBindViewHolder(holder: ChannelViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            super.onBindViewHolder(holder, position, payloads)
        } else {
            val item = getItem(position)
            payloads.forEach { payload ->
                when (payload) {
                    PAYLOAD_PLAYING_STATE -> holder.updatePlayingState(item.isPlaying)
                    PAYLOAD_FAVORITE_STATE -> holder.updateFavoriteState(favoriteIds.contains(item.channel.channelId))
                    PAYLOAD_EPG_STATE -> holder.updateEpgState(epgByChannelId[item.channel.channelId])
                }
            }
        }
    }

    /** [onCommitted] runs once the list is applied (ListAdapter diffs off the main thread). */
    fun submitListWithCurrentChannel(
        list: List<ChannelEntity>?,
        channelId: String?,
        onCommitted: (() -> Unit)? = null
    ) {
        try {
            val items = list?.map { channel ->
                ChannelItem(
                    channel = channel,
                    isPlaying = channel.channelId == channelId
                )
            }
            if (items != currentList) {
                submitList(items) { onCommitted?.invoke() }
            } else {
                onCommitted?.invoke()
            }
        } catch (e: Exception) {
            Log.e("ChannelAdapter", "Error submitting list", e)
        }
    }

    fun setFavorites(ids: Set<String>) {
        if (favoriteIds == ids) return
        val previous = favoriteIds
        favoriteIds = ids
        currentList.forEachIndexed { index, item ->
            val wasFavorite = previous.contains(item.channel.channelId)
            val isFavorite = ids.contains(item.channel.channelId)
            if (wasFavorite != isFavorite) {
                notifyItemChanged(index, PAYLOAD_FAVORITE_STATE)
            }
        }
    }

    fun setEpgPrograms(programs: Map<String, EpgEntity>) {
        if (epgByChannelId == programs) return
        val previous = epgByChannelId
        epgByChannelId = programs
        currentList.forEachIndexed { index, item ->
            val channelId = item.channel.channelId
            if (previous[channelId]?.id != programs[channelId]?.id) {
                notifyItemChanged(index, PAYLOAD_EPG_STATE)
            }
        }
    }

    private fun parseQualityLabel(name: String): String? {
        val match = QUALITY_REGEX.find(name)?.value?.uppercase() ?: return null
        return when (match) {
            "UHD" -> "4K"
            "1080P" -> "FHD"
            "720P" -> "HD"
            "H265", "H.265" -> "HEVC"
            else -> match
        }
    }

    inner class ChannelViewHolder(
        private val binding: ItemChannelTivimateBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        private var boundChannel: ChannelEntity? = null
        private val remoteShortcutManager = RemoteShortcutManager(
            onShortOk = { boundChannel?.let(onChannelClick) },
            onTripleOk = { boundChannel?.let { onFavoriteClick?.invoke(it) } },
            onLongOk = { boundChannel?.let { onChannelLongClick?.invoke(it) } },
            longPressThresholdMs = 3000L
        )
        private var lastFocusColor: Int? = null
        private var lastSurfaceAccent: Int? = null
        private var lastSurfaceAppearance: ClassicAppearance? = null
        private var lastIndicatorAccent: Int? = null
        private var lastEpgDotColor: Int? = null
        private var lastQualityLabel: String? = null
        private var lastQualityAccent: Int? = null
        private var lastFavState: Boolean? = null
        private var isCurrentlyPlaying: Boolean = false

        init {
            binding.channelContainer.setOnClickListener {
                boundChannel?.let(onChannelClick)
            }
            binding.channelContainer.setOnKeyListener { _, keyCode, event ->
                remoteShortcutManager.onKeyEvent(keyCode, event)
            }
            binding.channelContainer.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    boundChannel?.let(onChannelFocused)
                } else {
                    remoteShortcutManager.reset()
                }
                animateFocus(hasFocus, isCurrentlyPlaying)
            }
        }

        private fun rowTint(resting: Int): ColorStateList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed), intArrayOf()),
            intArrayOf(0xff10263d.toInt(), 0xff10263d.toInt(), resting)
        )

        private fun ensureContainerSurface(accentColor: Int) {
            if (lastSurfaceAccent == accentColor && lastSurfaceAppearance == appearance) return
            lastSurfaceAccent = accentColor
            lastSurfaceAppearance = appearance
            val style = ClassicControlStyle(appearance, accentColor)
            style.applyTo(binding.channelContainer)
            style.foreground(binding.tvChannelName)
            style.foreground(binding.tvEpgTitle)
        }

        private fun ensurePlayingIndicatorDrawable(accentColor: Int) {
            if (lastIndicatorAccent == accentColor) return
            lastIndicatorAccent = accentColor
            binding.playingIndicator.background = FocusStyleHelper.createSelectionIndicator(0xff46dfb2.toInt())
        }

        fun updatePlayingState(isPlaying: Boolean) {
            if (bindingAdapterPosition == RecyclerView.NO_POSITION) {
                return
            }
            isCurrentlyPlaying = isPlaying

            try {
                val accentColor = themeManager.currentAccentColor.value
                binding.nowPlayingIndicator.visibility = if (isPlaying) View.VISIBLE else View.GONE
                binding.playingIndicator.visibility = if (isPlaying) View.VISIBLE else View.GONE
                ensurePlayingIndicatorDrawable(accentColor)
                binding.channelContainer.isSelected = isPlaying
                binding.tvChannelNumber.setTextColor(rowTint(
                    if (isPlaying) 0xff69e5ca.toInt() else ContextCompat.getColor(binding.root.context, R.color.htc_text_secondary)
                ))
                if (!binding.channelContainer.hasFocus()) {
                    binding.focusGlow.alpha = if (isPlaying) 0.3f else 0f
                }
            } catch (e: Exception) {
                Log.e("ChannelViewHolder", "Error updating playing state at position $bindingAdapterPosition", e)
            }
        }

        fun updateEpgState(epg: EpgEntity?) {
            val accentColor = themeManager.currentAccentColor.value
            if (epg != null && epg.title.isNotBlank()) {
                binding.epgDot.visibility = View.VISIBLE
                binding.tvEpgTime.visibility = View.VISIBLE
                binding.tvEpgTitle.visibility = View.VISIBLE
                if (lastEpgDotColor != accentColor) {
                    lastEpgDotColor = accentColor
                    binding.epgDot.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(accentColor)
                    }
                    binding.tvEpgTime.setTextColor(rowTint(accentColor))
                }
                binding.tvEpgTime.text = epg.getStartTimeFormatted()
                binding.tvEpgTitle.text = epg.title
            } else {
                binding.epgDot.visibility = View.GONE
                binding.tvEpgTime.visibility = View.GONE
                binding.tvEpgTitle.visibility = View.GONE
            }
        }

        fun bind(channel: ChannelEntity, position: Int, isPlaying: Boolean) {
            if (bindingAdapterPosition == RecyclerView.NO_POSITION) {
                return
            }
            if (boundChannel?.channelId != channel.channelId) remoteShortcutManager.reset()
            boundChannel = channel
            isCurrentlyPlaying = isPlaying

            try {
                val context = binding.root.context
                val accentColor = themeManager.currentAccentColor.value
                val isFavorite = favoriteIds.contains(channel.channelId)

                binding.tvChannelNumber.text = (position + 1).toString()
                binding.tvChannelName.text = channel.name

                ensureContainerSurface(accentColor)

                if (!channel.streamIcon.isNullOrEmpty() && com.mo.moplayer.util.GlideHelper.isValidContextForGlide(context)) {
                    Glide.with(context)
                        .load(channel.streamIcon)
                        .override(96, 72)
                        .diskCacheStrategy(DiskCacheStrategy.DATA)
                        .dontAnimate()
                        .dontTransform()
                        .placeholder(R.drawable.ic_placeholder_channel)
                        .error(R.drawable.ic_placeholder_channel)
                        .centerInside()
                        .listener(object : RequestListener<android.graphics.drawable.Drawable> {
                            override fun onLoadFailed(
                                e: GlideException?,
                                model: Any?,
                                target: Target<android.graphics.drawable.Drawable>,
                                isFirstResource: Boolean
                            ): Boolean {
                                Log.d("ChannelThumb", "logo_load_failed id=${channel.channelId}")
                                return false
                            }

                            override fun onResourceReady(
                                resource: android.graphics.drawable.Drawable,
                                model: Any,
                                target: Target<android.graphics.drawable.Drawable>?,
                                dataSource: DataSource,
                                isFirstResource: Boolean
                            ): Boolean = false
                        })
                        .into(binding.ivChannelLogo)
                } else {
                    Glide.with(binding.ivChannelLogo.context.applicationContext).clear(binding.ivChannelLogo)
                    binding.ivChannelLogo.setImageResource(R.drawable.ic_placeholder_channel)
                }

                // Inline EPG from Room batch lookup
                updateEpgState(epgByChannelId[channel.channelId])

                // Smart quality badge parsed from channel name
                val quality = parseQualityLabel(channel.name)
                if (quality != null) {
                    binding.tvQuality.visibility = View.VISIBLE
                    if (lastQualityLabel != quality || lastQualityAccent != accentColor) {
                        lastQualityLabel = quality
                        lastQualityAccent = accentColor
                        binding.tvQuality.text = quality
                        val badgeColor = when (quality) {
                            "8K", "4K" -> ContextCompat.getColor(context, R.color.htc_accent_gold)
                            "FHD", "HEVC" -> accentColor
                            else -> ColorUtils.blendARGB(Color.WHITE, accentColor, 0.35f)
                        }
                        binding.tvQuality.setTextColor(rowTint(badgeColor))
                        binding.tvQuality.background = FocusStyleHelper.createBadgePill(
                            accentColor = badgeColor,
                            fillAlpha = 38,
                            strokeAlpha = 135,
                            cornerRadiusDp = 6f,
                            density = context.resources.displayMetrics.density
                        )
                    }
                } else {
                    binding.tvQuality.visibility = View.GONE
                }

                if (onFavoriteClick != null) {
                    binding.ivFavorite.visibility = View.VISIBLE
                    updateFavoriteState(isFavorite)
                    binding.ivFavorite.setOnClickListener {
                        onFavoriteClick.invoke(channel)
                    }
                } else {
                    binding.ivFavorite.visibility = View.GONE
                }

                binding.nowPlayingIndicator.visibility = if (isPlaying) View.VISIBLE else View.GONE
                binding.playingIndicator.visibility = if (isPlaying) View.VISIBLE else View.GONE
                ensurePlayingIndicatorDrawable(accentColor)
                binding.channelContainer.isSelected = isPlaying

                binding.tvChannelNumber.setTextColor(rowTint(
                    if (isPlaying) 0xff69e5ca.toInt() else ContextCompat.getColor(context, R.color.htc_text_secondary)
                ))

            } catch (e: Exception) {
                Log.e("ChannelViewHolder", "Error binding view at position $position", e)
            }
        }

        private fun animateFocus(hasFocus: Boolean, isPlaying: Boolean) {
            val glowAlpha = if (hasFocus) 0.32f else if (isPlaying) 0.15f else 0f
            val borderAlpha = if (hasFocus) 1f else 0f

            if (hasFocus) {
                val accentColor = themeManager.currentAccentColor.value
                if (lastFocusColor != accentColor) {
                    binding.focusBorder.background = FocusStyleHelper.createChannelFocusBorder(accentColor)
                    binding.focusGlow.background = FocusStyleHelper.createChannelFocusGlow(accentColor)
                    lastFocusColor = accentColor
                }
            }

            LiquidFocusDelegate.animateCardFocus(
                target = binding.channelContainer,
                hasFocus = hasFocus,
                focusGlow = null,
                focusRing = null,
                focusedElevation = 12f,
                restingElevation = 2f,
                translationYFocused = 0f,
                focusedScale = com.mo.moplayer.ui.common.design.LiquidGlassTokens.LIST_ROW_FOCUS_SCALE
            )

            // The ring follows the key immediately, including over the playing marker.
            binding.focusGlow.animate().cancel()
            binding.focusBorder.animate().cancel()
            binding.focusBorder.alpha = borderAlpha
            if (com.mo.moplayer.util.DevicePerformance.isLow(itemView.context)) {
                binding.focusGlow.alpha = glowAlpha
            } else {
                binding.focusGlow.animate().alpha(glowAlpha).setDuration(100).start()
            }
        }

        fun updateFocusColors(color: Int) {
            lastFocusColor = null
            lastSurfaceAccent = null
            lastIndicatorAccent = null
            lastEpgDotColor = null
            lastQualityAccent = null
            ensureContainerSurface(color)
            ensurePlayingIndicatorDrawable(color)
            if (isCurrentlyPlaying) {
                binding.tvChannelNumber.setTextColor(rowTint(0xff69e5ca.toInt()))
            }
            if (binding.tvEpgTime.visibility == View.VISIBLE) {
                lastEpgDotColor = color
                binding.tvEpgTime.setTextColor(rowTint(color))
                binding.epgDot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                }
            }
            if (binding.channelContainer.hasFocus()) {
                binding.focusBorder.background = FocusStyleHelper.createChannelFocusBorder(color)
                binding.focusGlow.background = FocusStyleHelper.createChannelFocusGlow(color)
                lastFocusColor = color
            }
        }

        fun recycle() {
            remoteShortcutManager.reset()
            boundChannel = null
            binding.channelContainer.animate().cancel()
            binding.focusGlow.animate().cancel()
            binding.focusBorder.animate().cancel()
            binding.channelContainer.scaleX = 1f
            binding.channelContainer.scaleY = 1f
            binding.channelContainer.translationX = 0f
            binding.channelContainer.translationY = 0f
            binding.focusGlow.alpha = 0f
            binding.focusBorder.alpha = 0f
            if (com.mo.moplayer.util.GlideHelper.isValidContextForGlide(binding.root.context)) {
                Glide.with(binding.root.context).clear(binding.ivChannelLogo)
            }
            binding.ivChannelLogo.setImageResource(R.drawable.ic_placeholder_channel)
        }

        fun updateFavoriteState(isFavorite: Boolean) {
            if (lastFavState == isFavorite) return
            lastFavState = isFavorite
            binding.ivFavorite.setImageResource(
                if (isFavorite) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border
            )
            val context = binding.root.context
            val tintColor = if (isFavorite) {
                ContextCompat.getColor(context, R.color.htc_error)
            } else {
                ContextCompat.getColor(context, R.color.htc_text_tertiary)
            }
            ImageViewCompat.setImageTintList(binding.ivFavorite, if (isFavorite) ColorStateList.valueOf(tintColor) else rowTint(tintColor))
        }
    }

    class ChannelItemDiffCallback : DiffUtil.ItemCallback<ChannelItem>() {
        override fun areItemsTheSame(oldItem: ChannelItem, newItem: ChannelItem): Boolean {
            return oldItem.channel.channelId == newItem.channel.channelId
        }

        override fun areContentsTheSame(oldItem: ChannelItem, newItem: ChannelItem): Boolean {
            return oldItem.channel == newItem.channel && oldItem.isPlaying == newItem.isPlaying
        }

        override fun getChangePayload(oldItem: ChannelItem, newItem: ChannelItem): Any? {
            if (oldItem.channel == newItem.channel && oldItem.isPlaying != newItem.isPlaying) {
                return PAYLOAD_PLAYING_STATE
            }
            return null
        }
    }
}
