package com.lastwave.app.ui.map

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.text.format.DateFormat as AndroidDateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import com.lastwave.app.ui.library.OutsideActionSheet
import com.lastwave.app.ui.library.SheetAction
import kotlin.math.pow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.lastwave.app.data.stats.PlayHistory
import com.lastwave.app.data.taste.JwPlaces
import com.lastwave.app.data.taste.MapPlay
import com.lastwave.app.data.taste.TasteEngine
import com.lastwave.app.data.taste.TasteHook
import com.lastwave.app.data.trips.JwTrips
import com.lastwave.app.data.trips.TripMusic
import com.lastwave.app.data.trips.TripService
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.ui.player.LocalMusicPlayer
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** Where you are in the map's pages. Pages stack over the map; back pops one. */
internal sealed interface MapPage {
    class Hub(val trips: Boolean) : MapPage
    class Place(val id: Int) : MapPage
    class Trip(val id: Long) : MapPage
}

/** A place or trip an options menu is about. */
internal sealed interface MapTarget {
    class P(val p: JwPlaces.Place) : MapTarget
    class T(val t: JwTrips.Trip) : MapTarget
}

private val QUICK_LABELS = listOf("To work", "From work", "To store", "From store", "To home", "Commute", "Walk")
private val SLOTS = listOf("Morning", "Afternoon", "Evening", "Night")

private class Heard(val ts: Long, val title: String, val artist: String, val cover: String?)

private fun slot(ts: Long) = when (Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.HOUR_OF_DAY)) {
    in 5..11 -> "Morning"; in 12..16 -> "Afternoon"; in 17..21 -> "Evening"; else -> "Night"
}

private fun dayStart(ts: Long) = Calendar.getInstance().apply {
    timeInMillis = ts; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun dateTime(ts: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ts))

private fun tripSummary(t: JwTrips.Trip) =
    "%s · %.1f km · %d min".format(dateTime(t.start), t.metres / 1000.0, ((t.end - t.start) / 60_000L).coerceAtLeast(1))

private fun asPlays(l: List<Heard>) = l.groupBy { TasteEngine.norm(it.title) + "|" + TasteEngine.norm(it.artist) }.values
    .sortedByDescending { it.size }.map { PlayHistory.Play(it.first().ts, it.first().artist, it.first().title, null, it.first().cover) }

/** Finds playable versions of [songs] (Jellyfin first, then YouTube Music) and hands them to [play]; returns a message when none matched. */
private suspend fun soundtrack(c: Context, songs: List<PlayHistory.Play>, play: (List<PlayableTrack>) -> Unit): String? {
    val tracks = withContext(Dispatchers.IO) { TripMusic.playable(c, songs) }
    if (tracks.isEmpty()) return "Couldn't find any of these songs to play."
    play(tracks); return null
}

