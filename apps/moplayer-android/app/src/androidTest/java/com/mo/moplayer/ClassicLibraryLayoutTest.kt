package com.mo.moplayer

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mo.moplayer.ui.common.LibraryReturnFocus
import com.mo.moplayer.ui.movies.MoviesActivity
import com.mo.moplayer.ui.series.SeriesActivity
import com.mo.moplayer.util.DisplayScale
import com.mo.moplayer.util.TvUiPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClassicLibraryLayoutTest {
    @Test fun downStaysInMovieAndSeriesGridsAcrossScrollAndAtTheLastRow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = (context.applicationContext as MoPlayerApp).iptvRepository
        val preferences = TvUiPreferences(context)
        val previousSource = runBlocking { repository.getActiveServerSync()?.id }
        val previousStyle = runBlocking { preferences.layoutStyle.first() }
        val previousLanguage = DisplayScale.language(context)
        val playlist = buildString {
            appendLine("#EXTM3U")
            for (index in 1..97) {
                appendLine("#EXTINF:-1 group-title=\"Cinema\",Grid Movie $index")
                appendLine("http://127.0.0.1:18820/movie/$index.mp4")
                appendLine("#EXTINF:-1 group-title=\"Drama\",Grid Drama $index S01E01")
                appendLine("http://127.0.0.1:18820/series/$index.mp4")
            }
        }
        val source = requireNotNull(runBlocking { repository.importM3uPlaylist(playlist, "Classic grid QA").data })
        try {
            instrumentation.setInTouchMode(false)
            runBlocking { preferences.setLayoutStyle(TvUiPreferences.LayoutStyle.GRID) }
            for (locale in listOf("ar", "en")) {
                DisplayScale.setLanguage(context, locale)
                verifyGridDown(MoviesActivity::class.java)
                verifyGridDown(SeriesActivity::class.java)
            }
        } finally {
            DisplayScale.setLanguage(context, previousLanguage)
            runBlocking {
                preferences.setLayoutStyle(previousStyle)
                repository.deleteServer(source)
                previousSource?.let { repository.setActiveServer(it) }
            }
        }
    }

    private fun <T : Activity> verifyGridDown(activityClass: Class<T>) {
        ActivityScenario.launch(activityClass).use { scenario ->
            var columns = 0
            val itemCount = 97
            waitForGrid {
                scenario.onActivity { activity ->
                    val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                    val layout = grid.layoutManager as? GridLayoutManager ?: return@onActivity
                    if ((grid.adapter?.itemCount ?: 0) < layout.spanCount) return@onActivity
                    val lastCard = grid.findViewHolderForAdapterPosition(layout.spanCount - 1)?.itemView
                    if (lastCard?.requestFocus() == true) {
                        columns = layout.spanCount
                    }
                }
                columns > 0
            }

            // Reproduce the TCL boundary: leave only a strip of the following
            // row attached. One isolated press must land on the next title.
            scenario.onActivity { activity ->
                val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                val first = requireNotNull(grid.findViewHolderForAdapterPosition(columns - 1)).itemView
                val margin = (first.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
                (grid.layoutParams as android.widget.LinearLayout.LayoutParams).also { params ->
                    params.weight = 0f
                    params.height = (first.bottom + margin + grid.paddingBottom + 3).coerceAtMost(grid.height)
                    grid.layoutParams = params
                }
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            var expected = columns - 1
            repeat((itemCount - 1) / columns + 2) { row ->
                // The TCL can receive several Downs before the next layout frame.
                val crossesPage = row == 2 && columns <= 6
                val presses = if (crossesPage) 60 / columns else 1
                repeat(presses) {
                    if (expected / columns < (itemCount - 1) / columns) {
                        expected = (expected + columns).coerceAtMost(itemCount - 1)
                    }
                }
                // Inject only once the window that received the previous press is
                // ready for input again after activity recreation / system bars.
                waitForGrid {
                    var loaded = false
                    scenario.onActivity { activity ->
                        val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                        loaded = activity.hasWindowFocus() && grid.isLaidOut && !grid.isLayoutRequested &&
                            (crossesPage || (grid.adapter?.itemCount ?: 0) > expected)
                    }
                    loaded
                }
                if (presses == 1) {
                    ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_DOWN, waitForIdle = false)
                } else {
                    scenario.onActivity { activity ->
                        repeat(presses) {
                            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
                        }
                    }
                }
                waitForGrid {
                    var focused = RecyclerView.NO_POSITION
                    scenario.onActivity { activity ->
                        val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                        val current = activity.currentFocus?.let(grid::findContainingItemView)
                        focused = current?.let(grid::getChildAdapterPosition) ?: RecyclerView.NO_POSITION
                        if (focused == expected) {
                            val title = requireNotNull(current).findViewById<android.widget.TextView>(R.id.tvTitle)
                            assertEquals("The caption must follow the actual focused poster",
                                0xff081525.toInt(), title.currentTextColor)
                        }
                    }
                    focused == expected
                }
                if (row == 0) {
                    scenario.onActivity { activity ->
                        val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                        (grid.layoutParams as android.widget.LinearLayout.LayoutParams).also { params ->
                            params.weight = 1f
                            params.height = 0
                            grid.layoutParams = params
                        }
                    }
                    waitForGrid {
                        var ready = false
                        scenario.onActivity { activity ->
                            val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                            ready = !grid.isLayoutRequested &&
                                grid.findViewHolderForAdapterPosition(expected)?.itemView?.hasFocus() == true
                        }
                        ready
                    }
                    // Leaving for playback must not restore the first attached
                    // poster just because it has the same layout ID.
                    scenario.moveToState(Lifecycle.State.CREATED)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    waitForGrid {
                        var retained = false
                        scenario.onActivity { activity ->
                            val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                            retained = grid.findViewHolderForAdapterPosition(expected)?.itemView?.hasFocus() == true
                        }
                        retained
                    }
                }
                if (row == 1) {
                    // Simulate the intermediate artwork measurement observed on TCL.
                    // A tentative upper bound is not a change to the grid viewport.
                    scenario.onActivity { activity ->
                        val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                        val layout = grid.layoutManager as GridLayoutManager
                        val priorColumns = layout.spanCount
                        val width = grid.width
                        val height = grid.height
                        grid.measure(
                            View.MeasureSpec.makeMeasureSpec(5_000, View.MeasureSpec.AT_MOST),
                            View.MeasureSpec.makeMeasureSpec(1_676, View.MeasureSpec.AT_MOST)
                        )
                        assertEquals(priorColumns, layout.spanCount)
                        grid.measure(
                            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                        )
                        grid.requestLayout()
                    }
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                    scenario.onActivity { activity ->
                        val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                        assertTrue("Poster changed after measuring artwork",
                            grid.findViewHolderForAdapterPosition(expected)?.itemView?.hasFocus() == true)
                    }
                    // Paging can move Android focus to the header when a card is temporarily detached.
                    scenario.onActivity { activity ->
                        assertTrue(activity.findViewById<View>(R.id.btnBack).requestFocus())
                    }
                    waitForGrid {
                        var restored = false
                        scenario.onActivity { activity ->
                            val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                            val card = grid.findViewHolderForAdapterPosition(expected)?.itemView
                            restored = card?.hasFocus() == true
                        }
                        restored
                    }
                }
            }
            assertEquals(itemCount - 1, expected)
            // Burst upward and reverse direction before the next layout.
            scenario.onActivity { activity ->
                repeat(6) { i ->
                    val code = if (i < 5) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
                    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                }
            }
            val reversed = expected - 4 * columns
            waitForGrid {
                var retained = false
                scenario.onActivity { activity ->
                    val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                    retained = grid.findViewHolderForAdapterPosition(reversed)?.itemView?.hasFocus() == true
                }
                retained
            }
            ClassicRemoteInput.press(KeyEvent.KEYCODE_DPAD_RIGHT, waitForIdle = false)
            scenario.onActivity { activity ->
                val rail = activity.findViewById<RecyclerView>(R.id.rvCategories)
                assertTrue(rail.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS)
            }
            verifyRecycledPoster(scenario, reversed)
        }
    }

    // Reproduce a detached target independently of system bar timing on API 29.
    private fun <T : Activity> verifyRecycledPoster(scenario: ActivityScenario<T>, position: Int) {
        val cursor = LibraryReturnFocus { "fixture-$it" }
        scenario.onActivity { activity ->
            val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
            assertTrue(grid.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() == true)
            cursor.remember(grid)
            assertTrue(activity.findViewById<View>(R.id.btnBack).requestFocus())
            (grid.layoutManager as GridLayoutManager).scrollToPositionWithOffset(0, 0)
        }
        waitForGrid {
            var detached = false
            scenario.onActivity { activity ->
                val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                detached = grid.findViewHolderForAdapterPosition(0) != null &&
                    grid.findViewHolderForAdapterPosition(position) == null
            }
            detached
        }
        scenario.onActivity { cursor.restore(it.findViewById(R.id.rvMovies)) }
        waitForGrid {
            var restored = false
            scenario.onActivity { activity ->
                val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                restored = grid.findViewHolderForAdapterPosition(position)?.itemView?.hasFocus() == true
            }
            restored
        }
    }

    private fun waitForGrid(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            if (condition()) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("The library grid did not retain the expected poster focus")
    }

    @Test fun movieAndSeriesCategoryHolderKeepsItsEntireFocusOutlineVisible() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = (context.applicationContext as MoPlayerApp).iptvRepository
        val previousSource = runBlocking { repository.getActiveServerSync() }
        val language = DisplayScale.language(context)
        val size = DisplayScale.interfaceSize(context)
        val source = requireNotNull(runBlocking { repository.importM3uPlaylist(
            "#EXTM3U\n#EXTINF:-1 group-title=\"Cinema\",Local QA movie\nhttp://127.0.0.1:18820/movie/0.mp4\n",
            "Classic category layout QA").data })
        try {
            instrumentation.setInTouchMode(false)
            for (locale in listOf("en", "ar")) for (scale in DisplayScale.InterfaceSize.entries) {
                DisplayScale.setLanguage(context, locale)
                DisplayScale.setInterfaceSize(context, scale)
                ActivityScenario.launch<MoviesActivity>(Intent(context, MoviesActivity::class.java)).use { scenario ->
                    var ready = false
                    val deadline = SystemClock.elapsedRealtime() + 10_000
                    while (!ready && SystemClock.elapsedRealtime() < deadline) {
                        scenario.onActivity { activity ->
                            val rail = activity.findViewById<RecyclerView>(R.id.rvCategories)
                            ready = rail.childCount > 0
                            if (ready) assertTrue(rail.getChildAt(0).requestFocus())
                        }
                        if (!ready) SystemClock.sleep(50)
                    }
                    assertTrue("Movie category did not load: $locale/$scale", ready)
                    SystemClock.sleep(250) // Measure the actual end of the focus animation.
                    scenario.onActivity { activity ->
                        val card = activity.findViewById<RecyclerView>(R.id.rvCategories).getChildAt(0)
                        val visible = Rect()
                        assertTrue(card.getGlobalVisibleRect(visible))
                        assertTrue("Category focus clipped horizontally: $locale/$scale (${visible.width()} / ${card.width})", visible.width() >= card.width - 1)
                        assertTrue("Category focus clipped vertically: $locale/$scale", visible.height() >= card.height - 1)
                    }
                    var posterReady = false
                    val posterDeadline = SystemClock.elapsedRealtime() + 10_000
                    while (!posterReady && SystemClock.elapsedRealtime() < posterDeadline) {
                        scenario.onActivity { activity ->
                            val grid = activity.findViewById<RecyclerView>(R.id.rvMovies)
                            posterReady = grid.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() == true
                        }
                        if (!posterReady) SystemClock.sleep(50)
                    }
                    assertTrue("Movie grid did not load: $locale/$scale", posterReady)
                    SystemClock.sleep(250)
                    scenario.onActivity { activity ->
                        val card = activity.findViewById<RecyclerView>(R.id.rvMovies).findViewHolderForAdapterPosition(0)!!.itemView
                        val border = card.findViewById<android.view.View>(R.id.focusBorder)
                        val content = card.findViewById<android.view.View>(R.id.contentLayout)
                        val visible = Rect()
                        assertTrue(border.getGlobalVisibleRect(visible))
                        assertTrue("First-row poster focus clipped at the grid edge: $locale/$scale", visible.height() >= border.height * content.scaleY - 2)
                    }
                }
            }
        } finally {
            runBlocking { repository.deleteServer(source); previousSource?.let { repository.setActiveServer(it.id) } }
            DisplayScale.setLanguage(context, language)
            DisplayScale.setInterfaceSize(context, size)
        }
    }
}
