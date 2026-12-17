package com.lastwave.app.data.taste

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

/**
 * What you're doing while you listen: driving, cycling, walking, running or sitting still, from Google's activity
 * recognition (it works from the phone's motion sensors, uses very little battery and sends nothing anywhere). Each play
 * is stored with the activity, so suggestions can lean on what you pick in each situation.
 */
object JwActivity {
    const val PERMISSION = "android.permission.ACTIVITY_RECOGNITION"
    private fun prefs(c: Context) = c.getSharedPreferences("jw_activity", Context.MODE_PRIVATE)

    val labels = linkedMapOf("driving" to "Driving", "cycling" to "Cycling", "walking" to "Walking", "running" to "Running", "sitting" to "Sitting or still")

    fun enabled(c: Context) = prefs(c).getBoolean("on", false)
    fun granted(c: Context) = ContextCompat.checkSelfPermission(c, PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("on", on).apply()
        if (on) ensure(c) else stop(c)
    }

    /** What you're doing right now (seen in the last 6 minutes), or null when unknown or switched off. */
    fun current(c: Context): String? {
        if (!enabled(c)) return null
        val p = prefs(c)
        val tag = p.getString("act", null) ?: return null
        // Transitions only fire when the activity changes, so it holds until the next change (up to 12 hours).
        return tag.takeIf { System.currentTimeMillis() - p.getLong("ts", 0L) < 12 * 3_600_000L }
    }

    private fun pending(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c.applicationContext, 77, Intent(c.applicationContext, ActivityReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    /** Starts listening for activity changes when it's switched on and allowed. Safe to call as often as you like. */
    fun ensure(c: Context) {
        if (!enabled(c) || !granted(c)) return
        // Low power: don't start listening (what was learned so far still counts).
        if (com.lastwave.app.data.power.PowerProfile.lowPowerNow()) return
        val p = prefs(c)
        if (System.currentTimeMillis() - p.getLong("reg", 0L) < 6 * 3_600_000L) return
        // Event-driven: the phone's motion chip wakes us only when the activity changes, instead of every minute.
        val types = listOf(DetectedActivity.IN_VEHICLE, DetectedActivity.ON_BICYCLE, DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.STILL)
        val request = ActivityTransitionRequest(types.map {
            ActivityTransition.Builder().setActivityType(it).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
        })
        runCatching {
            ActivityRecognition.getClient(c.applicationContext).requestActivityTransitionUpdates(request, pending(c))
                .addOnSuccessListener { p.edit().putLong("reg", System.currentTimeMillis()).apply() }
        }
    }

    private fun stop(c: Context) {
        runCatching { ActivityRecognition.getClient(c.applicationContext).removeActivityTransitionUpdates(pending(c)) }
        prefs(c).edit().remove("act").remove("reg").apply()
    }

    internal fun store(c: Context, type: Int, confidence: Int) {
        val tag = when (type) {
            DetectedActivity.IN_VEHICLE -> "driving"
            DetectedActivity.ON_BICYCLE -> "cycling"
            DetectedActivity.WALKING, DetectedActivity.ON_FOOT -> "walking"
            DetectedActivity.RUNNING -> "running"
            DetectedActivity.STILL -> "sitting"
            else -> return
        }
        if (confidence < 50) return
        prefs(c).edit().putString("act", tag).putLong("ts", System.currentTimeMillis()).apply()
    }
}

class ActivityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (ActivityTransitionResult.hasResult(intent)) {
            ActivityTransitionResult.extractResult(intent)?.transitionEvents?.lastOrNull { it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER }
                ?.let { JwActivity.store(context, it.activityType, 100) }
            return
        }
        if (!ActivityRecognitionResult.hasResult(intent)) return
        val top = ActivityRecognitionResult.extractResult(intent)?.mostProbableActivity ?: return
        JwActivity.store(context, top.type, top.confidence)
    }
}
