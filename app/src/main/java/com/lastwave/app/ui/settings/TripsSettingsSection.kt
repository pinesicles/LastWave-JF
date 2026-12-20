package com.lastwave.app.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.data.taste.JwPredict
import com.lastwave.app.data.trips.JwTrips
import com.lastwave.app.data.trips.TripService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Trips: record journeys with GPS, keep their music on the phone, and clear them. The trips themselves are browsed on the Home map. */
@Composable
fun TripsSettingsSection() {
    val context = LocalContext.current
    val recording by JwTrips.recording.collectAsStateWithLifecycle()
    val trips by JwTrips.trips.collectAsStateWithLifecycle()
    var keep by remember { mutableStateOf(JwPredict.trips(context)) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { JwTrips.load(context) } }
    val fine = Manifest.permission.ACCESS_FINE_LOCATION
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> if (r[fine] == true) TripService.start(context) }
    val primary = MaterialTheme.colorScheme.primaryContainer
    val onPrimary = MaterialTheme.colorScheme.onPrimaryContainer

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel("Trips")
        SettingsGroup(rowCount = if (trips.isEmpty()) 2 else 3) { index, position ->
            when (index) {
                0 -> SettingsToggleCard(
                    icon = Icons.Filled.Place, iconContainer = primary, iconTint = onPrimary,
                    title = "Record trips",
                    subtitle = if (recording) "On. A trip is saved when you stop moving." else "Off. Uses GPS only while you're moving, with a notification.",
                    checked = recording,
                    onCheckedChange = { on ->
                        if (!on) TripService.stop(context)
                        else if (ContextCompat.checkSelfPermission(context, fine) == PackageManager.PERMISSION_GRANTED) TripService.start(context)
                        else ask.launch(arrayOf(fine, Manifest.permission.ACCESS_COARSE_LOCATION))
                    },
                    position = position,
                )
                1 -> SettingsToggleCard(
                    icon = Icons.Filled.MusicNote, iconContainer = primary, iconTint = onPrimary,
                    title = "Keep music for my usual trips",
                    subtitle = "Wi-Fi only. Downloads what you play on regular trips, plus what it expects, before they start.",
                    checked = keep, onCheckedChange = { keep = it; JwPredict.setTrips(context, it) }, position = position,
                )
                else -> SettingsActionCard(
                    icon = Icons.Filled.Delete, iconContainer = primary, iconTint = onPrimary,
                    title = "Delete all trips", subtitle = "${trips.size} recorded. Your listening history is kept.", danger = true,
                    onClick = { confirm = true }, position = position,
                )
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete all trips?") },
        text = { Text("Removes every recorded route from this phone. Your plays and history aren't touched.") },
        confirmButton = { TextButton(onClick = { JwTrips.deleteAll(context); confirm = false }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}
