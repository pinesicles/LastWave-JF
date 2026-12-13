package com.lastwave.wear.data

import com.lastwave.core.sync.WearLyricLine
import com.lastwave.core.sync.WearLyricsPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lyrics straight from the web (LRCLIB), for when the phone can't provide them: the watch is playing by itself,
 * the phone is out of range, or the phone has no lyrics for the song. Time-synced lines when available.
 */
class WearWebLyrics(private val client: OkHttpClient) {

    suspend fun fetch(songId: String, title: String, artist: String, album: String?, durationSec: Int?): WearLyricsPayload? =
        withContext(Dispatchers.IO) {
            if (title.isBlank()) return@withContext null
            runCatching {
                val exact = get("get") {
                    addQueryParameter("track_name", title)
                    addQueryParameter("artist_name", artist)
                    if (!album.isNullOrBlank()) addQueryParameter("album_name", album)
                    if (durationSec != null && durationSec > 0) addQueryParameter("duration", durationSec.toString())
                }?.let { JSONObject(it) }
                val hit = exact ?: search(title, artist, durationSec)
                hit?.let { toPayload(songId, it) }
            }.getOrNull()
        }

    private fun search(title: String, artist: String, durationSec: Int?): JSONObject? {
        val body = get("search") {
            addQueryParameter("track_name", title)
            if (artist.isNotBlank()) addQueryParameter("artist_name", artist)
        } ?: return null
        val all = JSONArray(body)
        val list = (0 until all.length()).map { all.getJSONObject(it) }
        // Prefer a synced result whose length is close to the song's.
        return list.sortedWith(
            compareByDescending<JSONObject> { !it.optString("syncedLyrics").isNullOrBlank() && it.optString("syncedLyrics") != "null" }
                .thenBy { if (durationSec == null) 0.0 else kotlin.math.abs(it.optDouble("duration", 0.0) - durationSec) },
        ).firstOrNull()
    }

    private fun get(path: String, params: okhttp3.HttpUrl.Builder.() -> Unit): String? {
        val url = "https://lrclib.net/api/$path".toHttpUrl().newBuilder().apply(params).build()
        val request = Request.Builder().url(url).header("User-Agent", "LastWave Wear (JellyWave)").build()
        client.newCall(request).execute().use { r -> return if (r.isSuccessful) r.body?.string() else null }
    }

    private fun toPayload(songId: String, o: JSONObject): WearLyricsPayload? {
        if (o.optBoolean("instrumental")) return WearLyricsPayload(songId, isInstrumental = true, source = "LRCLIB")
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        val plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
        val lines = synced?.let(::parseLrc).orEmpty().take(MAX_LINES)
        if (lines.isEmpty() && plain == null) return null
        return WearLyricsPayload(
            songId = songId, isSynced = lines.isNotEmpty(), startIndex = 0, totalLines = lines.size,
            lines = lines, plainLyrics = plain ?: lines.joinToString("\n") { it.text }, source = "LRCLIB",
        )
    }

    companion object {
        private const val MAX_LINES = 400
        private val STAMP = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")

        /** "[01:23.45] text" lines into timed lines. A line may carry several stamps. */
        internal fun parseLrc(lrc: String): List<WearLyricLine> = lrc.lineSequence().flatMap { raw ->
            val stamps = STAMP.findAll(raw).toList()
            if (stamps.isEmpty()) return@flatMap emptySequence()
            val text = raw.substring(stamps.last().range.last + 1).trim()
            if (text.isEmpty()) return@flatMap emptySequence()
            stamps.asSequence().map { m ->
                val frac = m.groupValues[3]
                val ms = if (frac.isEmpty()) 0L else (frac.padEnd(3, '0').take(3)).toLong()
                WearLyricLine((m.groupValues[1].toLong() * 60 + m.groupValues[2].toLong()) * 1000 + ms, text.take(300))
            }
        }.sortedBy { it.timeMs }.toList()
    }
}
