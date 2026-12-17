package com.lastwave.app.data.dj

import android.content.Context
import com.lastwave.app.data.behind.LyricMeaning
import com.lastwave.app.playback.PlayableTrack

/**
 * Fresh wording for the DJ's and radio host's lines, written by the on-device model. The templates in [DjScript] always exist
 * first and play if this is too slow or its answer doesn't check out, so a weak model can only ever make a line nicer, never wrong.
 */
object DjWriter {
    private fun nm(t: PlayableTrack) = "${DjScript.say(t.title)} by ${DjScript.sayArtist(t.artist)}"
    private fun mentions(line: String, t: PlayableTrack): Boolean {
        val l = line.lowercase()
        return DjScript.say(t.title).lowercase() in l && DjScript.sayArtist(t.artist).lowercase().split(' ').first() in l
    }

    // Lines already said, and a random manner for each new one, so a long session never repeats an opener or a rhythm.
    private val recent = ArrayDeque<String>()
    private val manners = listOf("upbeat and punchy", "smooth and relaxed", "playful", "short and casual", "like a late-night radio host", "warm and friendly", "confident, like a club DJ")
    private fun manner() = "Sound ${manners.random()}. Use ${listOf("one short sentence", "two short sentences").random()}."
    private fun avoid() = if (recent.isEmpty()) "" else "\nDo not begin like any of these earlier lines: " + recent.joinToString(" | ") { "\"${it.take(40)}\"" }
    private fun remember(line: String) { recent.addLast(line); while (recent.size > 5) recent.removeFirst() }

    /** "Now it's time for some high energy tracks" style announcement of a category change. */
    suspend fun swap(c: Context, topic: String, cur: PlayableTrack): String? {
        val line = LyricMeaning.get(c).host(
            "You are a warm, upbeat radio DJ. Write one or two short spoken sentences announcing a change of music, for example " +
                "\"Now it's time for some high energy tracks\" or \"Let's switch it up and move on to some jazz\". Plain words, no emoji, no lists.",
            "The music is changing to: $topic.\nThe song starting is ${nm(cur)}.\nYou may name the song once, exactly as written. ${manner()}${avoid()}",
        ) ?: return null
        // The topic's key word must survive, and any song named must be the right one.
        val key = topic.removePrefix("some ").removePrefix("something ").split(' ').firstOrNull { it.length > 3 }?.lowercase()
        return line.takeIf { key == null || key in it.lowercase() }?.also { remember(it) }
    }

    /** Back-announce [prev], introduce [cur], tease [next]. */
    suspend fun radio(c: Context, station: String?, cur: PlayableTrack, prev: PlayableTrack?, next: PlayableTrack?): String? {
        val line = LyricMeaning.get(c).host(
            "You are a friendly radio host. Write what you say on air between two songs in at most three short spoken sentences: " +
                "say what just played, then introduce the artist and the song starting now, and tease the next one if given. " +
                "Example: \"That was Song A by Artist A, finishing off. Now it's time for Artist B, starting with Song B.\" " +
                "Use the titles and names exactly as written, add no facts, no emoji, no lists.",
            buildString {
                station?.let { append("Station: $it\n") }
                prev?.let { append("Just played: ${nm(it)}\n") }
                append("Now starting: ${nm(cur)}\n")
                next?.let { append("Next: ${nm(it)}\n") }
                append("${manner()} ${listOf("Open with the song that just played.", "Open with the artist now starting.", "Open with a short reaction to the last song.").random()}${avoid()}")
            },
        ) ?: return null
        // Every song it names must be a real one from the facts, and the current one has to be there.
        return line.takeIf { mentions(it, cur) }?.also { remember(it) }
    }
}