private fun pickDateTime(c: Context, initial: Long, onPicked: (Long) -> Unit) {
    val cal = Calendar.getInstance().apply { timeInMillis = initial }
    android.app.DatePickerDialog(c, { _, y, m, d ->
        android.app.TimePickerDialog(c, { _, hh, mm ->
            onPicked(Calendar.getInstance().apply { set(y, m, d, hh, mm, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis)
        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), AndroidDateFormat.is24HourFormat(c)).show()
    }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
}

/**
 * The hold menu for a place or trip, in the same sheet the app uses for cards. [onShow] is null where "show on map" makes no sense
 * (the map itself). Hiding only removes it from the map; deleting removes it for good.
 */
@Composable
internal fun ItemMenu(t: MapTarget, onClose: () -> Unit, onOpen: (MapPage) -> Unit, onShow: ((MapTarget) -> Unit)?, onChanged: () -> Unit) {
    val context = LocalContext.current
    var sheet by remember { mutableStateOf(true) }
    var renaming by remember { mutableStateOf(false) }
    val title = when (t) { is MapTarget.P -> t.p.label.ifBlank { "Unnamed place" }; is MapTarget.T -> t.t.label.ifBlank { "Unlabelled trip" } }
    val hidden = when (t) { is MapTarget.P -> t.p.hidden; is MapTarget.T -> t.t.hidden }
    val actions = buildList {
        add(SheetAction(Icons.Filled.Place, "Open", "See what played here") { onOpen(when (t) { is MapTarget.P -> MapPage.Place(t.p.id); is MapTarget.T -> MapPage.Trip(t.t.id) }) })
        if (onShow != null) add(SheetAction(Icons.Filled.Map, "Show on map", null) { onShow(t) })
        add(SheetAction(Icons.Filled.Edit, "Rename", null) { renaming = true })
        add(SheetAction(if (hidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, if (hidden) "Show on map" else "Remove from map", "Keeps it in the list") {
            when (t) { is MapTarget.P -> JwPlaces.setHidden(context, t.p.id, !hidden); is MapTarget.T -> JwTrips.setHidden(context, t.t.id, !hidden) }; onChanged()
        })
        add(SheetAction(Icons.Filled.Delete, "Delete", null) {
            when (t) { is MapTarget.P -> JwPlaces.remove(context, t.p.id); is MapTarget.T -> JwTrips.delete(context, t.t.id) }; onChanged()
        })
    }
    if (sheet) OutsideActionSheet(
        title = title, subtitle = if (t is MapTarget.T) tripSummary(t.t) else null, coverUrl = null, round = false, actions = actions, badge = null,
        // The rename dialog outlives the sheet, so only report "closed" when it isn't about to open.
        onDismiss = { sheet = false; if (!renaming) onClose() },
    )
    if (renaming) NameDialog(
        "Rename", when (t) { is MapTarget.P -> t.p.label; is MapTarget.T -> t.t.label }, if (t is MapTarget.T) QUICK_LABELS else listOf("Home", "Work", "Uni"),
        { v -> when (t) { is MapTarget.P -> JwPlaces.rename(context, t.p.id, v); is MapTarget.T -> JwTrips.rename(context, t.t.id, v) }; renaming = false; onChanged(); onClose() },
        { renaming = false; onClose() },
    )
}

/** A small still map of a place (one point) or a route (several), fitted to show all of it. */
@Composable
internal fun MiniMapCard(pts: List<Pair<Double, Double>>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var w by remember { mutableIntStateOf(1) }
    var h by remember { mutableIntStateOf(1) }
    val xs = pts.map { wx(it.second) }; val ys = pts.map { wy(it.first) }
    val cx = (xs.min() + xs.max()) / 2; val cy = (ys.min() + ys.max()) / 2
    fun z(px: Int, span: Double) = if (span <= 1e-9) 15.0 else kotlin.math.ln(0.7 * px / (256.0 * span)) / kotlin.math.ln(2.0)
    val zoom = minOf(z(w, xs.max() - xs.min()), z(h, ys.max() - ys.min())).coerceIn(2.0, 17.0)
    val tz = kotlin.math.floor(zoom).toInt(); val ts = 256.0 * 2.0.pow(zoom - tz); val n = 1 shl tz
    val left = cx * n - (w / 2.0) / ts; val top = cy * n - (h / 2.0) / ts
    val wanted = buildList {
        for (ty in kotlin.math.floor(top).toInt()..kotlin.math.floor(top + h / ts).toInt()) for (tx in kotlin.math.floor(left).toInt()..kotlin.math.floor(left + w / ts).toInt())
            if (ty in 0 until n) add(Triple(tx, ty, MapSettings.url(context, tz, ((tx % n) + n) % n, ty)))
    }
    val tiles = remember { androidx.compose.runtime.mutableStateMapOf<String, androidx.compose.ui.graphics.ImageBitmap>() }
    val urls = wanted.map { it.third }
    LaunchedEffect(urls) { urls.filter { it !in tiles }.forEach { u -> launch { Tiles.get(context, u)?.let { tiles[u] = it } } } }
    Box(modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(16.dp)).background(androidx.compose.ui.graphics.Color(0xFFE8E4DC)).onSizeChanged { w = it.width.coerceAtLeast(1); h = it.height.coerceAtLeast(1) }) {
        Canvas(Modifier.fillMaxSize()) {
            wanted.forEach { (tx, ty, u) ->
                val bmp = tiles[u] ?: return@forEach
                drawImage(bmp, dstOffset = IntOffset(Math.round(((tx - left) * ts).toFloat()), Math.round(((ty - top) * ts).toFloat())), dstSize = IntSize(Math.ceil(ts).toInt() + 1, Math.ceil(ts).toInt() + 1))
            }
            val world = 256.0 * 2.0.pow(zoom)
            val at = pts.map { Offset(((wx(it.second) - cx) * world + w / 2.0).toFloat(), ((wy(it.first) - cy) * world + h / 2.0).toFloat()) }
            if (at.size > 1) {
                val path = androidx.compose.ui.graphics.Path().apply { at.forEachIndexed { i, o -> if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) } }
                drawPath(path, androidx.compose.ui.graphics.Color(0xFF1E88E5), style = androidx.compose.ui.graphics.drawscope.Stroke(4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                drawCircle(androidx.compose.ui.graphics.Color(0xFF43A047), 6.dp.toPx(), at.first())
                drawCircle(androidx.compose.ui.graphics.Color(0xFFE53935), 6.dp.toPx(), at.last())
            } else drawCircle(androidx.compose.ui.graphics.Color(0xFFE53935), 8.dp.toPx(), at.first())
        }
        Text(MapSettings.credit(context), Modifier.align(Alignment.BottomStart).padding(4.dp).background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.7f)).padding(horizontal = 4.dp), fontSize = 9.sp, color = androidx.compose.ui.graphics.Color.Black)
    }
}

@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), content = content)
        }
    }
}

