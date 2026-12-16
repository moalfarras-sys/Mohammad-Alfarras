package com.moalfarras.moplayer.ui.screens

import com.moalfarras.moplayer.domain.model.Category
import com.moalfarras.moplayer.domain.model.ContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchHelpersTest {
    @Test
    fun spokenQueriesDropDictationPunctuationAndBlankAlternatives() {
        assertEquals("MBC 1", voiceSearchQuery(listOf("  MBC 1. ", "mbc one")))
        assertEquals("الجزيرة الوثائقية", voiceSearchQuery(listOf("", null, "الجزيرة   الوثائقية؟")))
        assertEquals("beIN Sports", voiceSearchQuery(listOf("beIN Sports!")))
        assertNull(voiceSearchQuery(listOf(" ", "...")))
        assertNull(voiceSearchQuery(null))
        assertEquals(80, voiceSearchQuery(listOf("a".repeat(200)))!!.length)
    }

    @Test
    fun groupFilterFoldsArabicAndLatinSpellingsAndNeedsEveryWord() {
        val groups = listOf(
            group("1", "عربي | رياضة"),
            group("2", "AR | beIN SPORTS 4K"),
            group("3", "عربي | أخبار"),
            group("4", "DE | Sport"),
        )
        // Taa marbuta and hamza forms fold: "رياضه" finds "رياضة", "اخبار" finds "أخبار".
        assertEquals(listOf("1"), filterCategories(groups, "رياضه").map { it.id })
        assertEquals(listOf("3"), filterCategories(groups, "اخبار").map { it.id })
        assertEquals(listOf("2"), filterCategories(groups, "bein 4k").map { it.id })
        assertEquals(listOf("2", "4"), filterCategories(groups, "sport").map { it.id })
        assertEquals(groups, filterCategories(groups, "   "))
        assertEquals(emptyList<Category>(), filterCategories(groups, "kids"))
    }

    private fun group(id: String, name: String) = Category(id = id, serverId = 1, type = ContentType.LIVE, name = name)

    @Test fun recentCorrectionsAcceptOneEditAndKeepChannelNumbers() {
        val recent = listOf("الكبير", "Game", "MBC 2")
        org.junit.Assert.assertEquals("الكبير", closestRecentQuery("الكبر", recent))
        org.junit.Assert.assertEquals("Game", closestRecentQuery("gmae", recent))
        org.junit.Assert.assertNull(closestRecentQuery("MBC 1", recent))
        org.junit.Assert.assertNull(closestRecentQuery("الكبير", recent))
    }
}
