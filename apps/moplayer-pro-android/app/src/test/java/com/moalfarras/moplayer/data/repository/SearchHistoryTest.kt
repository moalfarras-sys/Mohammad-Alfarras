package com.moalfarras.moplayer.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchHistoryTest {
    @Test
    fun aHalfTypedLastWordRemembersTheOpenedTitleWithoutEpisodeOrQualityTags() {
        assertEquals("على صفيح ساخن", searchHistoryEntry("على ص", "على صفيح ساخن"))
        assertEquals("اللعبة", searchHistoryEntry("الل ع", "اللعبة-S1.E6"))
        assertEquals("الشاطر", searchHistoryEntry("الشا ط", "الشاطر - FHD"))
        assertEquals("نور", searchHistoryEntry("نو ر", "نور.S01.E1"))
    }

    @Test
    fun aFinishedQueryIsKeptAsTyped() {
        assertEquals("حب اسود", searchHistoryEntry("  حب   اسود ", "حب أسود - الحلقة 3"))
        assertEquals("mbc", searchHistoryEntry("mbc", "MBC 1 HD"))
        assertEquals("يوم و", searchHistoryEntry("يوم و", null))
    }

    @Test
    fun prefixesAndSpellingVariantsCollapseIntoTheLongestForm() {
        // The real TCL history: "يوم و" and "يوم وش" were two entries.
        assertEquals(
            listOf("يوم وش", "من اج", "على ص"),
            collapseSearchHistory(listOf("يوم وش", "يوم و", "من اج", "على ص")),
        )
        assertEquals(listOf("الجزيرة الوثائقية"), mergeSearchHistory(listOf("الجزيره"), "الجزيرة الوثائقية"))
        assertEquals(listOf("أخبار"), mergeSearchHistory(listOf("اخبار"), "أخبار"))
        assertEquals(listOf("MBC 2", "bein"), mergeSearchHistory(listOf("bein", "mbc"), "MBC 2"))
    }

    @Test
    fun aShorterRepeatKeepsTheLongerEntryAtTheFront() {
        assertEquals(listOf("one piece", "news"), mergeSearchHistory(listOf("news", "one piece"), "one"))
    }

    @Test
    fun channelNumbersRemainDistinctAndComplete() {
        assertEquals("MBC 2", searchHistoryEntry("MBC 2", "MBC 2 Egypt HD"))
        assertEquals(listOf("MBC ٢", "MBC 20", "2", "21"),
            collapseSearchHistory(listOf("MBC ٢", "MBC 20", "mbc 2", "2", "21")))
    }

    @Test
    fun historyIsCappedAndIgnoresBlankEntries() {
        val many = (1..15).map { "query $it x" }
        assertEquals(10, mergeSearchHistory(many, "fresh").size)
        assertEquals(listOf("a1"), collapseSearchHistory(listOf("", "  ", "a1")))
    }
}
