package com.mo.moplayer.ui.common

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max

/**
 * GridLayoutManager that picks its column count from the RecyclerView's real width.
 *
 * Counting columns from the screen width breaks as soon as a side panel takes part of the screen
 * (cards overlap or get cut). Here the count is recalculated on every layout pass from the space
 * the grid actually has, so cards keep their size and the grid simply shows fewer columns.
 */
class AutoFitGridLayoutManager(
    context: Context,
    private var columnWidthPx: Int,
    private val minColumns: Int = 2,
    private val maxColumns: Int = 10
) : GridLayoutManager(context, max(1, minColumns)) {

    private var lastWidth = -1
    private var pendingFocus = RecyclerView.NO_POSITION
    private var lastFocusedPosition = RecyclerView.NO_POSITION
    private var categoryRail: RecyclerView? = null
    private var categoryFocusMode = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    private var categoryWasFocusable = false
    private var libraryGrid: RecyclerView? = null
    private var recoveriesLeft = 0
    private val restoreFocus = Runnable {
        val grid = libraryGrid ?: return@Runnable
        if (!grid.hasWindowFocus() || grid.layoutManager !== this || itemCount == 0) return@Runnable
        if (recoveriesLeft <= 0 || grid.isComputingLayout) return@Runnable
        if (pendingFocus != RecyclerView.NO_POSITION && grid.isLayoutRequested) return@Runnable
        recoveriesLeft--
        val target = (pendingFocus.takeIf { it != RecyclerView.NO_POSITION } ?: lastFocusedPosition)
            .coerceIn(0, itemCount - 1)
        if (focusVisiblePoster(target)) return@Runnable
        // Never initiate another scroll from a focus callback. After an adapter refresh the
        // old position can be outside the attached window, especially during fast key repeats.
        // Settle on the closest visible card in the same column instead of chasing stale rows.
        var closest = RecyclerView.NO_POSITION
        var distance = Int.MAX_VALUE
        for (i in 0 until childCount) {
            val child = getChildAt(i) ?: continue
            val position = grid.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION || !isVisiblePoster(child)) continue
            val score = kotlin.math.abs(position - target) +
                if (position % spanCount == target % spanCount) 0 else itemCount
            if (score < distance) {
                closest = position
                distance = score
            }
        }
        if (closest != RecyclerView.NO_POSITION) focusVisiblePoster(closest)
    }

    private val libraryFocusObserver = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
        val grid = libraryGrid ?: return@OnGlobalFocusChangeListener
        if (newFocus?.let(grid::findContainingItemView) == null) scheduleFocusRecovery(grid)
    }

    fun handleLibraryKey(grid: RecyclerView, categories: RecyclerView, keyCode: Int): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN) {
            releaseLibraryFocus()
            return false
        }
        val item = grid.findFocus()?.let(grid::findContainingItemView)
        val position = item?.let(grid::getChildAdapterPosition) ?: RecyclerView.NO_POSITION
        if (position != RecyclerView.NO_POSITION) {
            if (categoryRail == null) {
                categoryRail = categories
                categoryFocusMode = categories.descendantFocusability
                categoryWasFocusable = categories.isFocusable
                categories.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                categories.isFocusable = false
                libraryGrid = grid
                grid.viewTreeObserver.addOnGlobalFocusChangeListener(libraryFocusObserver)
            }
            lastFocusedPosition = position
        }
        if (libraryGrid !== grid) return false
        if (itemCount == 0) return true

        val from = (pendingFocus.takeIf { it != RecyclerView.NO_POSITION } ?: lastFocusedPosition)
            .coerceIn(0, itemCount - 1)

        val lastRow = (itemCount - 1) / spanCount
        val next = if (from / spanCount >= lastRow) from else (from + spanCount).coerceAtMost(itemCount - 1)
        recoveriesLeft = 3
        if (next == position && pendingFocus == RecyclerView.NO_POSITION) return true
        grid.stopScroll()
        grid.removeCallbacks(restoreFocus)
        pendingFocus = next
        if (focusVisiblePoster(next)) return true
        // Coalesce repeat events into one anchor per layout. Synchronous scrollBy here
        // lets RecyclerView recycle the cursor before the next row is attached.
        val mode = grid.descendantFocusability
        try {
            grid.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            grid.requestFocus()
        } finally {
            grid.descendantFocusability = mode
        }
        scrollToPositionWithOffset(next, 0)
        return true
    }

    override fun onRequestChildFocus(
        parent: RecyclerView, state: RecyclerView.State, child: View, focused: View?
    ): Boolean {
        // Down already positioned the row. A second smooth scroll could recycle
        // the focused view half-way through the following key press.
        return parent === libraryGrid || super.onRequestChildFocus(parent, state, child, focused)
    }

    private fun isVisiblePoster(poster: View): Boolean =
        poster.height > 0 && poster.bottom > paddingTop && poster.top < height - paddingBottom &&
            (poster.height > height - paddingTop - paddingBottom || (poster.top >= 0 && poster.bottom <= height))

    private fun focusVisiblePoster(position: Int): Boolean {
        val grid = libraryGrid ?: return false
        val poster = grid.findViewHolderForAdapterPosition(position)?.itemView ?: return false
        if (!isVisiblePoster(poster)) return false
        if (!poster.hasFocus() && !poster.requestFocus(View.FOCUS_DOWN)) return false
        lastFocusedPosition = position
        pendingFocus = RecyclerView.NO_POSITION
        return true
    }

    fun releaseLibraryFocus() {
        libraryGrid?.let { grid ->
            grid.removeCallbacks(restoreFocus)
            if (grid.viewTreeObserver.isAlive) {
                grid.viewTreeObserver.removeOnGlobalFocusChangeListener(libraryFocusObserver)
            }
        }
        categoryRail?.let { rail ->
            rail.descendantFocusability = categoryFocusMode
            rail.isFocusable = categoryWasFocusable
        }
        categoryRail = null
        libraryGrid = null
        pendingFocus = RecyclerView.NO_POSITION
        lastFocusedPosition = RecyclerView.NO_POSITION
        recoveriesLeft = 0
    }

    override fun onDetachedFromWindow(view: RecyclerView, recycler: RecyclerView.Recycler) {
        releaseLibraryFocus()
        super.onDetachedFromWindow(view, recycler)
    }

    override fun onLayoutCompleted(state: RecyclerView.State?) {
        super.onLayoutCompleted(state)
        val grid = libraryGrid ?: return
        val focused = grid.findFocus()?.let(grid::findContainingItemView)
        if (pendingFocus != RecyclerView.NO_POSITION || focused == null || !isVisiblePoster(focused)) {
            scheduleFocusRecovery(grid)
        }
    }

    private fun scheduleFocusRecovery(grid: RecyclerView) {
        if (recoveriesLeft <= 0) return
        grid.removeCallbacks(restoreFocus)
        grid.post(restoreFocus)
    }

    fun setColumnWidth(px: Int) {
        if (px > 0 && px != columnWidthPx) {
            columnWidthPx = px
            lastWidth = -1
            requestLayout()
        }
    }

    override fun onLayoutChildren(recycler: RecyclerView.Recycler?, state: RecyclerView.State?) {
        val available = width - paddingLeft - paddingRight
        if (available > 0 && columnWidthPx > 0 && available != lastWidth) {
            lastWidth = available
            // Splitting the remainder across three posters made them too tall for a
            // second row on 960 x 540 dp TVs. Allow a small shrink before losing a column.
            val preferred = if (minColumns == 3) columnWidthPx - columnWidthPx / 10 else columnWidthPx
            val columns = (available / preferred).coerceIn(max(1, minColumns), max(minColumns, maxColumns))
            if (columns != spanCount) spanCount = columns
        }
        super.onLayoutChildren(recycler, state)
    }
}
