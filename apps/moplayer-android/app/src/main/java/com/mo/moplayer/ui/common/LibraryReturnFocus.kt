package com.mo.moplayer.ui.common

import androidx.recyclerview.widget.RecyclerView

/** One return to a visible poster. Older Android versions can reset focus to
 * the category rail when the library gets its window back after playback. */
internal class LibraryReturnFocus(private val keyAt: (Int) -> String?) {
    private data class Poster(val position: Int, val key: String)
    private var saved: Poster? = null

    fun remember(grid: RecyclerView) {
        saved = null
        val item = grid.findFocus()?.let(grid::findContainingItemView) ?: return
        val position = grid.getChildAdapterPosition(item)
        if (position == RecyclerView.NO_POSITION) return
        saved = Poster(position, keyAt(position) ?: return)
    }

    fun restore(grid: RecyclerView) {
        val poster = saved ?: return
        if (!grid.hasWindowFocus()) return
        saved = null
        // A refresh may have replaced the item. Never scroll to an old index
        // or request focus on a different title occupying the same cell.
        val item = grid.findViewHolderForAdapterPosition(poster.position)?.itemView ?: return
        if (!item.hasFocus() && item.isShown && keyAt(poster.position) == poster.key) {
            item.requestFocus()
        }
    }

    fun cancel() {
        saved = null
    }
}
