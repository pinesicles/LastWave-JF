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
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lastwave.app.R

/** Foreground service that listens to GPS for [JwTrips] while recording is on. Started and stopped from the map's Trips panel. */
class TripService : Service() {
    private val listener = LocationListener { l: Location -> JwTrips.onFix(this, l.latitude, l.longitude, l.time) }

    override fun onBind(i: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Trip recording", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, TripService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher_logo)
            .setContentTitle("Recording trips").setContentText("Using GPS while you move").setOngoing(true)
            .addAction(0, "Stop", stop).build()
        ServiceCompat.startForeground(this, 4417, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        JwTrips.load(this); JwTrips.setRecording(true)
        val lm = getSystemService(LocationManager::class.java)
        // GPS only: network fixes jump by hundreds of metres and would draw fake trips.
        runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 8_000L, 10f, listener) }
            .onFailure { stopSelf() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        getSystemService(LocationManager::class.java).removeUpdates(listener)
        JwTrips.finish(this); JwTrips.setRecording(false)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "jw_trips"
        private const val STOP = "com.lastwave.app.TRIPS_STOP"
        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, TripService::class.java))
        fun stop(c: Context) { c.stopService(Intent(c, TripService::class.java)) }
    }
}
