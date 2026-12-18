package com.lastwave.app.data.trips

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lastwave.app.R
import com.lastwave.app.data.power.PowerProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that listens to GPS for [JwTrips] while recording is on. Started and stopped from the map's Trips panel.
 *
 * GPS is the biggest battery cost in the app, so it only runs while you're actually moving:
 *  - a trip only starts once you're about 300 m from where GPS woke up, so walking around the property doesn't record;
 *    if you haven't got that far after about 4 minutes GPS switches off again;
 *  - after about 5 minutes without moving, GPS is switched off and the phone's low-power "significant motion" sensor
 *    (which costs almost nothing) wakes it again when you start moving;
 *  - while moving, how often it asks follows your speed (walking needs closer fixes than a motorway);
 *  - in Low power it stays off completely, and trips already in progress are saved.
 */
class TripService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lm: LocationManager? = null
    private var bucket = -1
    private var lastMoveAt = SystemClock.elapsedRealtime()
    private var lastFix: Location? = null
    private var paused = false
    private var sleeping = false

    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val motion: Sensor? by lazy { sensors?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) }
    private val onMotion = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) { if (sleeping && !paused) wake() }
    }
    private val retryGps = Runnable { if (!paused && !sleeping) retune(0f) }
    private val periodicWake = Runnable { if (sleeping && !paused) wake() }

    // A trip only starts once you're MIN_TRIP_M away from where GPS woke up, so pottering around the property
    // never records. Fixes before that are held back, then handed over so the trip begins at the real start.
    private var anchor: Location? = null
    private var committed = false
    private val held = ArrayList<Location>()

    private val listener = LocationListener { l: Location ->
        val before = lastFix
        lastFix = l
        if (!committed) {
            val a = anchor ?: l.also { anchor = it }
            held += l
            if (held.size > 60) held.removeAt(0)
            if (l.distanceTo(a) >= MIN_TRIP_M) {
                committed = true
                held.forEach { JwTrips.onFix(this, it.latitude, it.longitude, it.time) }
                held.clear()
                lastMoveAt = SystemClock.elapsedRealtime()
            } else if (SystemClock.elapsedRealtime() - lastMoveAt > PROBE_MS) {
                // Moved about but never went anywhere: give up quickly and wait for real motion.
                sleepUntilMotion()
                return@LocationListener
            }
            retune(if (l.hasSpeed()) l.speed else 0f)
            return@LocationListener
        }
        JwTrips.onFix(this, l.latitude, l.longitude, l.time)
        val moved = (l.hasSpeed() && l.speed > 1.0f) || (before != null && l.distanceTo(before) > 20f)
        if (moved) lastMoveAt = SystemClock.elapsedRealtime()
        retune(if (l.hasSpeed()) l.speed else 0f)
        if (SystemClock.elapsedRealtime() - lastMoveAt > IDLE_AFTER_MS) sleepUntilMotion()
    }

    private fun resetTripStart() { anchor = null; committed = false; held.clear() }

    override fun onBind(i: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stop(this); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Trip recording", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, 4417, notification("Using GPS while you move"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        JwTrips.load(this); JwTrips.setRecording(true)
        lm = getSystemService(LocationManager::class.java)
        lastMoveAt = SystemClock.elapsedRealtime()
        // Low power pauses GPS completely and brings it back when it ends.
        scope.launch {
            PowerProfile.lowPower.collect { low ->
                if (low) pauseForLowPower() else resumeAfterLowPower()
            }
        }
        // Sticky: if the system ever ends the service, it comes back instead of silently turning recording off.
        return START_STICKY
    }

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, TripService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher_logo)
            .setContentTitle("Recording trips").setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(0, "Stop", stop).build()
    }

    private fun note(text: String) {
        runCatching { getSystemService(NotificationManager::class.java).notify(4417, notification(text)) }
    }

    /** Asks for GPS at a rate that suits the current speed. Only re-asks when the speed band changes. */
    @SuppressLint("MissingPermission")
    private fun retune(speed: Float) {
        val b = when { speed < 2f -> 0; speed < 8f -> 1; else -> 2 }
        if (b == bucket) return
        bucket = b
        val (every, metres) = when (b) { 0 -> 10_000L to 10f; 1 -> 6_000L to 15f; else -> 5_000L to 30f }
        // GPS only: network fixes jump by hundreds of metres and would draw fake trips.
        // A failure (GPS switched off, permission blip) never turns recording off: it just tries again shortly.
        runCatching { lm?.requestLocationUpdates(LocationManager.GPS_PROVIDER, every, metres, listener) }.onFailure {
            bucket = -1
            note("Waiting for GPS")
            handler.removeCallbacks(retryGps)
            handler.postDelayed(retryGps, 60_000L)
        }
    }

    private fun startGps() {
        sleeping = false
        bucket = -1
        resetTripStart()
        lastMoveAt = SystemClock.elapsedRealtime()
        retune(0f)
        note("Using GPS while you move")
    }

    private fun stopGps() {
        runCatching { lm?.removeUpdates(listener) }
        bucket = -1
    }

    private fun sleepUntilMotion() {
        if (sleeping) return
        JwTrips.finish(this)
        resetTripStart()
        stopGps()
        sleeping = true
        note("GPS is off until you move")
        val s = motion
        if (s != null) runCatching { sensors?.requestTriggerSensor(onMotion, s) }
        // A safety net in case the motion sensor misses a slow start: look again every 20 minutes.
        handler.postDelayed(periodicWake, WAKE_EVERY_MS)
    }

    private fun wake() {
        handler.removeCallbacks(periodicWake)
        motion?.let { runCatching { sensors?.cancelTriggerSensor(onMotion, it) } }
        // Counts as idle again after ~2 minutes if nothing is moving, so a false alarm costs little.
        startGps()
        lastMoveAt = SystemClock.elapsedRealtime()
    }

    private fun pauseForLowPower() {
        paused = true
        handler.removeCallbacks(periodicWake)
        motion?.let { runCatching { sensors?.cancelTriggerSensor(onMotion, it) } }
        JwTrips.finish(this)
        stopGps()
        sleeping = false
        note("Paused to save battery (Low power)")
    }

    private fun resumeAfterLowPower() {
        if (!paused && bucket != -1) return
        paused = false
        startGps()
    }

    override fun onDestroy() {
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        motion?.let { runCatching { sensors?.cancelTriggerSensor(onMotion, it) } }
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(listener) }
        JwTrips.finish(this)
        // Only an explicit Stop turns recording off; the system ending the service doesn't.
        if (!wanted(this)) JwTrips.setRecording(false)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "jw_trips"
        private const val STOP = "com.lastwave.app.TRIPS_STOP"
        /** How far from where GPS woke up you have to get before a trip counts. */
        private const val MIN_TRIP_M = 300f
        /** Without getting that far, GPS gives up after this long. */
        private const val PROBE_MS = 4 * 60_000L
        private const val IDLE_AFTER_MS = 5 * 60_000L
        private const val WAKE_EVERY_MS = 20 * 60_000L
        private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("jw_trips_prefs", Context.MODE_PRIVATE)
        /** Whether you've switched trip recording on. Trips starting and ending never change this. */
        fun wanted(c: Context) = prefs(c).getBoolean("on", false)
        fun start(c: Context) {
            prefs(c).edit().putBoolean("on", true).apply()
            JwTrips.setRecording(true)
            ContextCompat.startForegroundService(c, Intent(c, TripService::class.java))
        }
        fun stop(c: Context) {
            prefs(c).edit().putBoolean("on", false).apply()
            JwTrips.setRecording(false)
            c.stopService(Intent(c, TripService::class.java))
        }
    }
}
