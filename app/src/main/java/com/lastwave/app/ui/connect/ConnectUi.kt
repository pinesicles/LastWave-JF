package com.lastwave.app.ui.connect

import com.lastwave.app.ui.common.scrollIfLong
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.data.connect.JellyConnect
import com.lastwave.app.data.connect.RemoteHook
import com.lastwave.app.data.connect.RemoteSession
import com.lastwave.app.ui.theme.LiquidGlassPreset
import com.lastwave.app.ui.theme.LiquidGlassSurface
import com.lastwave.app.ui.theme.LocalLiquidGlass
import com.lastwave.app.ui.theme.liquidGlassChrome
import com.lastwave.app.ui.theme.liquidGlassContainerColor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

/** Open/closed state of the device sheet, so the Now Playing button and the "Playing on" bar share it. */
object ConnectUi {
    val sheet = MutableStateFlow(false)
    fun open() { sheet.value = true }
    fun close() { sheet.value = false }
}

@HiltViewModel
class ConnectViewModel @Inject constructor(val connect: JellyConnect) : ViewModel() {
    init { connect.start() }
}

/** Hosted once in the player host: starts Jelly Connect, shows the "Playing on" bar and the device sheet. */
@Composable
fun ConnectHost(bottomPadding: Dp, modifier: Modifier = Modifier, barVisible: Boolean = true, onExpand: () -> Unit = {}, vm: ConnectViewModel = hiltViewModel()) {
    val target by vm.connect.targetSession.collectAsStateWithLifecycle()
    val sheetOpen by ConnectUi.sheet.collectAsStateWithLifecycle()
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START) vm.connect.foreground = true
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) vm.connect.foreground = false
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    if (barVisible) target?.let { PlayingOnBar(it, bottomPadding, modifier, onExpand) }
    if (sheetOpen) ConnectSheet(vm.connect)
}

@Composable
private fun PlayingOnBar(t: RemoteSession, bottomPadding: Dp, modifier: Modifier, onExpand: () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = bottomPadding).clickable { onExpand() },
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Column {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (t.cover != null) coil.compose.AsyncImage(
                    model = t.cover, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)),
                ) else Icon(Icons.Filled.Devices, null, Modifier.size(44.dp).padding(8.dp), tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(t.title ?: "Nothing playing", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.scrollIfLong())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Devices, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Playing on ${t.name}" + (t.artist?.let { " · $it" } ?: ""),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.scrollIfLong(),
                        )
                    }
                }
                IconButton(onClick = { RemoteHook.handler?.control(RemoteHook.Cmd.TOGGLE, 0L) }) {
                    Icon(if (t.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (t.paused) "Play" else "Pause")
                }
                IconButton(onClick = { RemoteHook.handler?.control(RemoteHook.Cmd.NEXT, 0L) }) { Icon(Icons.Filled.SkipNext, "Next") }
                IconButton(onClick = ConnectUi::open) { Icon(Icons.Filled.Devices, "Devices", tint = MaterialTheme.colorScheme.primary) }
            }
            if (t.durationMs > 0) LinearProgressIndicator(
                progress = { (t.positionMs.toFloat() / t.durationMs).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(2.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectSheet(connect: JellyConnect) {
    val sessions by connect.sessions.collectAsStateWithLifecycle()
    val target by connect.target.collectAsStateWithLifecycle()
    val connected by connect.connected.collectAsStateWithLifecycle()
    val socketError by connect.socketError.collectAsStateWithLifecycle()
    val targetName = connect.targetSession.collectAsStateWithLifecycle().value?.name
    val phoneHasQueue by connect.phoneHasQueue.collectAsStateWithLifecycle()
    var expanded by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { connect.sheetOpen = true; onDispose { connect.sheetOpen = false } }
    ModalBottomSheet(onDismissRequest = ConnectUi::close) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Jelly Connect", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                if (connected) "Choose where to play" else "Live connection to your server isn\u2019t up" + (socketError?.let { ": $it. You can see and control devices, but they can\u2019t control this phone." } ?: "\u2026"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            LazyColumn(Modifier.padding(top = 8.dp)) {
                item {
                    DeviceRow(Icons.Filled.PhoneAndroid, "This device", "Play here", target == null) {
                        connect.playHere(); ConnectUi.close()
                    }
                }
                if (target != null) item {
                    DeviceRow(Icons.Filled.Close, "Stop controlling", "Leave ${targetName ?: "it"} playing and let go", false) { connect.stopControlling(); ConnectUi.close() }
                }
                items(sessions, key = { it.id }) { d ->
                    DeviceRow(
                        if (d.video) Icons.Filled.Tv else Icons.Filled.Devices, d.name,
                        listOfNotNull(d.client.ifBlank { null }, if (d.video) "Watching a film or show" else d.title?.let { t -> d.artist?.let { "$it – $t" } ?: t } ?: "Idle").joinToString(" · "),
                        target == d.id,
                    ) { expanded = if (expanded == d.id) null else d.id }
                    androidx.compose.animation.AnimatedVisibility(expanded == d.id) {
                        Row(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Only the actions that can do something right now are shown.
                            if (phoneHasQueue) DeviceAction("Play on it", Modifier.weight(1f)) { connect.sendTo(d); ConnectUi.close() }
                            if (!d.video && (d.itemId != null || d.queueIds.isNotEmpty())) DeviceAction("Bring here", Modifier.weight(1f)) { connect.pullFrom(d); ConnectUi.close() }
                            if (target != d.id) DeviceAction("Just control", Modifier.weight(1f)) { connect.controlOnly(d); ConnectUi.close() }
                        }
                    }
                }
                if (sessions.isEmpty()) item {
                    Text(
                        "No other devices yet. Open Jellyfin or JellyWave on another device signed in to the same server.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceAction(label: String, modifier: Modifier, onClick: () -> Unit) {
    androidx.compose.material3.FilledTonalButton(onClick, modifier, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
        Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun DeviceRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) Icon(Icons.Filled.Check, "Selected", tint = MaterialTheme.colorScheme.primary)
    }
}

/** The round glass button in the top right of Now Playing. Tinted while another device is playing. */
@Composable
fun ConnectNowPlayingButton(isThemeLight: Boolean, vm: ConnectViewModel = hiltViewModel()) {
    val remoteOn by RemoteHook.active.collectAsStateWithLifecycle()
    val deviceName = vm.connect.targetSession.collectAsStateWithLifecycle().value?.name
    LiquidGlassSurface(
        onClick = ConnectUi::open,
        shape = androidx.compose.foundation.shape.CircleShape,
        color = if (remoteOn) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        else liquidGlassContainerColor(if (isThemeLight) androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.12f) else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.14f)),
        contentColor = if (remoteOn) MaterialTheme.colorScheme.primary
        else (if (isThemeLight) androidx.compose.ui.graphics.Color(0xFF222226) else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.94f)),
        glassModifier = Modifier.liquidGlassChrome(androidx.compose.foundation.shape.CircleShape, LocalLiquidGlass.current, LiquidGlassPreset.FloatingControls),
        modifier = Modifier.height(44.dp).width(if (remoteOn && deviceName != null) (58 + minOf(deviceName.length, 14) * 7).dp else 44.dp),
    ) {
        // While another device plays, the button grows leftwards into a pill with that device's name.
        Row(
            Modifier.fillMaxHeight().padding(horizontal = if (remoteOn && deviceName != null) 14.dp else 11.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Filled.Devices, "Jelly Connect", modifier = Modifier.size(22.dp))
            if (remoteOn && deviceName != null) {
                Spacer(Modifier.width(6.dp))
                Text(deviceName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge, modifier = Modifier.widthIn(max = 100.dp))
            }
        }
    }
}

/** Beside the lyrics button on Now Playing: while another device plays, jumps back to the phone's own queue. */
@Composable
fun BackToPhoneButton(vm: ConnectViewModel = hiltViewModel()) {
    val remoteOn by RemoteHook.active.collectAsStateWithLifecycle()
    val hasQueue by vm.connect.phoneHasQueue.collectAsStateWithLifecycle()
    if (!remoteOn || !hasQueue) return
    LiquidGlassSurface(
        onClick = vm.connect::backToPhone,
        shape = androidx.compose.foundation.shape.CircleShape,
        color = liquidGlassContainerColor(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.14f)),
        contentColor = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.90f),
        glassModifier = Modifier.liquidGlassChrome(androidx.compose.foundation.shape.CircleShape, LocalLiquidGlass.current, LiquidGlassPreset.PlayerControls),
        modifier = Modifier.size(46.dp),
    ) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.PhoneAndroid, "Back to phone queue", modifier = Modifier.size(24.dp))
        }
    }
}

