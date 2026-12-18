package com.mo.moplayer.data.repository

import java.util.Locale

/** Second pass only after a miss. Never replace the viewer's text or fetch a whole catalogue. */
internal object TitleRecovery {
    private val words = Regex("""[\p{L}\p{M}\p{N}]+""")
    private val marks = Regex("""[\u0640\u064B-\u065F\u0670]""")

    private fun tokens(text: String): List<String> =
        words.findAll(text.take(240).lowercase(Locale.ROOT)).map { it.value }.take(12).toList()

    private fun fold(word: String) = marks.replace(word, "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
        .replace('ى', 'ي').replace('ة', 'ه')
        .map { if (it.isDigit()) it.digitToInt().digitToChar() else it }.joinToString("")

    // Only letter/number prefixes enter MATCH. Constrain the candidate set before comparing words.
    fun prefixQuery(input: String): String {
        if (input.length !in 3..120) return ""
        val raw = tokens(input)
        val prefixes = linkedSetOf<String>()
        for (word in raw.sortedByDescending { it.length }.take(3)) {
            val key = fold(word)
            if (key.length < 3 || key.none { it.isLetter() }) continue
            val prefix = key.take(if (key.length >= 6) 3 else 2)
            prefixes += word.take(2)
            prefixes += prefix
            if (prefix.startsWith('ا')) {
                for (alef in "أإآ") prefixes += alef + prefix.drop(1)
            }
        }
        return prefixes.take(10).joinToString(" OR ") { it + "*" }
    }

    /** Require each query token. One typo is allowed across the title, never on a number. */
    fun matches(input: String, title: String): Boolean {
        val wanted = tokens(input).map(::fold).distinct()
        val options = tokens(title).map(::fold).toMutableList()
        if (wanted.isEmpty() || wanted.any { it.isBlank() }) return false
        var miss = false
        for (word in wanted.sortedByDescending { it.length }) {
            val exact = options.indexOfFirst { it.startsWith(word) }
            if (exact >= 0) {
                options.removeAt(exact)
                continue
            }
            if (miss || word.length !in 4..40 || word.any { it.isDigit() }) return false
            val near = options.indexOfFirst { it.none(Char::isDigit) && oneEdit(word, it) }
            if (near < 0) return false
            options.removeAt(near)
            miss = true
        }
        return true
    }

    private fun oneEdit(a: String, b: String): Boolean {
        if (a.length > b.length) return oneEdit(b, a)
        if (b.length - a.length > 1) return false
        val i = a.indices.firstOrNull { a[it] != b[it] } ?: return true
        if (a.length < b.length) return a.substring(i) == b.substring(i + 1)
        if (a.substring(i + 1) == b.substring(i + 1)) return true
        return i + 1 < a.length && a[i] == b[i + 1] && a[i + 1] == b[i] &&
            a.substring(i + 2) == b.substring(i + 2)
    }
}
