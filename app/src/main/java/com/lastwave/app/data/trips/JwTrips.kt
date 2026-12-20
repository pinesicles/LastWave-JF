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
    class Trip(val id: Long, val label: String, val pts: List<Pt>) {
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
                Trip(o.getLong("id"), o.optString("label"), (0 until p.length()).map { p.getJSONArray(it) }.map { Pt(it.getDouble(0), it.getDouble(1), it.getLong(2)) })
            }
        }.getOrDefault(emptyList())
    }

    private fun save(c: Context) {
        val a = JSONArray()
        _trips.value.forEach { t ->
            a.put(JSONObject().put("id", t.id).put("label", t.label).put("pts", JSONArray().also { p -> t.pts.forEach { p.put(JSONArray().put(it.lat).put(it.lng).put(it.ts)) } }))
        }
        runCatching { file(c).writeText(a.toString()) }
    }

    @Synchronized fun rename(c: Context, id: Long, label: String) {
        _trips.value = _trips.value.map { if (it.id == id) Trip(id, label.trim(), it.pts) else it }; save(c)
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