/**
 * The bar above Up Next: which device the music is on (this phone, or another JellyWave / Jellyfin / desktop client), with a
 * cast button. Tapping the bar opens the device list to swap where it plays.
 */
@Composable
fun ConnectDeviceBar(player: com.lastwave.app.playback.MusicPlayer, modifier: Modifier = Modifier, vm: ConnectViewModel = hiltViewModel()) {
    val target by vm.connect.targetSession.collectAsStateWithLifecycle()
    val here = target == null
    val name = target?.name ?: "This phone"
    val tint = if (here) androidx.compose.ui.graphics.Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.primary
    val castAvailable = androidx.compose.runtime.remember(player) { player.initializeCast() }
    var routeButton by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<androidx.mediarouter.app.MediaRouteButton?>(null) }
    Row(
        modifier.fillMaxWidth().padding(bottom = 4.dp).clip(RoundedCornerShape(14.dp))
            .background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.08f))
            .clickable(onClick = ConnectUi::open).padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            when {
                here -> Icons.Filled.PhoneAndroid
                target?.video == true || target?.client?.contains("TV", true) == true -> Icons.Filled.Tv
                else -> Icons.Filled.Devices
            },
            null, Modifier.size(22.dp), tint = tint,
        )
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(if (here) "Playing on" else "Playing on · tap to switch", style = MaterialTheme.typography.labelSmall, color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.6f))
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = tint)
        }
        Box(Modifier.size(44.dp).clip(androidx.compose.foundation.shape.CircleShape).clickable {
            if (castAvailable) routeButton?.performClick()
            else android.widget.Toast.makeText(vm.connect.appContext, "Cast isn't available on this device", android.widget.Toast.LENGTH_SHORT).show()
        }, contentAlignment = Alignment.Center) {
            if (castAvailable) androidx.compose.ui.viewinterop.AndroidView(
                modifier = Modifier.size(24.dp),
                factory = { c ->
                    androidx.mediarouter.app.MediaRouteButton(c).apply {
                        background = null
                        contentDescription = "Cast"
                        com.google.android.gms.cast.framework.CastButtonFactory.setUpMediaRouteButton(c, this)
                        routeButton = this
                    }
                },
            ) else Icon(androidx.compose.material.icons.Icons.Rounded.Cast, "Cast", Modifier.size(22.dp), tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.7f))
        }
    }
}
