package com.lastwave.app.data.lyrics

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Who sings each line, for songs with more than one artist. Genius labels its sections ("[Verse 2: Rihanna]"); this reads
 * those labels and lines them up with the synced lyrics, so the views can tint each singer's lines. A line's
 * [LyricLine.singer] is the artist's place in the track's artist list + 1, or 0 for shared / unknown lines.
 * Needs the Genius page once (saved on the phone afterwards, so it works offline later). Gives up (null) when the track has one
 * artist, the labels don't name two of its artists, or fewer than half the lines could be matched, so a wrong guess never shows.
 */
@Singleton
class LyricSingers @Inject constructor(
    @ApplicationContext private val context: Context,
    private val genius: GeniusLyricsApi,
) {
    private val dir = File(context.filesDir, "singers").apply { mkdirs() }

    private class G(val norm: String, val singer: Int)

    suspend fun paint(lines: List<LyricLine>, title: String, artist: String): List<LyricLine>? = withContext(Dispatchers.Default) {
        val artists = splitArtists(artist)
        if (artists.size < 2 || lines.isEmpty()) return@withContext null
        val raw = rawGenius(title, artist) ?: return@withContext null
        val g = parse(raw, artists)
        if (g.map { it.singer }.filter { it > 0 }.toSet().size < 2) return@withContext null

        var ptr = 0
        var matched = 0
        var last = 0
        val out = lines.map { l ->
            val n = norm(l.text)
            var hit = -1
            if (n.isNotEmpty()) for (j in ptr until minOf(g.size, ptr + 8)) {
                val m = g[j].norm
                if (m == n || (n.length >= 8 && m.length >= 8 && (m.startsWith(n) || n.startsWith(m)))) { hit = j; break }
            }
            if (hit >= 0) { ptr = hit + 1; matched++; last = g[hit].singer }
            // A line with no match (a backing vocal, a changed word) stays with whoever was singing before it.
            l.copy(singer = last)
        }
        if (matched * 2 < lines.size) null else out
    }

    private suspend fun rawGenius(title: String, artist: String): String? {
        val f = File(dir, MessageDigest.getInstance("MD5").digest("$title|$artist".lowercase().toByteArray()).joinToString("") { "%02x".format(it) } + ".txt")
        if (f.exists()) return f.readText().ifBlank { null }
        val text = runCatching { genius.fetchLyrics(title, artist) }.getOrNull()
        // Only a real answer is saved: offline (null from a failed request) tries again next time.
        if (text != null) f.writeText(text)
        return text
    }

    private fun parse(raw: String, artists: List<String>): List<G> {
        val out = ArrayList<G>()
        var who = 0
        for (row in raw.lines().map { it.trim() }) {
            if (row.isEmpty()) continue
            if (row.startsWith("[") && row.endsWith("]")) {
                val names = row.substring(1, row.length - 1).substringAfter(':', "")
                val ids = names.split(Regex("""\s*(?:&|,|\+|\band\b|\bx\b|/)\s*""", RegexOption.IGNORE_CASE)).mapNotNull { n ->
                    val k = norm(n)
                    artists.indexOfFirst { k.isNotEmpty() && (it.contains(k) || k.contains(it)) }.takeIf { it >= 0 }
                }.toSet()
                // One named singer colours the section; two or none leaves it in the default colour.
                who = if (ids.size == 1) ids.first() + 1 else 0
                continue
            }
            out += G(norm(row), who)
        }
        return out
    }

    companion object {
        private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        /** The artists as written ("A", "B", ...), in the same order and with the same splitting as [splitArtists]; singer N is entry N-1. */
        fun displayArtists(artist: String): List<String> =
            artist.split(SPLIT).map { it.trim() }.filter { norm(it).isNotEmpty() }.distinctBy { norm(it) }

        private val SPLIT = Regex("""\s*(?:,|&|;|/|\bfeat\.?|\bft\.?|\bfeaturing\b|\bwith\b|\bx\b|\band\b)\s*""", RegexOption.IGNORE_CASE)

        /** "A, B & C feat. D" -> normalised names; the album-artist part before "feat" counts as an artist too. */
        fun splitArtists(artist: String): List<String> =
            artist.split(SPLIT)
                .map { norm(it) }.filter { it.isNotEmpty() }.distinct()
    }
}
