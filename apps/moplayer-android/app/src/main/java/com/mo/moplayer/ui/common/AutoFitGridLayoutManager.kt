package com.mo.moplayer.ui.common

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.view.doOnNextLayout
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
    private var recoveryScrollPosition = RecyclerView.NO_POSITION
    private val restoreFocus = Runnable {
        val grid = libraryGrid ?: return@Runnable
        if (!grid.hasWindowFocus() || grid.layoutManager !== this || itemCount == 0 ||
            grid.findFocus()?.let(grid::findContainingItemView) != null
        ) return@Runnable
        val target = pendingFocus.takeIf { it != RecyclerView.NO_POSITION } ?: lastFocusedPosition
        val position = target.coerceIn(0, itemCount - 1)
        if (!focusPoster(position) && recoveryScrollPosition != position) {
            recoveryScrollPosition = position
            scrollToPosition(position)
        }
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
        if (next == position) return true
        grid.stopScroll()
        if (focusPoster(next)) return true

        val rowHeight = item?.let(::getDecoratedMeasuredHeight)?.takeIf { it > 0 } ?: grid.height
        grid.scrollBy(0, rowHeight)
        if (focusPoster(next)) return true
        pendingFocus = next
        scrollToPosition(next)
        grid.doOnNextLayout {
            grid.post {
                if (pendingFocus == next && grid.hasWindowFocus() && grid.layoutManager === this) {
                    focusPoster(next)
                }
            }
        }
        return true
    }

    private fun focusPoster(position: Int): Boolean {
        if (findViewByPosition(position)?.requestFocus(View.FOCUS_DOWN) != true) return false
        lastFocusedPosition = position
        pendingFocus = RecyclerView.NO_POSITION
        recoveryScrollPosition = RecyclerView.NO_POSITION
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
        recoveryScrollPosition = RecyclerView.NO_POSITION
    }

    override fun onDetachedFromWindow(view: RecyclerView, recycler: RecyclerView.Recycler) {
        releaseLibraryFocus()
        super.onDetachedFromWindow(view, recycler)
    }

    override fun onLayoutCompleted(state: RecyclerView.State?) {
        super.onLayoutCompleted(state)
        val grid = libraryGrid ?: return
        if (grid.findFocus()?.let(grid::findContainingItemView) == null) scheduleFocusRecovery(grid)
    }

    private fun scheduleFocusRecovery(grid: RecyclerView) {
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
            val columns = (available / columnWidthPx).coerceIn(max(1, minColumns), max(minColumns, maxColumns))
            if (columns != spanCount) spanCount = columns
        }
        super.onLayoutChildren(recycler, state)
    }
}
