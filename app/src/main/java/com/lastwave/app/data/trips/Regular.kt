package com.lastwave.app.data.trips

import com.lastwave.app.data.taste.JwPlaces
import com.lastwave.app.data.taste.MapPlay
import java.util.Calendar

/**
 * What counts as "regular": places you've listened at on several different days and routes you've driven several times.
 * One song somewhere once, or a one-off drive, never shows up in the lists or on the map (the data is kept, so it appears
 * once it repeats). Anything you named or labelled yourself always counts.
 */
object Regular {
    const val MIN_PLACE_DAYS = 3
    const val MIN_ROUTE_TRIPS = 3
    private const val SAME_SPOT_M = 600.0

    fun dayStart(ts: Long) = Calendar.getInstance().apply {
        timeInMillis = ts; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** A place with its plays, ready to list. */
    class PlaceInfo(val place: JwPlaces.Place, val plays: List<MapPlay>) {
        val days = plays.map { dayStart(it.ts) }.distinct().size
        val usual = usually(plays.map { it.ts })
    }

    /** Several trips between the same two spots (start and end each within 600 m), newest first. */
    class Route(val trips: List<JwTrips.Trip>) {
        val first get() = trips.first()
        val label = trips.map { it.label }.filter { it.isNotBlank() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
        val latest = trips.maxOf { it.start }
        val usual = usually(trips.map { it.start })
        val km = trips.map { it.metres }.average() / 1000.0
        val minutes = trips.map { (it.end - it.start) / 60_000.0 }.average().toInt().coerceAtLeast(1)
        val hidden = trips.all { it.hidden }
    }

    private fun same(a: JwTrips.Trip, b: JwTrips.Trip) =
        JwTrips.dist(a.pts.first(), b.pts.first()) < SAME_SPOT_M && JwTrips.dist(a.pts.last(), b.pts.last()) < SAME_SPOT_M

    fun routes(all: List<JwTrips.Trip>): List<Route> {
        val groups = ArrayList<MutableList<JwTrips.Trip>>()
        all.sortedByDescending { it.start }.forEach { t -> groups.firstOrNull { same(it.first(), t) }?.add(t) ?: groups.add(mutableListOf(t)) }
        return groups.filter { g -> g.size >= MIN_ROUTE_TRIPS || g.any { it.label.isNotBlank() } }.map(::Route).sortedByDescending { it.latest }
    }

    fun trips(all: List<JwTrips.Trip>): List<JwTrips.Trip> = routes(all).flatMap { it.trips }

    fun places(all: List<JwPlaces.Place>, plays: List<MapPlay>): List<PlaceInfo> = all.mapNotNull { p ->
        val here = plays.filter { JwPlaces.inside(p, it.lat, it.lng) }
        PlaceInfo(p, here).takeIf { p.label.isNotBlank() || it.days >= MIN_PLACE_DAYS }
    }.sortedByDescending { it.plays.size }

    /** "Name → Name" from named places at the ends of the route, if both ends are named. */
    fun name(r: Route, places: List<JwPlaces.Place>): String {
        if (r.label.isNotBlank()) return r.label
        fun near(p: JwTrips.Pt) = places.firstOrNull { it.label.isNotBlank() && JwTrips.dist(JwTrips.Pt(it.lat, it.lng, 0), p) < SAME_SPOT_M }?.label
        val a = near(r.first.pts.first()); val b = near(r.first.pts.last())
        return if (a != null && b != null && a != b) "$a → $b" else "Regular route"
    }

    /** "weekdays around 8:10 am": the typical time of day (median) and whether it's mostly weekdays or weekends. */
    fun usually(ts: List<Long>): String {
        if (ts.isEmpty()) return ""
        val cals = ts.map { Calendar.getInstance().apply { timeInMillis = it } }
        val med = cals.map { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }.sorted()[cals.size / 2]
        val weekdays = cals.count { it.get(Calendar.DAY_OF_WEEK) in Calendar.MONDAY..Calendar.FRIDAY } / cals.size.toDouble()
        val h = med / 60
        val time = "%d:%02d %s".format((h + 11) % 12 + 1, med % 60, if (h < 12) "am" else "pm")
        return (if (weekdays >= 0.8) "weekdays " else if (weekdays <= 0.2) "weekends " else "") + "around $time"
    }
}
