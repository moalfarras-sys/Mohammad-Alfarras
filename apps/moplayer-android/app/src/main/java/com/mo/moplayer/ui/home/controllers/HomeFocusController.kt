package com.mo.moplayer.ui.home.controllers

import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewParent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mo.moplayer.BuildConfig
import com.mo.moplayer.R
import com.mo.moplayer.databinding.ActivityHomeBinding
import com.mo.moplayer.ui.common.focus.LiquidFocusDelegate
import com.mo.moplayer.ui.common.utils.FocusMapRegistry
import com.mo.moplayer.ui.home.HomeActivity.DockItem
import com.mo.moplayer.util.ThemeManager
import kotlin.math.abs

class HomeFocusController(
    private val activity: AppCompatActivity,
    private val binding: ActivityHomeBinding,
    private val themeManager: ThemeManager,
    private val isHomeRowsEmpty: () -> Boolean,
    private val activeLensButton: () -> View,
    private val onDockAction: (DockItem) -> Unit
) {

    private var initialContentFocusApplied = false
    private var userHasNavigated = false
    private var homeEmptyDockFocusApplied = false
    private var lastFocusedContentRowIndex = 0
    private var lastFocusedContentCenterX = -1
    private var lastKeyAtMs = 0L
    private var currentDockIndex = 0

    private val dockItems: List<LinearLayout> by lazy {
        listOf(
            binding.dockHome,
            binding.dockLive,
            binding.dockMovies,
            binding.dockSeries,
            binding.dockFavorites,
            binding.dockSearch,
            binding.dockSettings
        )
    }

    fun onUserKeyDown() {
        userHasNavigated = true
        initialContentFocusApplied = true
        lastKeyAtMs = SystemClock.uptimeMillis()
    }

    fun onLensSwitched() {
        lastFocusedContentRowIndex = 0
        lastFocusedContentCenterX = -1
    }

    fun resetEmptyDockFocus() {
        homeEmptyDockFocusApplied = false
    }

    fun setupDockNavigation() {
        binding.dockHome.setOnClickListener { onDockAction(DockItem.HOME) }
        binding.dockLive.setOnClickListener { onDockAction(DockItem.LIVE) }
        binding.dockMovies.setOnClickListener { onDockAction(DockItem.MOVIES) }
        binding.dockSeries.setOnClickListener { onDockAction(DockItem.SERIES) }
        binding.dockFavorites.setOnClickListener { onDockAction(DockItem.FAVORITES) }
        binding.dockSearch.setOnClickListener { onDockAction(DockItem.SEARCH) }
        binding.dockSettings.setOnClickListener { onDockAction(DockItem.SETTINGS) }

        dockItems.forEachIndexed { index, view ->
            view.setOnFocusChangeListener { v, hasFocus ->
                animateDockItem(v, hasFocus)
                if (hasFocus) currentDockIndex = index
            }
        }
    }

    fun updateDockColors(accentColor: Int) {
        val selectedIndex = 0
        dockItems.forEachIndexed { index, dockItem ->
            val iconView = dockItem.getChildAt(0) as? ImageView
            val labelView = dockItem.getChildAt(1) as? TextView

            if (index == selectedIndex) {
                iconView?.colorFilter = PorterDuffColorFilter(accentColor, PorterDuff.Mode.SRC_IN)
                labelView?.setTextColor(accentColor)
            } else {
                iconView?.colorFilter = PorterDuffColorFilter(
                    ContextCompat.getColor(activity, R.color.htc_text_secondary),
                    PorterDuff.Mode.SRC_IN
                )
                labelView?.setTextColor(ContextCompat.getColor(activity, R.color.htc_text_secondary))
            }
        }
    }

    fun updateDockSelection(selectedIndex: Int) {
        currentDockIndex = selectedIndex

        val icons = listOf(
            binding.iconHome,
            binding.iconLive,
            binding.iconMovies,
            binding.iconSeries,
            binding.iconFavorites,
            binding.iconDockSearch,
            binding.iconSettings
        )

        val labels = listOf(
            binding.labelHome,
            binding.labelLive,
            binding.labelMovies,
            binding.labelSeries,
            binding.labelFavorites,
            binding.labelDockSearch,
            binding.labelSettings
        )

        val accentColor = themeManager.currentAccentColor.value
        val normalColor = ContextCompat.getColor(activity, R.color.htc_dock_icon_normal)
        val textPrimaryColor = ContextCompat.getColor(activity, R.color.htc_text_primary)
        val textSecondaryColor = ContextCompat.getColor(activity, R.color.htc_text_secondary)

        dockItems.forEachIndexed { index, view ->
            view.isSelected = (index == selectedIndex)
        }

        icons.forEachIndexed { index, icon ->
            val color = if (index == selectedIndex) accentColor else normalColor
            icon.setColorFilter(color)
        }

        val selectedTypeface = ResourcesCompat.getFont(activity, R.font.ui_body_bold)
        val normalTypeface = ResourcesCompat.getFont(activity, R.font.ui_body_medium)
        labels.forEachIndexed { index, label ->
            val color = if (index == selectedIndex) textPrimaryColor else textSecondaryColor
            label.setTextColor(color)
            label.typeface = if (index == selectedIndex) selectedTypeface else normalTypeface
        }
    }

    fun installFocusGuard() {
        binding.root.viewTreeObserver.addOnGlobalFocusChangeListener { oldFocus, newFocus ->
            val keyDriven = SystemClock.uptimeMillis() - lastKeyAtMs < 400
            if (keyDriven || newFocus == null) return@addOnGlobalFocusChangeListener
            val leftContent = oldFocus == null || !oldFocus.isAttachedToWindow ||
                isViewInParent(oldFocus, binding.rvContent)
            val landedInHeader = isViewInParent(newFocus, binding.topSignalBar) ||
                isViewInParent(newFocus, binding.topBar)
            val untouchedStart = !userHasNavigated
            if ((leftContent || untouchedStart) && landedInHeader && !isHomeRowsEmpty()) {
                val focusRequestAt = lastKeyAtMs
                binding.rvContent.post {
                    if (lastKeyAtMs == focusRequestAt && activity.currentFocus === newFocus) {
                        requestPrimaryContentFocus()
                    }
                }
            }
        }
    }

    fun setupFocusMap() {
        val actionStrip = listOf(
            binding.btnLensOverview,
            binding.btnLensForYou,
            binding.btnLensLiveSaved,
            binding.btnSearch,
            binding.btnSurprise
        ).filter { it.visibility == View.VISIBLE && it.id != View.NO_ID }

        val widgetStripViews = focusableHomeWidgets()

        FocusMapRegistry.mapHorizontalStrip(
            views = widgetStripViews,
            wrap = false,
            downTarget = actionStrip.firstOrNull() ?: binding.newContentBadge,
            upTarget = null
        )

        FocusMapRegistry.mapHorizontalStrip(
            views = actionStrip,
            wrap = true,
            downTarget = binding.newContentBadge,
            upTarget = widgetStripViews.firstOrNull()
        )
        val startWidget = widgetStripViews.firstOrNull()
        val endWidget = widgetStripViews.lastOrNull()
        val middleWidget = binding.weatherWidget.takeIf { it.isShown && it.isFocusable } ?: startWidget
        val matchWidget = binding.footballWidget.takeIf { it.isShown && it.isFocusable } ?: endWidget
        startWidget?.id?.let { id ->
            binding.btnLensOverview.nextFocusUpId = id
        }
        middleWidget?.id?.let { id ->
            binding.btnLensForYou.nextFocusUpId = id
            binding.btnLensLiveSaved.nextFocusUpId = id
        }
        matchWidget?.id?.let { id ->
            binding.btnSearch.nextFocusUpId = id
        }
        endWidget?.id?.let { id ->
            binding.btnSurprise.nextFocusUpId = id
        }

        val rtl = binding.root.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        if (binding.btnSpotlightPill.visibility == View.VISIBLE) {
            if (rtl) {
                binding.btnLensOverview.nextFocusRightId = binding.btnSpotlightPill.id
                binding.btnSpotlightPill.nextFocusLeftId = binding.rvContent.id
                binding.btnSpotlightPill.nextFocusRightId = binding.btnSpotlightPill.id
            } else {
                binding.btnLensOverview.nextFocusLeftId = binding.btnSpotlightPill.id
                binding.btnSpotlightPill.nextFocusRightId = binding.rvContent.id
                binding.btnSpotlightPill.nextFocusLeftId = binding.btnSpotlightPill.id
            }
            binding.btnSpotlightPill.nextFocusUpId = activeLensButton().id
            binding.btnSpotlightPill.nextFocusDownId = binding.dockHome.id
        }

        FocusMapRegistry.mapHorizontalStrip(
            views = dockItems,
            wrap = true,
            upTarget = binding.rvContent
        )

        binding.rvContent.nextFocusUpId =
            if (binding.newContentBadge.visibility == View.VISIBLE) {
                binding.newContentBadge.id
            } else {
                activeLensButton().id
            }
        binding.rvContent.nextFocusDownId = binding.dockHome.id
    }

    fun ensureHomeFocus() {
        val focused = activity.currentFocus
        if (focused != null && focused != binding.topLensScroll && focused.isShown && focused.isFocusable) return

        if (isHomeRowsEmpty()) {
            if (binding.dockHome.isShown && binding.dockHome.isFocusable) {
                binding.dockHome.requestFocus()
                return
            }
        }

        if (requestPrimaryContentFocus()) {
            return
        }

        if (binding.dockHome.isShown && binding.dockHome.isFocusable) {
            binding.dockHome.requestFocus()
            return
        }

        if (binding.btnSearch.isShown && binding.btnSearch.isFocusable) {
            binding.btnSearch.requestFocus()
            return
        }

        binding.rvContent.requestFocus()
    }

    fun requestPrimaryContentFocus(): Boolean {
        if (requestRememberedContentFocus()) {
            return true
        }
        val contentCandidate = findFocusableCardInContent()
        if (contentCandidate != null) {
            return contentCandidate.requestFocus()
        }
        return false
    }

    fun scheduleInitialContentFocus(attempt: Int = 0) {
        binding.rvContent.postDelayed({
            val adapter = binding.rvContent.adapter ?: return@postDelayed
            if (initialContentFocusApplied || adapter.itemCount == 0) {
                return@postDelayed
            }

            val focused = activity.currentFocus
            if (userHasNavigated || isViewInParent(focused, binding.rvContent)) {
                initialContentFocusApplied = true
                return@postDelayed
            }
            val shouldShiftToContent = focused == null ||
                (!userHasNavigated && !isViewInParent(focused, binding.rvContent)) ||
                dockItems.any { it == focused }

            if (shouldShiftToContent && requestPrimaryContentFocus()) {
                initialContentFocusApplied = true
            } else if (shouldShiftToContent && attempt < 20) {
                scheduleInitialContentFocus(attempt + 1)
            }
        }, if (attempt == 0) 280L else 250L)
    }

    fun maybeFocusDockForEmptyHome() {
        if (homeEmptyDockFocusApplied) return
        val focused = activity.currentFocus
        val shouldMoveToDock = focused == null ||
            focused == binding.topLensScroll ||
            isViewInParent(focused, binding.topSignalBar) ||
            focused == binding.homeEmptyState
        if (!shouldMoveToDock) return

        binding.dockHome.post {
            if (binding.homeEmptyState.isVisible && binding.dockHome.requestFocus()) {
                homeEmptyDockFocusApplied = true
            }
        }
    }

    fun updateLastContentFocus(view: View?) {
        val focusView = view ?: return
        val rowRecycler = findParentRowRecycler(focusView) ?: return
        val rowRoot = rowRecycler.parent as? View ?: return
        val rowIndex = binding.rvContent.getChildAdapterPosition(rowRoot)
        if (rowIndex == RecyclerView.NO_POSITION) return

        val rect = Rect()
        focusView.getGlobalVisibleRect(rect)
        lastFocusedContentRowIndex = rowIndex
        lastFocusedContentCenterX = rect.centerX()
    }

    fun onResumed() {
        updateDockSelection(0)
        dockItems.forEach { if (!it.hasFocus()) animateDockItem(it, false) }

        binding.root.post {
            if (userHasNavigated) return@post
            val focused = activity.currentFocus
            if (focused == null || dockItems.any { it == focused } || !isViewInParent(focused, binding.rvContent)) {
                if (!requestPrimaryContentFocus()) ensureHomeFocus()
            } else {
                ensureHomeFocus()
            }
        }
    }

    fun focusDockHomeFallback(): Boolean = binding.dockHome.requestFocus()

    fun handleDockHorizontalKey(keyCode: Int, repeatCount: Int?): Boolean {
        val focused = activity.currentFocus
        if (focused == binding.btnSpotlightPill) {
            val rtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val towardContent = keyCode == if (rtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            return if (towardContent) {
                requestPrimaryContentFocus()
            } else {
                true
            }
        }
        val index = dockItems.indexOf(focused)
        if (index < 0) return false
        val rtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val forward = keyCode == if (rtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        val next = (index + if (forward) 1 else dockItems.size - 1) % dockItems.size
        if (BuildConfig.DEBUG) Log.d("HomeFocusPerf", "dockRoute=$index->$next repeat=$repeatCount")
        return dockItems[next].requestFocus()
    }

    fun handleUpKey(): Boolean {
        val currentFocusView = activity.currentFocus
            ?: return binding.btnSearch.requestFocus() || requestPrimaryContentFocus() || binding.dockHome.requestFocus()

        if (currentFocusView == binding.btnSpotlightPill) {
            if (binding.newContentBadge.visibility == View.VISIBLE && binding.newContentBadge.requestFocus()) {
                return true
            }
            return activeLensButton().requestFocus() || binding.btnSearch.requestFocus()
        }

        if (isViewInParent(currentFocusView, binding.rvContent)) {
            if (requestAdjacentRowFocus(View.FOCUS_UP)) {
                Log.d("HomeFocusPerf", "focusRoute=content_to_previous_row")
                return true
            }
            if (binding.newContentBadge.visibility == View.VISIBLE && binding.newContentBadge.requestFocus()) {
                Log.d("HomeFocusPerf", "focusRoute=content_to_notifications")
                return true
            }
            Log.d("HomeFocusPerf", "focusRoute=content_to_actions")
            return activeLensButton().requestFocus() || binding.btnSearch.requestFocus()
        }

        if (currentFocusView == binding.newContentBadge) {
            Log.d("HomeFocusPerf", "focusRoute=notifications_to_actions")
            return activeLensButton().requestFocus() || binding.btnSearch.requestFocus()
        }

        if (isViewInParent(currentFocusView, binding.topBar)) {
            val widgets = focusableHomeWidgets()
            if (widgets.isNotEmpty()) {
                val rect = Rect()
                currentFocusView.getGlobalVisibleRect(rect)
                val targetX = rect.centerX()
                val nearest = widgets.minByOrNull { widget ->
                    val wr = Rect()
                    widget.getGlobalVisibleRect(wr)
                    abs(wr.centerX() - targetX)
                }
                if (nearest != null && nearest.requestFocus()) {
                    Log.d("HomeFocusPerf", "focusRoute=topbar_to_widgets")
                    return true
                }
            }
        }

        if (isViewInParent(currentFocusView, binding.topSignalBar)) {
            Log.d("HomeFocusPerf", "focusRoute=widgets_to_topbar")
            return activeLensButton().requestFocus() || binding.btnSearch.requestFocus()
        }

        if (dockItems.any { it == currentFocusView }) {
            Log.d("HomeFocusPerf", "focusRoute=dock_to_content_or_actions")
            return requestPrimaryContentFocus() || activeLensButton().requestFocus() || binding.btnSearch.requestFocus()
        }

        return false
    }

    fun handleDownKey(): Boolean {
        val currentFocusView = activity.currentFocus
        if (currentFocusView == null) {
            ensureHomeFocus()
            return true
        }

        if (currentFocusView == binding.btnSpotlightPill) {
            return binding.dockHome.requestFocus()
        }

        if (dockItems.any { it == currentFocusView }) {
            Log.d("HomeFocusPerf", "focusRoute=dock_down_blocked")
            return true
        }

        if (isViewInParent(currentFocusView, binding.topBar)) {
            Log.d("HomeFocusPerf", "focusRoute=topbar_to_notifications")
            if (binding.newContentBadge.visibility == View.VISIBLE && binding.newContentBadge.requestFocus()) {
                return true
            }
            return requestPrimaryContentFocus() || binding.dockHome.requestFocus()
        }

        if (isViewInParent(currentFocusView, binding.topSignalBar)) {
            Log.d("HomeFocusPerf", "focusRoute=widgets_to_topbar")
            return binding.btnSearch.requestFocus()
        }

        if (currentFocusView == binding.newContentBadge) {
            Log.d("HomeFocusPerf", "focusRoute=notification_to_content")
            return requestPrimaryContentFocus() || binding.dockHome.requestFocus()
        }

        if (isViewInParent(currentFocusView, binding.rvContent)) {
            if (requestAdjacentRowFocus(View.FOCUS_DOWN)) {
                Log.d("HomeFocusPerf", "focusRoute=content_to_next_row")
                return true
            }
            Log.d("HomeFocusPerf", "focusRoute=content_to_dock")
            return binding.dockHome.requestFocus()
        }

        return false
    }

    private fun animateDockItem(view: View, hasFocus: Boolean) {
        LiquidFocusDelegate.animateDockFocus(view, hasFocus)
    }

    private fun focusableHomeWidgets(): List<View> =
        listOf(binding.flipClockContainer, binding.weatherWidget, binding.footballWidget, binding.serverExpiryWidget)
            .filter { it.isShown && it.isFocusable && it.id != View.NO_ID }

    private fun homeContentLayoutManager(): LinearLayoutManager? =
        binding.rvContent.layoutManager as? LinearLayoutManager

    private fun findFocusableCardInContent(): View? {
        val lm = homeContentLayoutManager() ?: return null
        val adapter = binding.rvContent.adapter ?: return null
        for (adapterPos in 0 until adapter.itemCount) {
            val rowRoot = lm.findViewByPosition(adapterPos) ?: continue
            val rowRecycler = rowRoot.findViewById<RecyclerView>(R.id.rvRowItems) ?: continue
            findFirstVisibleFocusableCardInRow(rowRecycler)?.let { return it }
        }
        return null
    }

    private fun requestRememberedContentFocus(): Boolean {
        if (lastFocusedContentCenterX < 0) return false
        return requestContentRowFocus(lastFocusedContentRowIndex, lastFocusedContentCenterX)
    }

    private fun requestAdjacentRowFocus(direction: Int): Boolean {
        val currentRowIndex = findFocusedContentRowAdapterPosition() ?: return false
        val targetRowIndex = if (direction == View.FOCUS_DOWN) currentRowIndex + 1 else currentRowIndex - 1
        val preferredCenterX = if (lastFocusedContentCenterX >= 0) lastFocusedContentCenterX else currentFocusCenterX()
        return requestContentRowFocus(targetRowIndex, preferredCenterX)
    }

    private fun requestContentRowFocus(rowIndex: Int, preferredCenterX: Int): Boolean {
        val lm = homeContentLayoutManager() ?: return false
        val adapter = binding.rvContent.adapter ?: return false
        if (rowIndex !in 0 until adapter.itemCount) return false

        fun tryFocus(): Boolean {
            val rowRoot = lm.findViewByPosition(rowIndex) ?: return false
            val rowRecycler = rowRoot.findViewById<RecyclerView>(R.id.rvRowItems) ?: return false
            val candidate = findBestCardInRow(rowRecycler, preferredCenterX)
                ?: findFirstVisibleFocusableCardInRow(rowRecycler)
                ?: return false
            val ok = candidate.requestFocus()
            if (ok) updateLastContentFocus(candidate)
            return ok
        }

        if (tryFocus()) return true

        binding.rvContent.scrollToPosition(rowIndex)
        binding.rvContent.post {
            if (!tryFocus()) {
                binding.rvContent.post { tryFocus() }
            }
        }
        return true
    }

    private fun findFirstVisibleFocusableCardInRow(rowRecycler: RecyclerView): View? {
        for (i in 0 until rowRecycler.childCount) {
            val card = rowRecycler.getChildAt(i) ?: continue
            if (card.isShown && card.isFocusable) return card
        }
        return null
    }

    private fun findBestCardInRow(rowRecycler: RecyclerView, preferredCenterX: Int): View? {
        var bestCard: View? = null
        var bestDistance = Int.MAX_VALUE
        for (index in 0 until rowRecycler.childCount) {
            val candidate = rowRecycler.getChildAt(index) ?: continue
            if (!candidate.isShown || !candidate.isFocusable) continue
            val rect = Rect()
            candidate.getGlobalVisibleRect(rect)
            val distance = abs(rect.centerX() - preferredCenterX)
            if (distance < bestDistance) {
                bestDistance = distance
                bestCard = candidate
            }
        }
        return bestCard
    }

    private fun currentFocusCenterX(): Int {
        val rect = Rect()
        val focusView = activity.currentFocus ?: return 0
        focusView.getGlobalVisibleRect(rect)
        return rect.centerX()
    }

    private fun findFocusedContentRowAdapterPosition(): Int? {
        val focused = activity.currentFocus ?: return null
        val rowRecycler = findParentRowRecycler(focused) ?: return null
        val rowRoot = rowRecycler.parent as? View ?: return null
        val pos = binding.rvContent.getChildAdapterPosition(rowRoot)
        return if (pos == RecyclerView.NO_POSITION) null else pos
    }

    private fun findParentRowRecycler(view: View): RecyclerView? {
        var current: ViewParent? = view.parent
        while (current is View) {
            if (current is RecyclerView && current.id == R.id.rvRowItems) return current
            current = current.parent
        }
        return null
    }

    private fun isViewInParent(view: View?, parent: View): Boolean {
        if (view == null) return false
        var p = view.parent
        while (p != null) {
            if (p == parent) return true
            p = p.parent
        }
        return false
    }
}
