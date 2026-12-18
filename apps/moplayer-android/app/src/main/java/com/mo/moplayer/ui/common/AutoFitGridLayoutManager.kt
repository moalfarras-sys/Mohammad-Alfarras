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

    // Every host assigns the grid a fixed viewport (match width, weighted height).
    // AutoMeasure lays out children during speculative AT_MOST passes. Artwork on
    // a 1080p TCL produced widths up to 5000 px, changed six columns to ten and
    // then recycled the just-focused row when the real width returned.
    override fun isAutoMeasureEnabled(): Boolean = false

    private var lastWidth = -1
    private var pendingFocus = RecyclerView.NO_POSITION
    private var lastFocusedPosition = RecyclerView.NO_POSITION
    private var categoryRail: RecyclerView? = null
    private var categoryFocusMode = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    private var categoryWasFocusable = false
    private var libraryGrid: RecyclerView? = null
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var frameQueued = false
    private var canAppend = false
    private var requestedBeyondPage = RecyclerView.NO_POSITION
    private var alignmentAttempts = 0

    // Move the existing window for an adjacent row. On TVs where only a few
    // pixels of that row are attached, a layout with a positive anchor offset
    // can keep the *old* focused item visible and undo the requested move.
    private val moveCursor = Runnable {
        frameQueued = false
        val grid = libraryGrid ?: return@Runnable
        if (grid.layoutManager !== this || !grid.hasWindowFocus() || itemCount == 0) {
            releaseLibraryFocus()
            return@Runnable
        }
        if (pendingFocus == RecyclerView.NO_POSITION) return@Runnable
        val target = pendingFocus.coerceIn(0, itemCount - 1)
        if (focusVisiblePoster(target)) return@Runnable
        val attached = grid.findViewHolderForAdapterPosition(target)?.itemView
        if (attached != null && !grid.isComputingLayout) {
            val dy = when {
                attached.top < paddingTop -> attached.top - paddingTop
                else -> attached.bottom + paddingBottom - grid.height
            }
            if (dy != 0) grid.scrollBy(0, dy)
            if (focusVisiblePoster(target)) return@Runnable
        }
        // A fast burst can jump beyond the attached holders. Align the new row
        // inside the viewport, then focus its exact adapter position before draw.
        scrollToPositionWithOffset(target, 0)
    }

    private fun queueMove(grid: RecyclerView) {
        if (frameQueued) return
        frameQueued = true
        grid.postOnAnimation(moveCursor)
    }
    // onLayoutCompleted precedes RecyclerView's own focus restoration. Settle the
    // remote cursor after that work but before Android can draw a focused header.
    private val gridCursor = ViewTreeObserver.OnPreDrawListener {
        val grid = libraryGrid
        if (grid != null && grid.hasWindowFocus() && grid.layoutManager === this && itemCount > 0) {
            val item = grid.findFocus()?.let(grid::findContainingItemView)
            val resized = viewportWidth != grid.width || viewportHeight != grid.height
            viewportWidth = grid.width
            viewportHeight = grid.height
            if (pendingFocus != RecyclerView.NO_POSITION) {
                // A draw can precede the layout requested by a key. Never commit
                // the previous poster as a substitute for a pending remote move.
                if (!frameQueued && !focusVisiblePoster(pendingFocus.coerceAtMost(itemCount - 1))) {
                    if (alignmentAttempts++ < 2) queueMove(grid) else restoreVisibleCursor(grid)
                }
            } else if (resized && lastFocusedPosition in 0 until itemCount) {
                // Android 10 can select a different, fully visible holder on resize.
                // Re-anchor once for this geometry, never on every steady-state draw.
                if (!focusVisiblePoster(lastFocusedPosition)) {
                    pendingFocus = lastFocusedPosition
                    alignmentAttempts = 0
                    queueMove(grid)
                }
            } else if (item == null) {
                // Never replace a focused title with its neighbour just because
                // the bottom of its card is temporarily clipped.
                restoreVisibleCursor(grid)
            }
        }
        true
    }

    /** The view returned by findFocus can already be a replacement holder during resize. */
    internal fun remotePosition(grid: RecyclerView): Int? {
        if (grid !== libraryGrid) return null
        return (pendingFocus.takeIf { it != RecyclerView.NO_POSITION } ?: lastFocusedPosition)
            .takeIf { it in 0 until itemCount }
    }

    private fun restoreVisibleCursor(grid: RecyclerView) {
        val target = (pendingFocus.takeIf { it != RecyclerView.NO_POSITION } ?: lastFocusedPosition)
            .coerceIn(0, itemCount - 1)
        if (focusVisiblePoster(target)) return
        // Never initiate another scroll from a focus callback. After an adapter refresh the
        // previous row may be outside the attached window. Prefer the same visible column.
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
        if (closest == RecyclerView.NO_POSITION || !focusVisiblePoster(closest)) releaseLibraryFocus()
    }

    /** Paging has no placeholder cards. Preserve a burst past the loaded window
     * only until the adapter appends, a request fails, or the viewer leaves. */
    fun updatePage(grid: RecyclerView, canLoadMore: Boolean, refreshing: Boolean) {
        canAppend = canLoadMore && !refreshing
        if (refreshing) requestedBeyondPage = RecyclerView.NO_POSITION
        val desired = requestedBeyondPage
        if (libraryGrid !== grid || desired == RecyclerView.NO_POSITION) return
        val count = grid.adapter?.itemCount ?: 0
        if (count == 0) {
            releaseLibraryFocus()
            return
        }
        val destination = availablePosition(desired, count)
        if (destination == lastFocusedPosition || destination == pendingFocus) return
        pendingFocus = destination
        alignmentAttempts = 0
        queueMove(grid)
    }

    private fun availablePosition(desired: Int, count: Int): Int {
        if (desired < count || !canAppend) {
            requestedBeyondPage = RecyclerView.NO_POSITION
            return desired.coerceAtMost(count - 1)
        }
        requestedBeyondPage = desired
        // Keep the intended column on the last fully loaded row, so binding
        // those items also triggers Paging's normal prefetch.
        val column = desired % spanCount
        if (count <= column) return count - 1
        return column + (count - 1 - column) / spanCount * spanCount
    }

    fun handleLibraryKey(grid: RecyclerView, categories: RecyclerView?, keyCode: Int): Boolean {
        val up = keyCode == KeyEvent.KEYCODE_DPAD_UP
        if (!up && keyCode != KeyEvent.KEYCODE_DPAD_DOWN) {
            releaseLibraryFocus()
            return false
        }
        val item = grid.findFocus()?.let(grid::findContainingItemView)
        val position = item?.let(grid::getChildAdapterPosition) ?: RecyclerView.NO_POSITION
        if (position != RecyclerView.NO_POSITION) {
            if (libraryGrid == null) {
                if (categories != null) {
                    categoryRail = categories
                    categoryFocusMode = categories.descendantFocusability
                    categoryWasFocusable = categories.isFocusable
                    categories.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    categories.isFocusable = false
                }
                libraryGrid = grid
                viewportWidth = grid.width
                viewportHeight = grid.height
                grid.viewTreeObserver.addOnPreDrawListener(gridCursor)
            }
            if (pendingFocus == RecyclerView.NO_POSITION) lastFocusedPosition = position
        }
        if (libraryGrid !== grid) return false
        if (itemCount == 0) return true

        if (up) requestedBeyondPage = RecyclerView.NO_POSITION
        val from = requestedBeyondPage.takeIf { it != RecyclerView.NO_POSITION }
            ?: remotePosition(grid) ?: return false

        if (up && from < spanCount) {
            // Let the header receive Up only after the first row is visible.
            if (pendingFocus != RecyclerView.NO_POSITION) return true
            releaseLibraryFocus()
            return false
        }
        val next = when {
            up -> from - spanCount
            !canAppend && from / spanCount == (itemCount - 1) / spanCount -> from
            else -> availablePosition(from + spanCount, itemCount)
        }
        if (next == (pendingFocus.takeIf { it != RecyclerView.NO_POSITION } ?: lastFocusedPosition)) return true
        if (pendingFocus == RecyclerView.NO_POSITION) {
            grid.stopScroll()
            if (focusVisiblePoster(next)) return true
        }
        // Account for every key, including a direction reversal within a frame.
        pendingFocus = next
        alignmentAttempts = 0
        queueMove(grid)
        return true
    }

    override fun onRequestChildFocus(
        parent: RecyclerView, state: RecyclerView.State, child: View, focused: View?
    ): Boolean {
        // Vertical navigation already positioned the row. A second smooth scroll could recycle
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
        frameQueued = false
        alignmentAttempts = 0
        requestedBeyondPage = RecyclerView.NO_POSITION
        libraryGrid?.let { grid ->
            grid.removeCallbacks(moveCursor)
            if (grid.viewTreeObserver.isAlive) {
                grid.viewTreeObserver.removeOnPreDrawListener(gridCursor)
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
    }

    override fun onDetachedFromWindow(view: RecyclerView, recycler: RecyclerView.Recycler) {
        releaseLibraryFocus()
        super.onDetachedFromWindow(view, recycler)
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
