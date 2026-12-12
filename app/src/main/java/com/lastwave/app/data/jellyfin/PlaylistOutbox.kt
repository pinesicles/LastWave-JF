package com.lastwave.app.data.jellyfin

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Songs added to a playlist while the server couldn't be reached. They are kept on the phone (and shown in the cached
 * playlist straight away) and sent to the server when it is back.
 */
@Singleton
class PlaylistOutbox @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("jw_playlist_outbox", Context.MODE_PRIVATE)
    private val lock = Any()

    private fun read(): List<Pair<String, String>> = synchronized(lock) {
        runCatching {
            val a = JSONArray(prefs.getString("items", "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getString("p") to o.getString("t") } }
        }.getOrDefault(emptyList())
    }

    private fun write(items: List<Pair<String, String>>) = synchronized(lock) {
        val a = JSONArray()
        items.forEach { (p, t) -> a.put(JSONObject().put("p", p).put("t", t)) }
        prefs.edit().putString("items", a.toString()).apply()
    }

    fun enqueue(playlistId: String, trackIds: List<String>) = synchronized(lock) {
        val have = read()
        write(have + trackIds.filter { id -> have.none { it.first == playlistId && it.second == id } }.map { playlistId to it })
    }

    fun count(): Int = read().size

    /** Sends everything that is waiting through [send], one playlist at a time. Returns how many songs were delivered. */
    suspend fun flush(send: suspend (playlistId: String, trackIds: List<String>) -> Unit): Int {
        var delivered = 0
        for ((playlistId, entries) in read().groupBy({ it.first }, { it.second })) {
            val ids = entries.distinct()
            try {
                send(playlistId, ids)
                remove(playlistId, ids)
                delivered += ids.size
            } catch (e: JellyfinException) {
                // Server unreachable: keep everything and try again later. Any other answer (a deleted playlist,
                // a song the server no longer has) can never succeed, so drop it instead of retrying forever.
                if (e.cause is java.io.IOException) return delivered
                remove(playlistId, ids)
            }
        }
        return delivered
    }

    private fun remove(playlistId: String, ids: List<String>) = synchronized(lock) {
        write(read().filterNot { it.first == playlistId && it.second in ids })
    }
}
