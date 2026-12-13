package com.lastwave.wear.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * True when the watch has a network that reaches the internet (Wi-Fi, LTE, or the phone's connection shared over Bluetooth).
 * The phone link itself (Bluetooth, through the Wear Data Layer) does not need this, so controls, playlists, lyrics and
 * queues from the phone keep working with no internet anywhere.
 */
fun isOnline(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}
