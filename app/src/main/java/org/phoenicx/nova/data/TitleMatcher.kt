package org.phoenicx.nova.data

import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Typo suggestions built only from the signed-in user's accessible library titles. */
object TitleMatcher {
    data class Suggestion(val title: String, val confidence: Double)

    private val combiningMarks = Regex("\\p{M}+")
    private val apostrophes = Regex("['’]")
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private val spaces = Regex("\\s+")

    fun normalize(title: String): String = Normalizer.normalize(title, Normalizer.Form.NFKD)
        .replace(combiningMarks, "")
        .lowercase(Locale.ROOT)
        .replace(apostrophes, "")
        .replace(separators, " ")
        .trim()
        .replace(spaces, " ")

    /** A result the server already found: avoid prompting with redundant corrections. */
    fun isDirectMatch(query: String, title: String): Boolean {
        val q = normalize(query)
        val t = normalize(title)
        return q.isNotBlank() && (t == q || t.contains(q))
    }

    fun suggest(query: String, titles: List<String>, limit: Int = 4): List<Suggestion> {
        val q = normalize(query)
        if (q.length < 3 || limit <= 0) return emptyList()
        val queryTokens = q.split(' ').filter { it.length > 1 }
        if (queryTokens.isEmpty()) return emptyList()
        return titles.asSequence().mapNotNull { title ->
            val candidate = normalize(title)
            if (candidate == q || candidate.isBlank()) return@mapNotNull null
            val words = candidate.split(' ').filter { it.isNotBlank() }
            val similarities = queryTokens.map { token -> words.maxOfOrNull { tokenSimilarity(token, it) } ?: 0.0 }
            if (similarities.any { it < 0.65 }) return@mapNotNull null
            val weight = queryTokens.sumOf { it.length }.toDouble()
            val total = queryTokens.zip(similarities).sumOf { (token, score) -> token.length * score } / weight
            val extraWords = (words.size - queryTokens.size).coerceAtLeast(0)
            val score = total - min(0.10, extraWords * 0.012)
            if (score < 0.76) null else Suggestion(title, score)
        }.distinctBy { normalize(it.title) }
            .sortedWith(compareByDescending<Suggestion> { it.confidence }.thenBy { it.title.length }.thenBy { it.title })
            .take(limit).toList()
    }

    private fun tokenSimilarity(input: String, word: String): Double {
        if (input == word) return 1.0
        if (input.length >= 3 && word.startsWith(input)) return 0.92
        if (word.length >= 4 && input.startsWith(word)) return 0.81
        if (input.length < 3 || word.length < 3) return 0.0
        val maxLength = max(input.length, word.length)
        if (kotlin.math.abs(input.length - word.length) > max(2, maxLength / 3)) return 0.0
        val edits = transpositionDistance(input, word)
        return (1.0 - edits.toDouble() / maxLength).coerceAtLeast(0.0)
    }

    /** An adjacent character swap (e.g. nartuo -> naruto) counts as one edit. */
    private fun transpositionDistance(a: String, b: String): Int {
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            var value = min(min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                value = min(value, dp[i - 2][j - 2] + 1)
            }
            dp[i][j] = value
        }
        return dp[a.length][b.length]
    }
}
