package com.mo.moplayer.ui.common

import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** One return to a visible poster. On Android 10 window focus may arrive before
 * RecyclerView has reattached its children, or in touch mode after leaving the TV app. */
internal class LibraryReturnFocus(private val keyAt: (Int) -> String?) {
    private data class Poster(val position: Int, val key: String, val remote: Boolean)
    private var saved: Poster? = null
    private var scheduled: Poster? = null

    fun remember(grid: RecyclerView) {
        cancel()
        val cursor = (grid.layoutManager as? AutoFitGridLayoutManager)?.remotePosition(grid)
        val position = cursor ?: grid.findFocus()?.let(grid::findContainingItemView)
            ?.let(grid::getChildAdapterPosition) ?: return
        if (position == RecyclerView.NO_POSITION) return
        saved = Poster(position, keyAt(position) ?: return, cursor != null || !grid.isInTouchMode)
    }

    fun restore(grid: RecyclerView) {
        val poster = saved ?: return
        if (!grid.hasWindowFocus() || scheduled === poster) return
        scheduled = poster
        settle(grid, poster, 3)
    }

    private fun settle(grid: RecyclerView, poster: Poster, frames: Int, canReposition: Boolean = true) {
        // Only while the window settles. Any new touch, key or pause invalidates
        // this exact request, even if the viewer returns to the same title twice.
        grid.doOnPreDraw {
            if (saved !== poster) return@doOnPreDraw
            if (!grid.hasWindowFocus()) {
                scheduled = null
                return@doOnPreDraw
            }
            if (grid.isShown && !grid.hasPendingAdapterUpdates()) {
                if (poster.position >= (grid.adapter?.itemCount ?: 0) || keyAt(poster.position) != poster.key) {
                    cancel()
                    return@doOnPreDraw
                }
                val item = grid.findViewHolderForAdapterPosition(poster.position)?.itemView
                val layout = grid.layoutManager
                val clipped = item == null || item.bottom <= grid.paddingTop ||
                    item.top >= grid.height - grid.paddingBottom
                if (clipped && poster.remote && canReposition && layout is LinearLayoutManager) {
                    // A narrower window can move the selected title beyond the attached rows.
                    // Bring it back once and let the next layout attach its view before focusing.
                    layout.scrollToPositionWithOffset(poster.position, 0)
                    settle(grid, poster, 2, canReposition = false)
                    return@doOnPreDraw
                }
                if (item != null && item.isShown && !item.hasFocus()) {
                    if (poster.remote && grid.isInTouchMode) item.requestFocusFromTouch()
                    else item.requestFocus()
                }
            }
            if (frames > 1) settle(grid, poster, frames - 1, canReposition) else cancel()
        }
        grid.postInvalidateOnAnimation()
    }

    fun cancel() {
        saved = null
        scheduled = null
    }
}
