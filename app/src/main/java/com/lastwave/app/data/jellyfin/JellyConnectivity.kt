package com.lastwave.app.data.jellyfin

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the phone has a working internet connection right now, kept up to date live. */
@Singleton
class JellyConnectivity @Inject constructor(@ApplicationContext context: Context) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private fun check(): Boolean = runCatching {
        val network = cm?.activeNetwork ?: return@runCatching false
        cm.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    private val _online = MutableStateFlow(check())
    val online: StateFlow<Boolean> = _online.asStateFlow()

    /** What the phone can reach: nothing, the internet but not the Jellyfin server, or the server. Features pick their source from this. */
    enum class Mode { OFFLINE, NO_SERVER, SERVER }

    /** Set by the repository: a short check that the Jellyfin server answers. Not here, to avoid a dependency cycle. */
    @Volatile var ping: (suspend () -> Boolean)? = null
    private val _mode = MutableStateFlow(if (_online.value) Mode.NO_SERVER else Mode.OFFLINE)
    val mode: StateFlow<Mode> = _mode.asStateFlow()
    @Volatile private var pingAt = 0L

    /** Re-checks the server (at most once per [maxAgeMs]) and returns the current mode. */
    suspend fun refresh(maxAgeMs: Long = 60_000L): Mode {
        if (!_online.value) return Mode.OFFLINE.also { _mode.value = it }
        val now = System.currentTimeMillis()
        if (now - pingAt >= maxAgeMs || _mode.value == Mode.OFFLINE) {
            val up = runCatching { kotlinx.coroutines.withTimeoutOrNull(3_000L) { ping?.invoke() } }.getOrNull() == true
            pingAt = now
            _mode.value = if (up) Mode.SERVER else Mode.NO_SERVER
        }
        return _mode.value
    }

    /** True when the Jellyfin server answered a moment ago. */
    suspend fun serverUp(): Boolean = refresh() == Mode.SERVER

    init {
        runCatching {
            cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { _online.value = true }
                override fun onLost(network: Network) { _online.value = check() }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    _online.value = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                }
            })
        }
    }
}
