package com.lastwave.app.data.trips

import android.content.Context
import com.lastwave.app.data.taste.JwPlaces
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Trips recorded from GPS while recording is on. A trip starts when you move ~150 m away from where you were standing,
 * and ends after ~4 minutes standing still. Everything stays on the phone (filesDir/jw_trips.json).
 */
object JwTrips {
    class Pt(val lat: Double, val lng: Double, val ts: Long)
    class Trip(val id: Long, val label: String, val pts: List<Pt>, val hidden: Boolean = false) {
        val start get() = pts.first().ts
        val end get() = pts.last().ts
        val metres: Double get() = pts.zipWithNext { a, b -> dist(a, b) }.sum()
    }

    private val _trips = MutableStateFlow<List<Trip>>(emptyList())
    val trips: StateFlow<List<Trip>> = _trips
    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording

    private var loaded = false
    private var anchor: Pt? = null
    private var cur: MutableList<Pt>? = null
    private var stillSince: Pt? = null
    private fun file(c: Context) = File(c.applicationContext.filesDir, "jw_trips.json")

    fun dist(a: Pt, b: Pt): Double {
        val dy = (a.lat - b.lat) * 111_320.0
        val dx = (a.lng - b.lng) * 111_320.0 * cos(Math.toRadians(a.lat))
        return sqrt(dx * dx + dy * dy)
    }

    @Synchronized
    fun load(c: Context) {
        if (loaded) return
        loaded = true
        _recording.value = c.applicationContext.getSharedPreferences("jw_trips_prefs", Context.MODE_PRIVATE).getBoolean("on", false)
        _trips.value = runCatching {
            val a = JSONArray(file(c).readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                val p = o.getJSONArray("pts")
                Trip(o.getLong("id"), o.optString("label"), (0 until p.length()).map { p.getJSONArray(it) }.map { Pt(it.getDouble(0), it.getDouble(1), it.getLong(2)) }, o.optBoolean("hidden"))
            }
        }.getOrDefault(emptyList())
    }

    private fun save(c: Context) {
        val a = JSONArray()
        _trips.value.forEach { t ->
            a.put(JSONObject().put("id", t.id).put("label", t.label).put("hidden", t.hidden).put("pts", JSONArray().also { p -> t.pts.forEach { p.put(JSONArray().put(it.lat).put(it.lng).put(it.ts)) } }))
        }
        runCatching { file(c).writeText(a.toString()) }
    }

    @Synchronized fun rename(c: Context, id: Long, label: String) {
        _trips.value = _trips.value.map { if (it.id == id) Trip(id, label.trim(), it.pts, it.hidden) else it }; save(c)
    }
    @Synchronized fun setHidden(c: Context, id: Long, hidden: Boolean) {
        _trips.value = _trips.value.map { if (it.id == id) Trip(id, it.label, it.pts, hidden) else it }; save(c)
    }

    /** A trip entered by hand: a straight line between two points over the given times, which is all plays need to be matched to it. */
    @Synchronized fun create(c: Context, label: String, from: Pt, to: Pt): Trip {
        load(c)
        val t = Trip(generateSequence(from.ts) { it + 1 }.first { id -> _trips.value.none { it.id == id } }, label.trim(), listOf(from, to))
        _trips.value = _trips.value + t; save(c); return t
    }
    @Synchronized fun deleteAll(c: Context) { _trips.value = emptyList(); save(c) }
    @Synchronized fun delete(c: Context, id: Long) { _trips.value = _trips.value.filter { it.id != id }; save(c) }

    fun setRecording(on: Boolean) { _recording.value = on; if (!on) { anchor = null; cur = null; stillSince = null } }

    /** The name of a place the user has labelled (Home, Work...) within 350 m, or null. */
    private fun placeName(c: Context, p: Pt): String? =
        JwPlaces.all(c).filter { it.label.isNotBlank() && dist(Pt(it.lat, it.lng, 0), p) < 350.0 }.minByOrNull { dist(Pt(it.lat, it.lng, 0), p) }?.label

    /** Feed one GPS fix; closes the running trip when you've stood still long enough. */
    @Synchronized
    fun onFix(c: Context, lat: Double, lng: Double, ts: Long) {
        load(c)
        val p = Pt(lat, lng, ts)
        val run = cur
        if (run == null) {
            val a = anchor
            // The anchor is renewed every 3 min so slow GPS drift while standing never adds up to a "trip".
            if (a == null || ts - a.ts > 180_000L) { anchor = p; return }
            if (dist(a, p) > 150.0) { cur = mutableListOf(a, p); stillSince = null }
            return
        }
        if (dist(run.last(), p) > 10.0) run += p
        val still = stillSince
        if (still == null || dist(still, p) > 40.0) stillSince = p
        else if (ts - still.ts > 240_000L) finish(c, still)
    }

    /**
     * Builds trips out of listening that happened before trip recording existed: located plays that follow each other
     * (no more than 12 min apart) while the place keeps changing. Each such run (3+ plays, 1.5 km+, 5 min+) becomes a rough
     * trip whose route joins the places the songs started. Plays already inside a saved trip are left alone, so it is safe to run twice.
     * Returns how many trips were added.
     */
    @Synchronized
    fun recoverFrom(c: Context, plays: List<Pt>): Int {
        load(c)
        val existing = _trips.value
        val free = plays.sortedBy { it.ts }.filter { p -> existing.none { p.ts in (it.start - 60_000L)..(it.end + 60_000L) } }
        val runs = mutableListOf<MutableList<Pt>>()
        for (p in free) {
            val r = runs.lastOrNull()
            if (r != null && p.ts - r.last().ts <= 12 * 60_000L) r += p else runs += mutableListOf(p)
        }
        val found = runs.mapNotNull { r ->
            // Songs played while parked at the start or end are not part of the drive: trim until the place changes.
            var a = 0; var b = r.size - 1
            while (a < b && dist(r[a], r[a + 1]) < 100.0) a++
            while (b > a && dist(r[b], r[b - 1]) < 100.0) b--
            val pts = r.subList(a, b + 1).toList()
            if (pts.size < 3 || pts.last().ts - pts.first().ts < 300_000L || pts.zipWithNext { x, y -> dist(x, y) }.sum() < 1500.0) return@mapNotNull null
            val from = placeName(c, pts.first()); val to = placeName(c, pts.last())
            Trip(pts.first().ts, if (from != null && to != null && from != to) "$from → $to" else "", pts)
        }
        if (found.isEmpty()) return 0
        _trips.value = existing + found
        save(c)
        return found.size
    }

    /** Ends the running trip at [endAt] (default: its last point) and keeps it if it was a real journey. */
    @Synchronized
    fun finish(c: Context, endAt: Pt? = null) {
        val run = cur ?: return
        cur = null; stillSince = null; anchor = endAt ?: run.last()
        val pts = if (endAt == null) run else run.filter { it.ts <= endAt.ts }
        if (pts.size < 2 || pts.last().ts - pts.first().ts < 120_000L) return
        val from = placeName(c, pts.first()); val to = placeName(c, pts.last())
        // Both ends known: name it right away; the user can still change it.
        val label = if (from != null && to != null && from != to) "$from → $to" else ""
        _trips.value = _trips.value + Trip(pts.first().ts, label, pts)
        save(c)
    }
}
