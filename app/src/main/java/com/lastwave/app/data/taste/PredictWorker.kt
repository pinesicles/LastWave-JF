package com.lastwave.app.data.taste

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lastwave.app.data.jellyfin.JellyfinRepository
import com.lastwave.app.data.jellyfin.download.JellyDownloads
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

/** Switch for keeping the songs it expects you to want on the phone. Only runs on unmetered Wi-Fi, never on mobile data. */
object JwPredict {
    private const val NAME = "jw-predict"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("jw_predict", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("on", false)
    /** Also keep the music of trips you make regularly (what you played on them plus what it expects) ready before they start. */
    fun trips(c: Context) = prefs(c).getBoolean("trips", false)
    fun setTrips(c: Context, on: Boolean) { prefs(c).edit().putBoolean("trips", on).apply(); schedule(c) }
    fun setEnabled(c: Context, on: Boolean) { prefs(c).edit().putBoolean("on", on).apply(); schedule(c) }
    private fun schedule(c: Context) {
        val wm = WorkManager.getInstance(c.applicationContext)
        if (!enabled(c) && !trips(c)) { wm.cancelUniqueWork(NAME); return }
        val req = PeriodicWorkRequestBuilder<PredictWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}

class PredictWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    @EntryPoint @InstallIn(SingletonComponent::class)
    interface E { fun ranker(): Ranker; fun repo(): JellyfinRepository; fun downloads(): JellyDownloads }

    override suspend fun doWork(): Result {
        val c = applicationContext
        if (!JwPredict.enabled(c) && !JwPredict.trips(c)) return Result.success()
        if (com.lastwave.app.data.power.PowerProfile.lowPowerNow()) return Result.success()
        // Data saver on mobile data: wait for Wi-Fi.
        if (com.lastwave.app.data.network.DataMeter.savingNow() && com.lastwave.app.data.network.DataMeter.mobile.value) return Result.success()
        val e = runCatching { EntryPointAccessors.fromApplication(c, E::class.java) }.getOrNull() ?: return Result.success()
        if (!runCatching { e.ranker().refresh() }.getOrDefault(false)) return Result.success()
        val hour = 3_600_000L; val now = System.currentTimeMillis()
        // What it expects now, in a few hours and later today: the next listening could be any of those.
        val picks = (if (JwPredict.enabled(c)) listOf(0L, 3L, 8L).flatMap { e.ranker().now(14, now + it * hour) } else emptyList<Ranker.Pick>()).plus(tripPicks(c, e, now)).distinctBy { TasteEngine.norm(it.title) + "|" + TasteEngine.norm(it.artist) }
        val have = runCatching { e.repo().downloadedTracks().map { TasteEngine.norm(it.title) + "|" + TasteEngine.norm(it.artist) }.toHashSet() }.getOrDefault(hashSetOf())
        val items = ArrayList<com.lastwave.app.data.jellyfin.JfItem>()
        for (p in picks) {
            if (items.size >= 25) break
            val k = TasteEngine.norm(p.title) + "|" + TasteEngine.norm(p.artist)
            if (k in have) continue
            val first = p.artist.split(Regex("[,;&]")).first().trim()
            val hit = runCatching { e.repo().searchSongs("${p.title} $first", 6) }.getOrDefault(emptyList())
                .firstOrNull { TasteEngine.norm(it.title) == TasteEngine.norm(p.title) } ?: continue
            val id = hit.internalTrackId ?: continue
            runCatching { e.repo().item(id) }.getOrNull()?.let { items += it }
        }
        if (items.isNotEmpty()) runCatching { e.downloads().keepPredicted(items) }
        return Result.success()
    }

    /** For each usual trip starting within 8 hours: its soundtrack (up to 10) and what the model expects at that time (up to 8). */
    private fun tripPicks(c: Context, e: E, now: Long): List<Ranker.Pick> {
        if (!JwPredict.trips(c)) return emptyList()
        com.lastwave.app.data.trips.JwTrips.load(c)
        val all = com.lastwave.app.data.trips.JwTrips.trips.value
        return com.lastwave.app.data.trips.TripMusic.dueLabels(all, now, 8 * 3_600_000L).flatMap { label ->
            val own = com.lastwave.app.data.trips.TripMusic.songs(c, all.filter { it.label == label }).take(10).map { Ranker.Pick(it.title, it.artist, label) }
            own + e.ranker().now(8, now + 3_600_000L)
        }
    }
}
