package com.mo.moplayer.ui.settings.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.mo.moplayer.R
import com.mo.moplayer.ui.common.design.ClassicAppearance
import com.mo.moplayer.ui.settings.SettingsActivity
import com.mo.moplayer.util.FocusStyleHelper

class SettingsCategoryAdapter(
    private val onCategoryClick: (SettingsActivity.SettingsCategory) -> Unit
) : ListAdapter<SettingsActivity.SettingsCategory, SettingsCategoryAdapter.CategoryViewHolder>(CategoryDiffCallback()) {

    init { setHasStableIds(true) }

    override fun getItemId(position: Int): Long = getItem(position).id.hashCode().toLong()

    private var selectedId: String = "server"
    private var accentColor: Int? = null
    private var appearance: ClassicAppearance = ClassicAppearance.LIVING

    fun updateAccentColor(color: Int) {
        updateTheme(color, appearance)
    }

    fun updateTheme(color: Int, appearance: ClassicAppearance) {
        if (accentColor == color && this.appearance == appearance) return
        accentColor = color
        this.appearance = appearance
        notifyItemRangeChanged(0, itemCount, "theme")
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CategoryViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_settings_category, parent, false)
        return CategoryViewHolder(view)
    }

    override fun onBindViewHolder(holder: CategoryViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    fun setSelectedCategory(id: String) {
        if (selectedId == id) return
        val oldId = selectedId
        selectedId = id

        currentList.forEachIndexed { index, category ->
            if (category.id == oldId || category.id == id) {
                notifyItemChanged(index, "selection")
            }
        }
    }

    inner class CategoryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tvCategoryName)
        private val icon: android.widget.ImageView = itemView.findViewById(R.id.categoryIcon)
        private val indicator: View = itemView.findViewById(R.id.selectionIndicator)

        fun bind(category: SettingsActivity.SettingsCategory) {
            tvName.text = category.name

            val isSelected = category.id == selectedId
            itemView.isSelected = isSelected

            val resolvedAccent = accentColor ?: ContextCompat.getColor(itemView.context, R.color.living_focus)
            val savedLeft = itemView.paddingLeft
            val savedTop = itemView.paddingTop
            val savedRight = itemView.paddingRight
            val savedBottom = itemView.paddingBottom
            itemView.background = FocusStyleHelper.createLivingControl(itemView.context, resolvedAccent, appearance)
            itemView.setPadding(savedLeft, savedTop, savedRight, savedBottom)

            val labelColor = ContextCompat.getColor(
                itemView.context,
                if (isSelected) R.color.htc_text_primary else R.color.htc_text_secondary
            )
            val iconColor = if (isSelected) {
                resolvedAccent
            } else {
                ContextCompat.getColor(itemView.context, R.color.htc_text_secondary)
            }
            icon.setImageResource(category.iconRes)

            indicator.background = FocusStyleHelper.createSelectionIndicator(resolvedAccent)
            indicator.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE

            itemView.setOnClickListener {
                onCategoryClick(category)
            }

            // The marker belongs to the open section. The bright outline and label
            // belong to the remote cursor. Neither changes the other.
            fun highlight(focused: Boolean) {
                val foreground = if (focused) android.graphics.Color.WHITE else labelColor
                tvName.setTextColor(foreground)
                icon.setColorFilter(if (focused) foreground else iconColor)
                tvName.alpha = if (focused || isSelected) 1f else 0.94f
            }
            itemView.setOnFocusChangeListener { _, hasFocus -> highlight(hasFocus) }
            highlight(itemView.hasFocus())
        }
    }

    class CategoryDiffCallback : DiffUtil.ItemCallback<SettingsActivity.SettingsCategory>() {
        override fun areItemsTheSame(
            oldItem: SettingsActivity.SettingsCategory,
            newItem: SettingsActivity.SettingsCategory
        ): Boolean = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: SettingsActivity.SettingsCategory,
            newItem: SettingsActivity.SettingsCategory
        ): Boolean = oldItem == newItem
    }
}
