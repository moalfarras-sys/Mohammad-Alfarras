package com.moalfarras.moplayer.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.moalfarras.moplayer.ui.i18n.ArStrings
import com.moalfarras.moplayer.ui.i18n.LocalStrings
import com.moalfarras.moplayer.ui.theme.MoTheme
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.platform.app.InstrumentationRegistry
import com.moalfarras.moplayer.core.Adaptive
import com.moalfarras.moplayer.domain.model.ContentType
import com.moalfarras.moplayer.domain.model.MediaItem
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class HomeBrowseInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    @Test fun rtlPosterGridKeepsTheColumnOnVerticalMoves() {
        if (!Adaptive.isTv(InstrumentationRegistry.getInstrumentation().targetContext)) return
        val list = (0 until 64).map {
            MediaItem(it.toString(), 1, ContentType.MOVIE, "grid", title = "Poster $it", streamUrl = "")
        }
        val catalog = flowOf(PagingData.from(list))
        compose.setContent {
            CompositionLocalProvider(LocalStrings provides ArStrings, LocalLayoutDirection provides LayoutDirection.Rtl) {
                MoTheme {
                    PosterGrid(catalog.collectAsLazyPagingItems(), null, {}, {}, {}, Modifier.size(440.dp, 480.dp))
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Poster 1").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Poster 1").performSemanticsAction(SemanticsActions.RequestFocus)
        var descending = false
        for (i in listOf(5, 9, 13, 17, 21, 17, 13, 9, 5, 1)) {
            val direction = if (!descending) Key.DirectionDown else Key.DirectionUp
            compose.onNode(isFocused()).performKeyInput { pressKey(direction) }
            compose.onNodeWithText("Poster $i").assertIsFocused()
            if (i == 21) descending = true
        }
        // Repeat without waiting for Compose to settle between remote presses.
        compose.onNode(isFocused()).performKeyInput { repeat(12) { pressKey(Key.DirectionDown) } }
        compose.onNodeWithText("Poster 49").assertIsFocused()
        compose.onNode(isFocused()).performKeyInput { repeat(13) { pressKey(Key.DirectionUp) } }
        compose.onNodeWithText("Poster 1").assertIsFocused()
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Poster 2").assertIsFocused()
    }

    @Test fun homeWithoutShelvesCanOpenLiveWithRemote() {
        var opened = false
        compose.setContent {
            CompositionLocalProvider(LocalStrings provides ArStrings, LocalLayoutDirection provides LayoutDirection.Rtl) {
                MoTheme {
                    Box(Modifier.size(520.dp, 230.dp)) {
                        HomeBrowseState(false, Color(0xFFFF9248), { opened = true }, Modifier.matchParentSize())
                    }
                }
            }
        }
        compose.onNodeWithText(ArStrings.navLive).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText(ArStrings.navLive).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertTrue(opened) }
    }
}
