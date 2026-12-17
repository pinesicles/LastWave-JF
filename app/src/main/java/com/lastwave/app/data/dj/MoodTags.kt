package com.lastwave.app.data.dj

import android.content.Context
import com.lastwave.app.data.behind.LyricMeaning
import com.lastwave.app.data.taste.PlayStats
import com.lastwave.app.playback.PlayableTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * What mood each song suits, written once by the on-device model from its lyrics and genres and remembered. The DJ's mood
 * scoring uses it next to genre, measured energy and what you taught it. Songs are tagged slowly in the background as the DJ
 * meets them, so a mood session gets better the more you use it.
 */
object MoodTags {
    val MOODS = listOf("chill", "energetic", "happy", "melancholy", "focus", "party", "sleep")
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("jw_mood_tags", Context.MODE_PRIVATE)
    private fun key(t: PlayableTrack) = PlayStats.trackKeyOf(t.title, t.artist)

    /** The song's moods, empty if the model couldn't tell, null if it hasn't been tagged yet. */
    fun get(c: Context, t: PlayableTrack): List<String>? =
        prefs(c).getString(key(t), null)?.split(',')?.filter { it.isNotBlank() }

    private val pending = ConcurrentHashMap<String, Pair<PlayableTrack, List<String>>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** Queues an untagged song for the background tagger (does nothing when the phone model isn't set up). */
    fun request(c: Context, t: PlayableTrack, genres: List<String>) {
        val m = LyricMeaning.get(c)
        if (!m.ready || !m.smallJobs || pending.size >= 60) return
        val k = key(t)
        if (prefs(c).contains(k)) return
        pending.putIfAbsent(k, t to genres)
        if (job?.isActive == true) return
        job = scope.launch {
            var done = 0
            // A few dozen per run, with a pause between, so tagging never keeps the phone busy.
            while (done < 40) {
                val k2 = pending.keys.firstOrNull() ?: break
                val (track, g) = pending.remove(k2) ?: continue
                val tags = runCatching { m.tagMood(track, g, MOODS) }.getOrNull() ?: break
                prefs(c).edit().putString(k2, tags.joinToString(",")).apply()
                done++
                delay(3_000)
            }
        }
    }
}
