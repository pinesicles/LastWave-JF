package com.lastwave.app.data.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * Low power mode: features that cost battery are switched off or slowed while it is on (trip recording, place learning,
 * animated backgrounds, background work and so on). It turns on by itself when Android's Battery Saver is on or the
 * battery falls below a level you choose, or you can force it on or off. Data use has its own switch (see DataMeter).
 */
object PowerProfile {
    const val AUTO = 0
    const val ON = 1
    const val OFF = 2

    @Volatile private var prefs: android.content.SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** AUTO follows Battery Saver and the level below, ON/OFF force it. */
    val mode = MutableStateFlow(AUTO)

    /** In AUTO, turn on at or below this battery percent while not charging. 0 means never by level. */
    val threshold = MutableStateFlow(15)

    private val systemSaver = MutableStateFlow(false)
    private val level = MutableStateFlow(100)
    private val charging = MutableStateFlow(false)

    val lowPower: StateFlow<Boolean> = combine(mode, threshold, systemSaver, level, charging) { m, t, sys, lvl, chg ->
        when (m) {
            ON -> true
            OFF -> false
            else -> sys || (t > 0 && lvl <= t && !chg)
        }
    }.stateIn(scope, SharingStarted.Eagerly, false)

    fun lowPowerNow(): Boolean = lowPower.value

    /** Why it is on right now, for the settings page. */
    fun reason(): String? = when {
        !lowPower.value -> null
        mode.value == ON -> "Turned on by you"
        systemSaver.value -> "Android Battery Saver is on"
        else -> "Battery is at ${level.value}%"
    }

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val app = context.applicationContext
        val p = app.getSharedPreferences("jw_power", Context.MODE_PRIVATE)
        prefs = p
        mode.value = p.getInt("mode", AUTO)
        threshold.value = p.getInt("threshold", 15)
        val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        systemSaver.value = pm?.isPowerSaveMode == true
        fun read(i: Intent?) {
            i ?: return
            val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val s = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (l >= 0) level.value = l * 100 / s
            val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            charging.value = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) systemSaver.value = pm?.isPowerSaveMode == true
                else read(i)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        // ACTION_BATTERY_CHANGED is sticky: registering returns the current value straight away.
        read(ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED))
    }

    fun setMode(value: Int) {
        mode.value = value
        prefs?.edit()?.putInt("mode", value)?.apply()
    }

    fun setThreshold(percent: Int) {
        threshold.value = percent
        prefs?.edit()?.putInt("threshold", percent)?.apply()
    }
}
