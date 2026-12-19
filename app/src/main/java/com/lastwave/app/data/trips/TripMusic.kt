package com.lastwave.app.data.trips

import android.content.Context
import com.lastwave.app.data.jellyfin.JellyfinRepository
import com.lastwave.app.data.stats.PlayHistory
import com.lastwave.app.data.taste.TasteEngine
import com.lastwave.app.playback.PlayableTrack
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.Calendar

/** What you listened to while travelling: the plays that fall inside a trip (a minute either side), most-played first. */
object TripMusic {
    @EntryPoint @InstallIn(SingletonComponent::class)
    interface E { fun history(): PlayHistory; fun repo(): JellyfinRepository; fun search(): com.lastwave.app.data.search.SearchRepository }

    private const val SLACK = 60_000L

    /** Songs played during [trips], ordered by how many of those trips they showed up in or were repeated. */
    fun songs(c: Context, trips: List<JwTrips.Trip>): List<PlayHistory.Play> {
        val plays = runCatching { EntryPointAccessors.fromApplication(c.applicationContext, E::class.java).history().all() }.getOrNull() ?: return emptyList()
        return plays.filter { p -> trips.any { p.ts in (it.start - SLACK)..(it.end + SLACK) } }
            .groupBy { TasteEngine.norm(it.title) + "|" + TasteEngine.norm(TasteEngine.artistsOf(it.artist).firstOrNull() ?: it.artist) }
            .values.sortedByDescending { it.size }.map { it.first() }
    }

    /** The same trips under one label ("To work" every morning is one soundtrack). Unlabelled trips stand alone. */
    fun sameLabel(all: List<JwTrips.Trip>, t: JwTrips.Trip): List<JwTrips.Trip> = if (t.label.isBlank()) listOf(t) else all.filter { it.label == t.label }

    /** Playable tracks: from the Jellyfin library when it has the song, otherwise the matching YouTube Music result; unmatched songs are skipped. */
    suspend fun playable(c: Context, songs: List<PlayHistory.Play>, max: Int = 40): List<PlayableTrack> {
        val e = runCatching { EntryPointAccessors.fromApplication(c.applicationContext, E::class.java) }.getOrNull() ?: return emptyList()
        val out = ArrayList<PlayableTrack>()
        for (p in songs) {
            if (out.size >= max) break
            val t = runCatching { e.repo().findSong(p.title, p.artist) }.getOrNull() ?: youtube(e, p) ?: continue
            out += t
        }
        return out
    }

    private suspend fun youtube(e: E, p: PlayHistory.Play): PlayableTrack? {
        val hit = runCatching {
            kotlinx.coroutines.withTimeoutOrNull(6_000L) { e.search().search(com.lastwave.app.data.search.SearchTab.TRACKS, "${p.title} ${p.artist}") }
        }.getOrNull().orEmpty().firstOrNull { !it.videoId.isNullOrBlank() && TasteEngine.norm(it.name) == TasteEngine.norm(p.title) } ?: return null
        return PlayableTrack(title = hit.name, artist = hit.artist.orEmpty(), album = hit.subtitle, artworkUrl = hit.artworkUrl, videoId = hit.videoId, durationMs = hit.durationMs)
    }

    /** Labels of trips you make regularly (3+ on the same kind of day) that usually start within [aheadMs] from [now]. */
    fun dueLabels(all: List<JwTrips.Trip>, now: Long, aheadMs: Long): List<String> {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        fun weekend(ts: Long) = Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.DAY_OF_WEEK).let { it == Calendar.SATURDAY || it == Calendar.SUNDAY }
        val today = weekend(now)
        return all.filter { it.label.isNotBlank() }.groupBy { it.label }.mapNotNull { (label, ts) ->
            val same = ts.filter { weekend(it.start) == today }
            if (same.size < 3) return@mapNotNull null
            val mins = same.map { Calendar.getInstance().apply { timeInMillis = it.start }.let { c -> c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE) } }.sorted()
            val wait = (mins[mins.size / 2] - nowMin + 1440) % 1440
            label.takeIf { wait * 60_000L <= aheadMs }
        }
    }
}
