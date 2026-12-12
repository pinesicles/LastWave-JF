package com.lastwave.app.data.behind

/** The lines a song keeps coming back to and the words that carry it. Instant, offline, nothing to download. */
object LyricHooks {
    class Result(val hooks: List<String>, val words: List<String>)

    private val stop = setOf(
        "the", "and", "you", "your", "that", "this", "with", "for", "but", "not", "are", "was", "were", "have", "has", "had", "its",
        "i'm", "i'll", "i've", "don't", "can't", "just", "like", "got", "get", "all", "now", "oh", "yeah", "ooh", "ah", "na", "la",
        "she", "her", "him", "his", "they", "them", "what", "when", "where", "who", "how", "why", "from", "into", "out", "over",
        "than", "then", "too", "very", "will", "would", "could", "should", "gonna", "wanna", "cause", "come", "say", "said",
        "let", "know", "baby", "one", "way", "make", "take", "back", "down", "away", "still", "never", "always", "been",
    )

    fun analyse(lyrics: String): Result? {
        val lines = lyrics.lines().map { it.trim() }.filter { it.length >= 8 && !it.startsWith("[") }
        if (lines.size < 6) return null
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        for (l in lines) {
            val k = l.lowercase().replace(Regex("[^\\p{L}\\p{Nd}' ]"), "").trim()
            if (k.isEmpty()) continue
            val prev = counts[k]
            counts[k] = (prev?.first ?: l) to ((prev?.second ?: 0) + 1)
        }
        val hooks = counts.values.filter { it.second >= 2 }.sortedByDescending { it.second }.take(3).map { it.first }
        val freq = HashMap<String, Int>()
        for (l in lines) for (w in Regex("[\\p{L}']+").findAll(l.lowercase()).map { it.value }) {
            if (w.length > 3 && w !in stop) freq[w] = (freq[w] ?: 0) + 1
        }
        val words = freq.filter { it.value >= 3 }.entries.sortedByDescending { it.value }.take(6).map { it.key }
        return if (hooks.isEmpty() && words.isEmpty()) null else Result(hooks, words)
    }
}
