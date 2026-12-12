package com.lastwave.app.data.behind

import kotlin.math.ln

/**
 * "In short": condenses what was written about a song (the story, the lyric annotations) into its few most central
 * sentences. TextRank: sentences that share the most wording with the rest score highest. No model, no network,
 * instant, and it only ever quotes sentences that exist in the source.
 */
object SongMeaning {
    private val stop = setOf(
        "the", "a", "an", "and", "or", "but", "of", "to", "in", "on", "at", "for", "with", "from", "by", "as", "is", "are", "was", "were",
        "be", "been", "it", "its", "this", "that", "these", "those", "he", "she", "they", "his", "her", "their", "i", "you", "we", "me",
        "my", "your", "our", "not", "so", "if", "then", "than", "which", "who", "whom", "also", "has", "have", "had", "will", "would",
    )

    private fun words(s: String): Set<String> =
        Regex("[\\p{L}\\p{Nd}']+").findAll(s.lowercase()).map { it.value }.filter { it.length > 2 && it !in stop }.toSet()

    private fun sentences(text: String): List<String> =
        text.replace(Regex("\\s+"), " ").split(Regex("(?<=[.!?])\\s+(?=[\"“‘'(]?\\p{Lu})"))
            .map { it.trim() }.filter { it.length in 30..320 }.distinct()

    /** The [count] most central sentences of [texts] in their original order, or empty when there is too little to condense. */
    fun summarize(texts: List<String>, count: Int = 3): List<String> {
        val all = texts.flatMap { sentences(it) }.distinct()
        if (all.size <= count + 1) return emptyList()
        val w = all.map { words(it) }
        val n = all.size
        val sim = Array(n) { DoubleArray(n) }
        for (i in 0 until n) for (j in i + 1 until n) {
            val common = w[i].intersect(w[j]).size
            if (common == 0) continue
            val s = common / (ln(w[i].size + 1.0) + ln(w[j].size + 1.0)).coerceAtLeast(0.5)
            sim[i][j] = s; sim[j][i] = s
        }
        val out = DoubleArray(n) { sim[it].sum() }
        var score = DoubleArray(n) { 1.0 }
        repeat(30) {
            score = DoubleArray(n) { i ->
                0.15 + 0.85 * (0 until n).sumOf { j -> if (out[j] > 0 && sim[j][i] > 0) sim[j][i] / out[j] * score[j] else 0.0 }
            }
        }
        return score.indices.sortedByDescending { score[it] }.take(count).sorted().map { all[it] }
    }
}