@Composable
internal fun NameDialog(title: String, initial: String, chips: List<String>, onSave: (String) -> Unit, onCancel: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    chips.forEach { AssistChip(onClick = { text = it }, label = { Text(it) }) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** Days you heard something, newest first and collapsed except the latest; inside a day the songs are grouped Morning to Night. */
@Composable
private fun Timeline(plays: List<Heard>, empty: String) {
    if (plays.isEmpty()) { Text(empty, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp)); return }
    val days = remember(plays) { plays.groupBy { dayStart(it.ts) }.toList().sortedByDescending { it.first } }
    var open by remember(plays) { mutableStateOf(setOf(days.first().first)) }
    days.forEach { (day, list) ->
        val isOpen = day in open
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = if (isOpen) open - day else open + day }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(DateFormat.getDateInstance(DateFormat.FULL).format(Date(day)), fontWeight = FontWeight.SemiBold)
                Text("${list.size} plays", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (isOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = if (isOpen) "Collapse" else "Expand")
        }
        if (isOpen) SLOTS.forEach { s ->
            val inSlot = list.filter { slot(it.ts) == s }.sortedBy { it.ts }
            if (inSlot.isEmpty()) return@forEach
            Text(s, Modifier.padding(top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            inSlot.forEach { p ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(model = p.cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(p.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(p.ts)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Actions(content: @Composable () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
internal fun PlacePage(id: Int, plays: List<MapPlay>, onBack: () -> Unit, onShow: (JwPlaces.Place) -> Unit) {
    val context = LocalContext.current
    val player = LocalMusicPlayer.current
    val scope = rememberCoroutineScope()
    var v by remember { mutableIntStateOf(0) }
    val place = remember(v) { JwPlaces.all(context).firstOrNull { it.id == id } }
    if (place == null) { LaunchedEffect(Unit) { onBack() }; return }
    val heard = remember(place.lat, place.lng, plays) {
        plays.filter { JwPlaces.inside(place, it.lat, it.lng) }.map { Heard(it.ts, it.title, it.artist, it.artwork) }
    }
    var renaming by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    Page(place.label.ifBlank { "Unnamed place" }, onBack) {
        MiniMapCard(listOf(place.lat to place.lng), Modifier.padding(bottom = 8.dp))
        Text("${heard.size} plays · ${heard.map { it.title }.distinct().size} songs", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Actions {
            FilledTonalButton(onClick = { onShow(place) }) { Text("Show on map") }
            FilledTonalButton(enabled = heard.isNotEmpty(), onClick = {
                scope.launch { status = "Finding your songs…"; status = soundtrack(context, asPlays(heard)) { player.playQueue(it, 0, sourceLabel = place.label.ifBlank { "Place" } + " music") } }
            }) { Text("Play music from here") }
            TextButton(onClick = { renaming = true }) { Text(if (place.label.isBlank()) "Name" else "Rename") }
            TextButton(onClick = { JwPlaces.setHidden(context, id, !place.hidden); v++ }) { Text(if (place.hidden) "Show on map" else "Remove from map") }
            TextButton(onClick = { JwPlaces.remove(context, id); onBack() }) { Text("Delete") }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (place.hidden) Text("Hidden on the map.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Timeline(heard, "Nothing played within 350 m of here yet.")
    }
    if (renaming) NameDialog("Name this place", place.label, listOf("Home", "Work", "Uni"), { JwPlaces.rename(context, id, it); renaming = false; v++ }, { renaming = false })
}

@Composable
internal fun TripPage(id: Long, onBack: () -> Unit, onShow: (JwTrips.Trip) -> Unit) {
    val context = LocalContext.current
    val player = LocalMusicPlayer.current
    val scope = rememberCoroutineScope()
    val trips by JwTrips.trips.collectAsState()
    val t = trips.firstOrNull { it.id == id }
    if (t == null) { LaunchedEffect(Unit) { onBack() }; return }
    val heard by produceState<List<Heard>?>(null, t.id) {
        value = withContext(Dispatchers.IO) {
            runCatching { EntryPointAccessors.fromApplication(context.applicationContext, TripMusic.E::class.java).history().all() }.getOrDefault(emptyList())
                .filter { it.ts in (t.start - 60_000L)..(t.end + 60_000L) }.map { Heard(it.ts, it.title, it.artist, it.cover) }
        }
    }
    var renaming by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    Page(t.label.ifBlank { "Unlabelled trip" }, onBack) {
        MiniMapCard(t.pts.map { it.lat to it.lng }, Modifier.padding(bottom = 8.dp))
        Text(tripSummary(t), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QUICK_LABELS.forEach { l -> FilterChip(selected = t.label == l, onClick = { JwTrips.rename(context, t.id, l) }, label = { Text(l) }) }
        }
        Actions {
            FilledTonalButton(onClick = { onShow(t) }) { Text("Show on map") }
            FilledTonalButton(onClick = {
                scope.launch {
                    status = "Finding your songs…"
                    status = soundtrack(context, withContext(Dispatchers.IO) { TripMusic.songs(context, TripMusic.sameLabel(trips, t)) }) {
                        player.playQueue(it, 0, sourceLabel = t.label.ifBlank { "Trip" } + " soundtrack")
                    }
                }
            }) { Text(if (t.label.isBlank()) "Play this trip's music" else "Play ${t.label} music") }
            TextButton(onClick = { renaming = true }) { Text("Rename") }
            TextButton(onClick = { JwTrips.setHidden(context, id, !t.hidden) }) { Text(if (t.hidden) "Show on map" else "Remove from map") }
            TextButton(onClick = { JwTrips.delete(context, id); onBack() }) { Text("Delete") }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (t.hidden) Text("Hidden on the map.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Timeline(heard.orEmpty(), if (heard == null) "Loading…" else "No plays were recorded during this trip.")
    }
    if (renaming) NameDialog("Name this trip", t.label, QUICK_LABELS, { JwTrips.rename(context, id, it); renaming = false }, { renaming = false })
}

/** The list of everything: Places and Trips tabs, each with a create button, and a page per item. Tap a row to unfold a map, hold for options. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlacesTripsHub(startOnTrips: Boolean, onClose: () -> Unit, onOpen: (MapPage) -> Unit, onNewPlace: () -> Unit, onShow: (MapTarget) -> Unit) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(if (startOnTrips) 1 else 0) }
    var version by remember { mutableIntStateOf(0) }
    val places = remember(version, tab) { JwPlaces.all(context) }
    val trips by JwTrips.trips.collectAsState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { JwTrips.load(context) } }
    var menu by remember { mutableStateOf<MapTarget?>(null) }
    val rows = RowActions(onOpen, onShow) { menu = it }
    Page("Places & trips", onClose) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Places") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Trips") })
        }
        if (tab == 0) PlacesTab(places, rows, onNewPlace) else TripsTab(trips, rows) { version++ }
    }
    menu?.let { ItemMenu(it, onClose = { menu = null }, onOpen = onOpen, onShow = onShow, onChanged = { version++ }) }
}

@Composable
private fun PlacesTab(places: List<JwPlaces.Place>, rows: RowActions, onNewPlace: () -> Unit) {
    val named = places.filter { it.label.isNotBlank() }.sortedByDescending { it.visits }
    // Every spot you listened at becomes an unnamed place; only the repeated ones are worth listing.
    val unnamed = places.filter { it.label.isBlank() && it.visits >= 2 }.sortedByDescending { it.visits }
    var showUnnamed by remember { mutableStateOf(false) }
    Actions { FilledTonalButton(onClick = onNewPlace) { Text("New place") } }
    if (named.isEmpty()) Text("No named places yet. Create one here or hold your finger on the map.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    named.forEach { PlaceRow(it, rows) }
    if (unnamed.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { showUnnamed = !showUnnamed }, verticalAlignment = Alignment.CenterVertically) {
            Text("Unnamed places (${unnamed.size})", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Icon(if (showUnnamed) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null)
        }
        if (showUnnamed) unnamed.forEach { PlaceRow(it, rows) }
    }
}

/** What list rows can do: open a page, fly to the item on the map, or open its hold menu. */
private class RowActions(val open: (MapPage) -> Unit, val show: (MapTarget) -> Unit, val hold: (MapTarget) -> Unit)

/** A row that unfolds a small map on tap and its options on hold; "Open" goes to the page. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UnfoldRow(
    expanded: Boolean, onToggle: () -> Unit, target: MapTarget, page: MapPage, rows: RowActions, pts: List<Pair<Double, Double>>,
    modifier: Modifier = Modifier, content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).combinedClickable(onClick = onToggle, onLongClick = { rows.hold(target) }).padding(vertical = 8.dp)) { content() }
        if (expanded) {
            MiniMapCard(pts)
            Actions {
                FilledTonalButton(onClick = { rows.open(page) }) { Text("Open") }
                TextButton(onClick = { rows.show(target) }) { Text("Show on big map") }
            }
        }
    }
}

@Composable
private fun PlaceRow(p: JwPlaces.Place, rows: RowActions) {
    var open by remember { mutableStateOf(false) }
    UnfoldRow(open, { open = !open }, MapTarget.P(p), MapPage.Place(p.id), rows, listOf(p.lat to p.lng)) {
        Text(p.label.ifBlank { "Unnamed place" }, fontWeight = FontWeight.Medium)
        Text("${p.visits} plays" + if (p.hidden) " · hidden on map" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TripsTab(trips: List<JwTrips.Trip>, rows: RowActions, onChanged: () -> Unit) {
    val context = LocalContext.current
    val player = LocalMusicPlayer.current
    val scope = rememberCoroutineScope()
    val recording by JwTrips.recording.collectAsState()
    val fine = Manifest.permission.ACCESS_FINE_LOCATION
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> if (r[fine] == true) TripService.start(context) }
    // Recording stays on until you switch it off; bring the service back if the system ended it.
    LaunchedEffect(Unit) {
        if (TripService.wanted(context) && ContextCompat.checkSelfPermission(context, fine) == PackageManager.PERMISSION_GRANTED) TripService.start(context)
    }
    var status by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var openGroups by remember { mutableStateOf(setOf<String>()) }

    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Record trips", fontWeight = FontWeight.SemiBold)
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
    Actions {
        FilledTonalButton(onClick = { creating = true }) { Text("New trip") }
        // Drives you listened through before trips were recorded: join the located plays into rough trips.
        TextButton(onClick = {
            scope.launch {
                val n = withContext(Dispatchers.IO) {
                    JwTrips.recoverFrom(context, TasteHook.get(context)?.mapPlays().orEmpty().map { JwTrips.Pt(it.lat, it.lng, it.ts) })
                }
                status = if (n == 0) "No trips found in your past listening." else "Added $n trip${if (n == 1) "" else "s"} from your past listening."
            }
        }) { Text("Find trips in my past listening") }
    }
    status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    if (trips.isEmpty()) Text("No trips yet.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))

    // Trips with the same label (every "To work") sit in one collapsible group with one soundtrack.
    trips.groupBy { it.label.ifBlank { "Unlabelled" } }.toList().sortedByDescending { (_, l) -> l.maxOf { it.start } }.forEach { (label, list) ->
        val isOpen = label in openGroups
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { openGroups = if (isOpen) openGroups - label else openGroups + label }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, fontWeight = FontWeight.SemiBold)
                Text("${list.size} trip${if (list.size == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = {
                scope.launch {
                    status = "Finding your songs…"
                    status = soundtrack(context, withContext(Dispatchers.IO) { TripMusic.songs(context, list) }) { player.playQueue(it, 0, sourceLabel = "$label soundtrack") }
                }
            }) { Text("Play") }
            Icon(if (isOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = if (isOpen) "Collapse" else "Expand")
        }
        if (isOpen) list.sortedByDescending { it.start }.forEach { t ->
            var unfolded by remember(t.id) { mutableStateOf(false) }
            UnfoldRow(unfolded, { unfolded = !unfolded }, MapTarget.T(t), MapPage.Trip(t.id), rows, t.pts.map { it.lat to it.lng }, Modifier.padding(start = 12.dp)) {
                Text(tripSummary(t), style = MaterialTheme.typography.bodyMedium)
                if (t.hidden) Text("Hidden on map", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (creating) NewTripDialog(onDismiss = { creating = false }, onCreated = { creating = false; onChanged(); rows.open(MapPage.Trip(it)) })
}

/** A trip you add yourself: a name, where it started and ended (named places) and when. Plays in that time window are matched to it. */
@Composable
private fun NewTripDialog(onDismiss: () -> Unit, onCreated: (Long) -> Unit) {
    val context = LocalContext.current
    val places = remember { JwPlaces.all(context).filter { it.label.isNotBlank() } }
    var name by remember { mutableStateOf("") }
    var from by remember { mutableStateOf<JwPlaces.Place?>(null) }
    var to by remember { mutableStateOf<JwPlaces.Place?>(null) }
    var start by remember { mutableLongStateOf(System.currentTimeMillis() - 3_600_000L) }
    var end by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val valid = from != null && to != null && end > start
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New trip") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (places.size < 2) Text("Name at least two places first (hold your finger on the map to add one), then you can join them into a trip.")
                else {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("From", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        places.forEach { p -> FilterChip(selected = from?.id == p.id, onClick = { from = p }, label = { Text(p.label) }) }
                    }
                    Text("To", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        places.forEach { p -> FilterChip(selected = to?.id == p.id, onClick = { to = p }, label = { Text(p.label) }) }
                    }
                    TextButton(onClick = { pickDateTime(context, start) { start = it } }) { Text("Left: ${dateTime(start)}") }
                    TextButton(onClick = { pickDateTime(context, end) { end = it } }) { Text("Arrived: ${dateTime(end)}") }
                    if (end <= start) Text("It has to arrive after it left.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (places.size >= 2) TextButton(enabled = valid, onClick = {
                val a = from!!; val b = to!!
                onCreated(JwTrips.create(context, name.ifBlank { if (a.id != b.id) "${a.label} → ${b.label}" else "" }, JwTrips.Pt(a.lat, a.lng, start), JwTrips.Pt(b.lat, b.lng, end)).id)
            }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
