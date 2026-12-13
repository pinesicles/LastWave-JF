package com.lastwave.wear.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lastwave.wear.data.WearConnect
import com.lastwave.wear.data.WearRemote

/** Other devices signed in to the same Jellyfin account. Tap one to control it from the watch. */
@Composable
fun DevicesScreen(
    connect: WearConnect,
    devices: List<WearRemote>,
    controllingId: String?,
    loading: Boolean,
    error: String?,
    hasSession: Boolean,
    onControl: (WearRemote) -> Unit,
    onStop: () -> Unit,
) {
    DisposableEffect(Unit) { connect.watch(true); onDispose { connect.watch(false) } }
    WatchList("Devices") {
        when {
            !hasSession -> item { WatchMessage("Sign in to Jellyfin on your phone, then open LastWave on it once") }
            error != null && devices.isEmpty() -> item { WatchMessage(error) }
            devices.isEmpty() -> item { WatchMessage(if (loading) "Looking for devices..." else "No other devices found. Open JellyWave or Jellyfin on one") }
        }
        if (controllingId != null) item { WatchAction("Stop controlling", "Back to your phone and watch", onStop) }
        items(devices, key = { it.id }) { d ->
            FilledTonalButton(onClick = { onControl(d) }, modifier = Modifier.fillMaxWidth(),
                icon = if (d.cover == null) null else { {
                    AsyncImage(model = ImageRequest.Builder(LocalContext.current).data(d.cover).size(64).build(),
                        contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(32.dp).clip(CircleShape))
                } },
                label = { Text(d.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                secondaryLabel = { Text(when {
                    d.id == controllingId -> "Controlling" + if (d.title.isNotBlank()) " · ${d.title}" else ""
                    d.video -> "Playing a video"
                    d.title.isNotBlank() -> (if (d.paused) "Paused · " else "") + d.title + if (d.artist.isNotBlank()) " · ${d.artist}" else ""
                    else -> d.client.ifBlank { "Idle" }
                }, maxLines = 2, overflow = TextOverflow.Ellipsis) })
        }
    }
}
