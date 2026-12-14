package com.lastwave.app.data.behind

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** 0 = offline, 1 = online on an unmetered network (Wi-Fi), 2 = online on a metered one (mobile data). */
fun netKind(context: Context): Int {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return 0
    val c = cm.getNetworkCapabilities(cm.activeNetwork ?: return 0) ?: return 0
    if (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return 0
    return if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) 1 else 2
}
