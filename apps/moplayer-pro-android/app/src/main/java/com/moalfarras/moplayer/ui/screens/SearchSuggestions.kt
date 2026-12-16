package com.moalfarras.moplayer.ui.screens

import com.moalfarras.moplayer.data.db.SearchText

/** A single typo in a recent search. Never substitute another channel number or auto-play. */
internal fun closestRecentQuery(query: String, history: List<String>): String? {
    val typed = SearchText.normalize(query)
    if (typed.length !in 4..80) return null
    return history.firstOrNull { candidate ->
        val known = SearchText.normalize(candidate)
        if (typed == known || kotlin.math.abs(typed.length - known.length) > 1 ||
            typed.filter(Char::isDigit) != known.filter(Char::isDigit)) return@firstOrNull false
        val i = typed.commonPrefixWith(known).length
        when {
            typed.length < known.length -> typed.drop(i) == known.drop(i + 1)
            typed.length > known.length -> typed.drop(i + 1) == known.drop(i)
            else -> typed.drop(i + 1) == known.drop(i + 1) ||
                (i + 1 < typed.length && typed[i] == known[i + 1] && typed[i + 1] == known[i] &&
                    typed.drop(i + 2) == known.drop(i + 2))
        }
    }
}
