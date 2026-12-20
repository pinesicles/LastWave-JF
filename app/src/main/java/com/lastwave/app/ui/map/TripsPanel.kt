package com.lastwave.app.ui.map

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.lastwave.app.data.trips.JwTrips
import com.lastwave.app.data.trips.TripMusic
import com.lastwave.app.data.trips.TripService
import com.lastwave.app.ui.player.LocalMusicPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

private val QUICK_LABELS = listOf("To work", "From work", "To store", "From store", "To home", "Commute", "Walk")

/** Bottom sheet of the map's Trips mode: the recording switch, the trip list, and labelling of the selected trip. */
@Composable
fun TripsPanel(selected: Long?, onSelect: (JwTrips.Trip?) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val trips by JwTrips.trips.collectAsState()
    val recording by JwTrips.recording.collectAsState()
    val fine = Manifest.permission.ACCESS_FINE_LOCATION
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[fine] == true) TripService.start(context)
    }
    // Recording stays on until you switch it off; bring the service back if the system ended it.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        JwTrips.load(context)
        if (TripService.wanted(context) && ContextCompat.checkSelfPermission(context, fine) == PackageManager.PERMISSION_GRANTED) TripService.start(context)
    }
    val sel = trips.firstOrNull { it.id == selected }
    Surface(
        modifier.fillMaxWidth().heightIn(max = 380.dp).navigationBarsPadding(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Record trips", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (recording) "Recording with GPS. A trip is saved when you stop moving." else "Off. Turn on before you set off; it uses GPS and shows a notification.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = recording, onCheckedChange = { on ->
                    if (!on) TripService.stop(context)
                    else if (ContextCompat.checkSelfPermission(context, fine) == PackageManager.PERMISSION_GRANTED) TripService.start(context)
                    else ask.launch(arrayOf(fine, Manifest.permission.ACCESS_COARSE_LOCATION))
                })
            }
            var keep by remember { mutableStateOf(com.lastwave.app.data.taste.JwPredict.trips(context)) }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Keep music for my usual trips on the phone (Wi-Fi only)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(checked = keep, onCheckedChange = { keep = it; com.lastwave.app.data.taste.JwPredict.setTrips(context, it) })
            }
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var found by remember { mutableStateOf<String?>(null) }
            if (sel == null) {
                // Drives you listened through before trips were recorded: join the located plays into rough trips.
                TextButton(onClick = {
                    scope.launch {
                        val n = withContext(Dispatchers.IO) {
                            val pts = com.lastwave.app.data.taste.TasteHook.get(context)?.mapPlays().orEmpty().map { JwTrips.Pt(it.lat, it.lng, it.ts) }
                            JwTrips.recoverFrom(context, pts)
                        }
                        found = if (n == 0) "No trips found in your past listening." else "Added $n trip${if (n == 1) "" else "s"} from your past listening."
                    }
                }) { Text("Find trips in my past listening") }
                found?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (sel != null) TripEditor(sel, trips, onBack = { onSelect(null) })
            else if (trips.isEmpty()) Text("No trips yet.", Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else LazyColumn(Modifier.padding(top = 8.dp)) {
                items(trips.sortedByDescending { it.start }, key = { it.id }) { t ->
                    Column(Modifier.fillMaxWidth().clickable { onSelect(t) }.padding(vertical = 8.dp)) {
                        Text(t.label.ifBlank { "Unlabelled trip" }, fontWeight = FontWeight.Medium)
                        Text(summary(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun TripEditor(t: JwTrips.Trip, all: List<JwTrips.Trip>, onBack: () -> Unit) {
    val context = LocalContext.current
    val player = LocalMusicPlayer.current
    val scope = rememberCoroutineScope()
    var status by remember(t.id) { mutableStateOf<String?>(null) }
    var text by remember(t.id) { mutableStateOf(t.label) }
    Column(Modifier.padding(top = 8.dp)) {
        Text(summary(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.padding(vertical = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QUICK_LABELS.forEach { l ->
                FilterChip(selected = t.label == l, onClick = { text = l; JwTrips.rename(context, t.id, l) }, label = { Text(l) })
            }
        }
        OutlinedTextField(
            value = text, onValueChange = { text = it; JwTrips.rename(context, t.id, it) },
            label = { Text("Label") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions.Default,
        )
        // Everything played on trips with this label (or just this trip if unlabelled), most-played first.
        TextButton(onClick = {
            scope.launch {
                status = "Finding your songs…"
                val tracks = withContext(Dispatchers.IO) { TripMusic.playable(context, TripMusic.songs(context, TripMusic.sameLabel(all, t))) }
                status = if (tracks.isEmpty()) "Couldn't find any of this trip's songs to play." else null
                if (tracks.isNotEmpty()) player.playQueue(tracks, 0, sourceLabel = t.label.ifBlank { "Trip" } + " soundtrack")
            }
        }) { Text("Play this trip's music") }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row {
            TextButton(onClick = onBack) { Text("Back") }
            TextButton(onClick = { JwTrips.delete(context, t.id); onBack() }) { Text("Delete trip") }
        }
    }
}

private fun summary(t: JwTrips.Trip): String {
    val km = t.metres / 1000.0
    val min = ((t.end - t.start) / 60_000L).coerceAtLeast(1)
    return "%s · %.1f km · %d min".format(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(Date(t.start)), km, min)
}
