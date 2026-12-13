package com.mo.moplayer.ui.livetv.adapters

import android.content.res.ColorStateList
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.mo.moplayer.R
import com.mo.moplayer.data.local.entity.CategoryEntity
import com.mo.moplayer.databinding.ItemGroupTivimateBinding
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.common.focus.LiquidFocusDelegate
import com.mo.moplayer.util.FocusStyleHelper

/**
 * Data class for group items, supporting "All" category
 */
data class GroupItem(
    val category: CategoryEntity?,
    val channelCount: Int = 0,
    val isAll: Boolean = category == null
) {
    val id: String get() = category?.categoryId ?: "all"
    val name: String get() = category?.name ?: ""
}

/**
 * TiviMate-style adapter for groups/categories with ClassicAppearance + live ThemeManager accent.
 */
class GroupAdapter(
    private val onGroupClick: (CategoryEntity?) -> Unit,
    private val onGroupFocused: (CategoryEntity?) -> Unit
) : ListAdapter<GroupItem, GroupAdapter.GroupViewHolder>(GroupDiffCallback()) {

    private var selectedGroupId: String? = null
    private var isUpdating = false
    private var pendingSelectedGroupId: String? = null
    private var accentColor: Int? = null
    private var appearance: ClassicAppearance = ClassicAppearance.LIVING
    private var recyclerView: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        this.recyclerView = null
    }

    fun updateTheme(color: Int, newAppearance: ClassicAppearance = appearance) {
        accentColor = color
        appearance = newAppearance
        recyclerView?.let { rv ->
            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i)
                val vh = rv.getChildViewHolder(child) as? GroupViewHolder ?: continue
                vh.applyThemeColors()
            }
        }
    }

    fun setSelectedGroupId(categoryId: String?) {
        if (isUpdating) {
            pendingSelectedGroupId = categoryId
            return
        }
        updateSelectedGroupInternal(categoryId)
    }

    private fun updateSelectedGroupInternal(categoryId: String?) {
        val oldId = selectedGroupId
        if (oldId == categoryId) return

        selectedGroupId = categoryId

        try {
            currentList.forEachIndexed { index, item ->
                if (index >= itemCount) return@forEachIndexed
                val catId = item.category?.categoryId
                if (catId == oldId || catId == categoryId ||
                    (item.isAll && (oldId == null || categoryId == null))
                ) {
                    notifyItemChanged(index)
                }
            }
        } catch (e: Exception) {
            Log.w("GroupAdapter", "Error notifying selected group change", e)
        }
    }

    fun submitGroupList(categories: List<CategoryEntity?>, channelCounts: Map<String?, Int> = emptyMap()) {
        try {
            val items = categories.map { category ->
                GroupItem(
                    category = category,
                    channelCount = channelCounts[category?.categoryId] ?: 0
                )
            }

            if (items != currentList) {
                isUpdating = true
                submitList(items) {
                    isUpdating = false
                    pendingSelectedGroupId?.let { id ->
                        updateSelectedGroupInternal(id)
                    }
                    pendingSelectedGroupId = null
                }
            }
        } catch (e: Exception) {
            Log.e("GroupAdapter", "Error submitting group list", e)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupViewHolder {
        val binding = ItemGroupTivimateBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return GroupViewHolder(binding)
    }

    override fun getItemViewType(position: Int): Int = VIEW_TYPE_LIVE_GROUP

    override fun onBindViewHolder(holder: GroupViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class GroupViewHolder(
        private val binding: ItemGroupTivimateBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var currentSelected: Boolean = false
        private var lastThemeAccent: Int? = null
        private var lastThemeAppearance: ClassicAppearance? = null
        private var lastThemeSelected: Boolean? = null
        private var lastFocusEffectAccent: Int? = null

        fun bind(item: GroupItem) {
            if (bindingAdapterPosition == RecyclerView.NO_POSITION) {
                return
            }

            try {
                val category = item.category
                val isAll = item.isAll
                val categoryId = category?.categoryId
                val isSelected = if (isAll) selectedGroupId == null else categoryId == selectedGroupId
                currentSelected = isSelected

                binding.tvGroupName.text = if (isAll) {
                    binding.root.context.getString(R.string.all_categories)
                } else {
                    category?.name ?: ""
                }

                if (item.channelCount > 0) {
                    binding.tvChannelCount.visibility = View.VISIBLE
                    binding.tvChannelCount.text = binding.root.context.resources.getQuantityString(
                        R.plurals.live_channel_count, item.channelCount, item.channelCount
                    )
                } else {
                    binding.tvChannelCount.visibility = View.GONE
                }

                val iconRes = getCategoryIcon(category?.name ?: "all")
                binding.ivGroupIcon.setImageResource(iconRes)

                binding.groupContainer.isSelected = isSelected
                binding.selectionIndicator.visibility = if (isSelected) View.VISIBLE else View.GONE

                applyThemeColors()

                binding.groupContainer.setOnClickListener {
                    onGroupClick(category)
                }

                binding.groupContainer.setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) {
                        onGroupFocused(category)
                    }
                    animateFocus(hasFocus, currentSelected)
                }
            } catch (e: Exception) {
                Log.e("GroupViewHolder", "Error binding group at position $bindingAdapterPosition", e)
            }
        }

        fun applyThemeColors(force: Boolean = false) {
            val context = binding.root.context
            val accent = accentColor ?: ContextCompat.getColor(context, R.color.liquid_accent_primary)
            val isSelected = currentSelected
            val hasFocus = binding.groupContainer.hasFocus()

            if (force || lastFocusEffectAccent != accent) {
                lastFocusEffectAccent = accent
                binding.selectionIndicator.background = FocusStyleHelper.createSelectionIndicator(accent)
                binding.focusBorder.background = FocusStyleHelper.createChannelFocusBorder(accent)
                binding.focusGlow.background = FocusStyleHelper.createChannelFocusGlow(accent)
            }

            if (force || lastThemeAccent != accent || lastThemeAppearance != appearance || lastThemeSelected != isSelected) {
                lastThemeAccent = accent
                lastThemeAppearance = appearance
                lastThemeSelected = isSelected
                if (isSelected) {
                    binding.groupContainer.background = FocusStyleHelper.createCardSurface(
                        context = context,
                        accentColor = ColorUtils.blendARGB(appearance.cardBackground, accent, 0.28f),
                        appearance = appearance,
                        cornerRadiusDp = 12f
                    ).apply {
                        setColor(ColorUtils.blendARGB(appearance.cardBackground, accent, 0.16f))
                    }
                    binding.tvGroupName.setTextColor(ContextCompat.getColor(context, R.color.liquid_text_primary))
                    binding.tvChannelCount.setTextColor(ContextCompat.getColor(context, R.color.liquid_text_secondary))
                    ImageViewCompat.setImageTintList(binding.ivGroupIcon, ColorStateList.valueOf(accent))
                } else {
                    binding.groupContainer.background = FocusStyleHelper.createCardSurface(
                        context = context,
                        accentColor = accent,
                        appearance = appearance,
                        cornerRadiusDp = 12f
                    )
                    binding.tvGroupName.setTextColor(ContextCompat.getColor(context, R.color.liquid_text_primary))
                    binding.tvChannelCount.setTextColor(ContextCompat.getColor(context, R.color.liquid_text_tertiary))
                    ImageViewCompat.setImageTintList(
                        binding.ivGroupIcon,
                        ColorStateList.valueOf(ContextCompat.getColor(context, R.color.liquid_text_primary))
                    )
                }
            }

            if (hasFocus) {
                binding.focusGlow.alpha = 0.8f
                binding.focusBorder.alpha = if (!isSelected) 1f else 0f
            }
        }

        private fun animateFocus(hasFocus: Boolean, isSelected: Boolean) {
            if (bindingAdapterPosition == RecyclerView.NO_POSITION) {
                return
            }

            try {
                if (hasFocus) {
                    val accent = accentColor ?: ContextCompat.getColor(binding.root.context, R.color.liquid_accent_primary)
                    if (lastFocusEffectAccent != accent) {
                        lastFocusEffectAccent = accent
                        binding.selectionIndicator.background = FocusStyleHelper.createSelectionIndicator(accent)
                        binding.focusBorder.background = FocusStyleHelper.createChannelFocusBorder(accent)
                        binding.focusGlow.background = FocusStyleHelper.createChannelFocusGlow(accent)
                    }
                }

                val glowAlpha = if (hasFocus) 0.8f else 0f
                val borderAlpha = if (hasFocus && !isSelected) 1f else 0f

                LiquidFocusDelegate.animateCardFocus(
                    target = binding.groupContainer,
                    hasFocus = hasFocus,
                    focusGlow = null,
                    focusRing = null,
                    focusedElevation = 10f,
                    restingElevation = 2f,
                    translationYFocused = 0f,
                    focusedScale = com.mo.moplayer.ui.common.design.LiquidGlassTokens.LIST_ROW_FOCUS_SCALE
                )

                binding.focusGlow.animate()
                    .alpha(glowAlpha)
                    .setDuration(180)
                    .start()

                binding.focusBorder.animate()
                    .alpha(borderAlpha)
                    .setDuration(180)
                    .start()
            } catch (e: Exception) {
                Log.e("GroupViewHolder", "Error animating focus at position $bindingAdapterPosition", e)
            }
        }

        private fun getCategoryIcon(categoryName: String): Int {
            val nameLower = categoryName.lowercase()
            return when {
                nameLower == "all" || nameLower.contains("الكل") -> R.drawable.ic_live_tv
                nameLower.contains("sport") || nameLower.contains("رياض") -> R.drawable.ic_sports
                nameLower.contains("movie") || nameLower.contains("أفلام") || nameLower.contains("افلام") -> R.drawable.ic_movie
                nameLower.contains("news") || nameLower.contains("أخبار") || nameLower.contains("اخبار") -> R.drawable.ic_news
                nameLower.contains("kids") || nameLower.contains("أطفال") || nameLower.contains("اطفال") -> R.drawable.ic_kids
                nameLower.contains("music") || nameLower.contains("موسيق") -> R.drawable.ic_music
                nameLower.contains("document") || nameLower.contains("وثائق") -> R.drawable.ic_documentary
                nameLower.contains("entertain") || nameLower.contains("ترفيه") -> R.drawable.ic_entertainment
                nameLower.contains("arab") || nameLower.contains("عرب") -> R.drawable.ic_arabic
                nameLower.contains("usa") || nameLower.contains("أمريك") || nameLower.contains("امريك") -> R.drawable.ic_usa
                nameLower.contains("uk") || nameLower.contains("بريطان") -> R.drawable.ic_uk
                nameLower.contains("fr") || nameLower.contains("فرنس") -> R.drawable.ic_france
                else -> R.drawable.ic_live_tv
            }
        }
    }

    class GroupDiffCallback : DiffUtil.ItemCallback<GroupItem>() {
        override fun areItemsTheSame(oldItem: GroupItem, newItem: GroupItem): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: GroupItem, newItem: GroupItem): Boolean {
            return oldItem == newItem
        }
    }

    companion object {
        private const val VIEW_TYPE_LIVE_GROUP = 102
    }
}
