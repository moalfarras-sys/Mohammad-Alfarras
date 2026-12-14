package com.moalfarras.moplayer.data.repository

import com.moalfarras.moplayer.data.db.SearchText

internal const val SEARCH_HISTORY_LIMIT = 10
private const val HISTORY_TITLE_MAX_WORDS = 5

/** "S1.E6", " - S01E02", ".S01.E1", "FHD", "4K" and similar tails that are not part of a title. */
private val TitleNoise = Regex(
    """(?i)([\s._\-|]*S\d{1,2}[\s._\-]*E\d{1,4}.*$)|([\s._\-|]+(FHD|UHD|HD|SD|4K|HEVC|H\.?265)\b.*$)""",
)

/**
 * What to remember when a search is committed. Opening a result often happens while the last word
 * is still half typed ("يوم و", "على ص"): then the opened title says what the viewer was looking
 * for, without episode or quality tags, so the history holds "على صفيح ساخن" instead of a fragment.
 */
internal fun searchHistoryEntry(typed: String, openedTitle: String?): String {
    val query = typed.trim().replace(Regex("\\s+"), " ")
    val title = openedTitle?.let(::historyTitle).orEmpty()
    val words = query.split(' ').filter { it.isNotEmpty() }
    val unfinished = words.size > 1 && words.last().singleOrNull()?.isLetter() == true
    return if (unfinished && title.isNotEmpty()) title else query
}

private fun historyTitle(raw: String): String =
    raw.replace(TitleNoise, "")
        .replace(Regex("[._]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '-', '|', ':')
        .split(' ')
        .take(HISTORY_TITLE_MAX_WORDS)
        .joinToString(" ")

/**
 * Adds [entry] to the front of [existing]. Entries that only differ by spelling (Arabic letter
 * forms, case) or are a prefix of another collapse into the longest one, so "يوم و" and "يوم وش"
 * become a single "يوم وش".
 */
internal fun mergeSearchHistory(existing: List<String>, entry: String, limit: Int = SEARCH_HISTORY_LIMIT): List<String> {
    val clean = entry.trim()
    if (clean.isEmpty()) return collapseSearchHistory(existing, limit)
    return collapseSearchHistory(listOf(clean) + existing, limit)
}

/** The history newest first, with prefix and spelling duplicates folded into the longest form. */
internal fun collapseSearchHistory(entries: List<String>, limit: Int = SEARCH_HISTORY_LIMIT): List<String> {
    val kept = mutableListOf<Pair<String, String>>() // shown text to normalized key, newest position first
    for (raw in entries) {
        val text = raw.trim()
        val key = SearchText.normalize(text)
        if (key.isEmpty()) continue
        // Numeric endings identify different channels, e.g. MBC 2 and MBC 20.
        val related = kept.indexOfFirst { (_, other) ->
            key == other || (!key.last().isDigit() && other.startsWith(key)) ||
                (!other.last().isDigit() && key.startsWith(other))
        }
        when {
            related < 0 -> kept += text to key
            // A longer form keeps the newer position of the pair.
            key.length > kept[related].second.length -> kept[related] = text to key
        }
    }
    return kept.map { it.first }.take(limit)
}
