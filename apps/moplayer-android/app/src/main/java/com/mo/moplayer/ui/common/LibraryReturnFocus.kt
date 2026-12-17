package com.mo.moplayer.ui.common

import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.RecyclerView

/** One return to a visible poster. On Android 10 window focus may arrive before
 * RecyclerView has reattached its children, or in touch mode after leaving the TV app. */
internal class LibraryReturnFocus(private val keyAt: (Int) -> String?) {
    private data class Poster(val position: Int, val key: String, val remote: Boolean)
    private var saved: Poster? = null
    private var scheduled: Poster? = null

    fun remember(grid: RecyclerView) {
        cancel()
        val item = grid.findFocus()?.let(grid::findContainingItemView) ?: return
        val position = grid.getChildAdapterPosition(item)
        if (position == RecyclerView.NO_POSITION) return
        saved = Poster(position, keyAt(position) ?: return, !grid.isInTouchMode)
    }

    fun restore(grid: RecyclerView) {
        val poster = saved ?: return
        if (!grid.hasWindowFocus() || scheduled === poster) return
        scheduled = poster
        settle(grid, poster, 3)
    }

    private fun settle(grid: RecyclerView, poster: Poster, frames: Int) {
        // Only while the window settles. Any new touch, key or pause invalidates
        // this exact request, even if the viewer returns to the same title twice.
        grid.doOnPreDraw {
            if (saved !== poster) return@doOnPreDraw
            if (!grid.hasWindowFocus()) {
                scheduled = null
                return@doOnPreDraw
            }
            val item = grid.findViewHolderForAdapterPosition(poster.position)?.itemView
            if (item != null && item.isShown && !grid.hasPendingAdapterUpdates()) {
                if (keyAt(poster.position) != poster.key) {
                    cancel()
                    return@doOnPreDraw
                }
                if (!item.hasFocus()) {
                    if (poster.remote && grid.isInTouchMode) item.requestFocusFromTouch()
                    else item.requestFocus()
                }
            }
            if (frames > 1) settle(grid, poster, frames - 1) else cancel()
        }
        grid.postInvalidateOnAnimation()
    }

    fun cancel() {
        saved = null
        scheduled = null
    }
}
