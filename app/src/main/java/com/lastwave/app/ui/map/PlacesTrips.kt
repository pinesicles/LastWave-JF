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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.lastwave.app.data.stats.PlayHistory
import com.lastwave.app.data.taste.JwPlaces
import com.lastwave.app.data.taste.MapPlay
import com.lastwave.app.data.taste.TasteEngine
import com.lastwave.app.data.taste.TasteHook
import com.lastwave.app.data.trips.JwTrips
import com.lastwave.app.data.trips.Regular
import com.lastwave.app.data.trips.TripMusic
import com.lastwave.app.data.trips.TripService
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.ui.library.OutsideActionSheet
import com.lastwave.app.ui.library.SheetAction
import com.lastwave.app.ui.player.LocalMusicPlayer
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlin.math.pow

/** Where you are in the map's pages. Pages stack over the map; back pops one. */
internal sealed interface MapPage {
    class Hub(val trips: Boolean) : MapPage
    class Place(val id: Int) : MapPage
    /** A regular route, named by any one of its trips. */
    class Route(val id: Long) : MapPage
    class Trip(val id: Long) : MapPage
}

/** A place or route an options menu is about. */
internal sealed interface MapTarget {
    class P(val p: JwPlaces.Place) : MapTarget
    class R(val r: Regular.Route) : MapTarget
}

private val QUICK_LABELS = listOf("To work", "From work", "To store", "From store", "To home", "Commute", "Walk")
private val SLOTS = listOf("Morning", "Afternoon", "Evening", "Night")

private class Heard(val ts: Long, val title: String, val artist: String, val cover: String?)

private fun slot(ts: Long) = when (Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.HOUR_OF_DAY)) {
    in 5..11 -> "Morning"; in 12..16 -> "Afternoon"; in 17..21 -> "Evening"; else -> "Night"
}

private fun dateTime(ts: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ts))

private fun tripSummary(t: JwTrips.Trip) =
    "%s · %.1f km · %d min".format(dateTime(t.start), t.metres / 1000.0, ((t.end - t.start) / 60_000L).coerceAtLeast(1))

private fun routeTitle(r: Regular.Route, places: List<JwPlaces.Place>) = Regular.name(r, places)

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

// ---------------------------------------------------------------------------------------------------------------------
// Hold menu

/**
 * The hold menu for a place or route, in the same sheet the app uses for cards. [onShow] is null where "show on map" makes no
 * sense (the map itself). Hiding only removes it from the map; deleting removes it for good.
 */
@Composable
internal fun ItemMenu(t: MapTarget, onClose: () -> Unit, onOpen: (MapPage) -> Unit, onShow: ((MapTarget) -> Unit)?, onChanged: () -> Unit) {
    val context = LocalContext.current
    var sheet by remember { mutableStateOf(true) }
    var renaming by remember { mutableStateOf(false) }
    val places = remember { JwPlaces.all(context) }
    val title = when (t) { is MapTarget.P -> t.p.label.ifBlank { "Unnamed place" }; is MapTarget.R -> routeTitle(t.r, places) }
    val hidden = when (t) { is MapTarget.P -> t.p.hidden; is MapTarget.R -> t.r.hidden }
    val actions = buildList {
        add(SheetAction(Icons.Filled.Place, "Open", "See what played here") { onOpen(when (t) { is MapTarget.P -> MapPage.Place(t.p.id); is MapTarget.R -> MapPage.Route(t.r.first.id) }) })
        if (onShow != null) add(SheetAction(Icons.Filled.Map, "Show on map", null) { onShow(t) })
        add(SheetAction(Icons.Filled.Edit, "Rename", null) { renaming = true })
        add(SheetAction(if (hidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, if (hidden) "Show on map" else "Remove from map", "Keeps it in the list") {
            when (t) { is MapTarget.P -> JwPlaces.setHidden(context, t.p.id, !hidden); is MapTarget.R -> t.r.trips.forEach { JwTrips.setHidden(context, it.id, !hidden) } }; onChanged()
        })
        add(SheetAction(Icons.Filled.Delete, "Delete", if (t is MapTarget.R) "Deletes all ${t.r.trips.size} trips" else null) {
            when (t) { is MapTarget.P -> JwPlaces.remove(context, t.p.id); is MapTarget.R -> t.r.trips.forEach { JwTrips.delete(context, it.id) } }; onChanged()
        })
    }
    if (sheet) OutsideActionSheet(
        title = title, subtitle = if (t is MapTarget.R) "${t.r.trips.size} trips · ${t.r.usual}" else null, coverUrl = null, round = false, actions = actions, badge = null,
        // The rename dialog outlives the sheet, so only report "closed" when it isn't about to open.
        onDismiss = { sheet = false; if (!renaming) onClose() },
    )
    if (renaming) NameDialog(
        "Rename", when (t) { is MapTarget.P -> t.p.label; is MapTarget.R -> t.r.label }, if (t is MapTarget.R) QUICK_LABELS else listOf("Home", "Work", "Uni"),
        { v -> when (t) { is MapTarget.P -> JwPlaces.rename(context, t.p.id, v); is MapTarget.R -> t.r.trips.forEach { JwTrips.rename(context, it.id, v) } }; renaming = false; onChanged(); onClose() },
        { renaming = false; onClose() },
    )
}

// ---------------------------------------------------------------------------------------------------------------------
// Small pieces

/** A small still map of a place (one point) or routes (several lines, drawn over each other), fitted to show all of it. */
@Composable
internal fun MiniMapCard(lines: List<List<Pair<Double, Double>>>, modifier: Modifier = Modifier, height: Dp = 160.dp) {
    val context = LocalContext.current
    var w by remember { mutableIntStateOf(1) }
    var h by remember { mutableIntStateOf(1) }
    val all = lines.flatten()
    val xs = all.map { wx(it.second) }; val ys = all.map { wy(it.first) }
    val cx = (xs.min() + xs.max()) / 2; val cy = (ys.min() + ys.max()) / 2
    fun z(px: Int, span: Double) = if (span <= 1e-9) 15.0 else kotlin.math.ln(0.7 * px / (256.0 * span)) / kotlin.math.ln(2.0)
    val zoom = minOf(z(w, xs.max() - xs.min()), z(h, ys.max() - ys.min())).coerceIn(2.0, 17.0)
    val tz = kotlin.math.floor(zoom).toInt(); val ts = 256.0 * 2.0.pow(zoom - tz); val n = 1 shl tz
    val left = cx * n - (w / 2.0) / ts; val top = cy * n - (h / 2.0) / ts
    val wanted = buildList {
        for (ty in kotlin.math.floor(top).toInt()..kotlin.math.floor(top + h / ts).toInt()) for (tx in kotlin.math.floor(left).toInt()..kotlin.math.floor(left + w / ts).toInt())
            if (ty in 0 until n) add(Triple(tx, ty, MapSettings.url(context, tz, ((tx % n) + n) % n, ty)))
    }
    val tiles = remember { mutableStateMapOf<String, ImageBitmap>() }
    val urls = wanted.map { it.third }
    LaunchedEffect(urls) { urls.filter { it !in tiles }.forEach { u -> launch { Tiles.get(context, u)?.let { tiles[u] = it } } } }
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(18.dp)).background(Color(0xFFE8E4DC)).onSizeChanged { w = it.width.coerceAtLeast(1); h = it.height.coerceAtLeast(1) }) {
        Canvas(Modifier.fillMaxSize()) {
            wanted.forEach { (tx, ty, u) ->
                val bmp = tiles[u] ?: return@forEach
                drawImage(bmp, dstOffset = IntOffset(Math.round(((tx - left) * ts).toFloat()), Math.round(((ty - top) * ts).toFloat())), dstSize = IntSize(Math.ceil(ts).toInt() + 1, Math.ceil(ts).toInt() + 1))
            }
            val world = 256.0 * 2.0.pow(zoom)
            lines.forEachIndexed { i, pts ->
                val at = pts.map { Offset(((wx(it.second) - cx) * world + w / 2.0).toFloat(), ((wy(it.first) - cy) * world + h / 2.0).toFloat()) }
                if (at.size > 1) {
                    val path = Path().apply { at.forEachIndexed { j, o -> if (j == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) } }
                    // Repeated drives are drawn faint so the usual path shows as the darkest line.
                    drawPath(path, Color(0xFF1E88E5).copy(alpha = if (lines.size > 1) 0.45f else 1f), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    if (i == 0) {
                        drawCircle(Color(0xFF43A047), 6.dp.toPx(), at.first())
                        drawCircle(Color(0xFFE53935), 6.dp.toPx(), at.last())
                    }
                } else drawCircle(Color(0xFFE53935), 8.dp.toPx(), at.first())
            }
        }
        Text(MapSettings.credit(context), Modifier.align(Alignment.BottomStart).padding(4.dp).background(Color.White.copy(alpha = 0.7f)).padding(horizontal = 4.dp), fontSize = 9.sp, color = Color.Black)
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

@Composable
private fun Stat(text: String) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable
private fun Stats(vararg items: String) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items.filter { it.isNotBlank() }.forEach { Stat(it) } }
}

@Composable
private fun Actions(content: @Composable () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
private fun Hint(text: String) {
    Text(text, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

/** Days you heard something, newest first and collapsed except the latest; inside a day the songs are grouped Morning to Night. */
@Composable
private fun Timeline(plays: List<Heard>, empty: String) {
    if (plays.isEmpty()) { Hint(empty); return }
    val days = remember(plays) { plays.groupBy { Regular.dayStart(it.ts) }.toList().sortedByDescending { it.first } }
    var open by remember(plays) { mutableStateOf(setOf(days.first().first)) }
    days.forEach { (day, list) ->
        val isOpen = day in open
        Card(
            Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { open = if (isOpen) open - day else open + day }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(DateFormat.getDateInstance(DateFormat.FULL).format(Date(day)), fontWeight = FontWeight.SemiBold)
                    Text("${list.size} plays", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (isOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = if (isOpen) "Collapse" else "Expand")
            }
            if (isOpen) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                SLOTS.forEach { s ->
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
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Pages

@Composable
internal fun PlacePage(id: Int, plays: List<MapPlay>, onBack: () -> Unit, onShow: (JwPlaces.Place) -> Unit) {
    val context = LocalContext.current
    val player = LocalMusicPlayer.current
    val scope = rememberCoroutineScope()
    var v by remember { mutableIntStateOf(0) }
    val place = remember(v) { JwPlaces.all(context).firstOrNull { it.id == id } }
    if (place == null) { LaunchedEffect(Unit) { onBack() }; return }
    val info = remember(place.lat, place.lng, plays, v) { Regular.PlaceInfo(place, plays.filter { JwPlaces.inside(place, it.lat, it.lng) }) }
    val heard = remember(info) { info.plays.map { Heard(it.ts, it.title, it.artist, it.artwork) } }
    var renaming by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    Page(place.label.ifBlank { "Unnamed place" }, onBack) {
        MiniMapCard(listOf(listOf(place.lat to place.lng)), height = 200.dp)
        Stats("${heard.size} plays", "${info.days} days", "${heard.map { it.title }.distinct().size} songs", info.usual)
        Button(enabled = heard.isNotEmpty(), onClick = {
            scope.launch { status = "Finding your songs…"; status = soundtrack(context, asPlays(heard)) { player.playQueue(it, 0, sourceLabel = place.label.ifBlank { "Place" } + " music") } }
        }, modifier = Modifier.fillMaxWidth()) { Text("Play music from here") }
        status?.let { Hint(it) }
        Actions {
            FilledTonalButton(onClick = { onShow(place) }) { Text("Show on big map") }
            TextButton(onClick = { renaming = true }) { Text(if (place.label.isBlank()) "Name" else "Rename") }
            TextButton(onClick = { JwPlaces.setHidden(context, id, !place.hidden); v++ }) { Text(if (place.hidden) "Show on map" else "Remove from map") }
            TextButton(onClick = { JwPlaces.remove(context, id); onBack() }) { Text("Delete") }
        }
        SectionTitle("What plays here")
        Timeline(heard, "Nothing played within 350 m of here yet.")
    }
    if (renaming) NameDialog("Name this place", place.label, listOf("Home", "Work", "Uni"), { JwPlaces.rename(context, id, it); renaming = false; v++ }, { renaming = false })
}

/** A regular route: every time you made the trip drawn together, what usually plays on it, and each trip. */
@Composable
internal fun RoutePage(id: Long, onBack: () -> Unit, onOpen: (MapPage) -> Unit, onShow: (Regular.Route) -> Unit) {
    val context = LocalContext.current
    val player = LocalMusicPlayer.current
    val scope = rememberCoroutineScope()
    val trips by JwTrips.trips.collectAsState()
    val route = remember(trips) { Regular.routes(trips).firstOrNull { r -> r.trips.any { it.id == id } } }
    if (route == null) { LaunchedEffect(Unit) { onBack() }; return }
    val places = remember { JwPlaces.all(context) }
    val heard by produceState<List<Heard>?>(null, route.trips.map { it.id }) {
        value = withContext(Dispatchers.IO) {
            runCatching { EntryPointAccessors.fromApplication(context.applicationContext, TripMusic.E::class.java).history().all() }.getOrDefault(emptyList())
                .filter { p -> route.trips.any { p.ts in (it.start - 60_000L)..(it.end + 60_000L) } }.map { Heard(it.ts, it.title, it.artist, it.cover) }
        }
    }
    var renaming by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val title = routeTitle(route, places)
    Page(title, onBack) {
        MiniMapCard(route.trips.map { t -> t.pts.map { it.lat to it.lng } }, height = 200.dp)
        Stats("${route.trips.size} trips", "%.1f km".format(route.km), "${route.minutes} min", route.usual)
        Button(onClick = {
            scope.launch {
                status = "Finding your songs…"
                status = soundtrack(context, withContext(Dispatchers.IO) { TripMusic.songs(context, route.trips) }) { player.playQueue(it, 0, sourceLabel = "$title soundtrack") }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Play this route's music") }
        status?.let { Hint(it) }
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QUICK_LABELS.forEach { l -> FilterChip(selected = route.label == l, onClick = { route.trips.forEach { JwTrips.rename(context, it.id, l) } }, label = { Text(l) }) }
        }
        Actions {
            FilledTonalButton(onClick = { onShow(route) }) { Text("Show on big map") }
            TextButton(onClick = { renaming = true }) { Text("Rename") }
            TextButton(onClick = { route.trips.forEach { JwTrips.setHidden(context, it.id, !route.hidden) } }) { Text(if (route.hidden) "Show on map" else "Remove from map") }
            TextButton(onClick = { route.trips.forEach { JwTrips.delete(context, it.id) }; onBack() }) { Text("Delete") }
        }
        SectionTitle("What plays on this route")
        Timeline(heard.orEmpty(), if (heard == null) "Loading…" else "No plays were recorded on these trips.")
        SectionTitle("Trips")
        route.trips.forEach { t ->
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onOpen(MapPage.Trip(t.id)) }.padding(vertical = 8.dp)) {
                Text(tripSummary(t), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (renaming) NameDialog("Name this route", route.label, QUICK_LABELS, { v -> route.trips.forEach { JwTrips.rename(context, it.id, v) }; renaming = false }, { renaming = false })
}

/** One trip: its path, and what played during it. Opened from a route's list of trips. */
@Composable
internal fun TripPage(id: Long, onBack: () -> Unit, onShow: (JwTrips.Trip) -> Unit) {
    val context = LocalContext.current
    val trips by JwTrips.trips.collectAsState()
    val t = trips.firstOrNull { it.id == id }
    if (t == null) { LaunchedEffect(Unit) { onBack() }; return }
    val heard by produceState<List<Heard>?>(null, t.id) {
        value = withContext(Dispatchers.IO) {
            runCatching { EntryPointAccessors.fromApplication(context.applicationContext, TripMusic.E::class.java).history().all() }.getOrDefault(emptyList())
                .filter { it.ts in (t.start - 60_000L)..(t.end + 60_000L) }.map { Heard(it.ts, it.title, it.artist, it.cover) }
        }
    }
    Page(dateTime(t.start), onBack) {
        MiniMapCard(listOf(t.pts.map { it.lat to it.lng }), height = 200.dp)
        Stats("%.1f km".format(t.metres / 1000.0), "${((t.end - t.start) / 60_000L).coerceAtLeast(1)} min", t.label)
        Actions {
            FilledTonalButton(onClick = { onShow(t) }) { Text("Show on big map") }
            TextButton(onClick = { JwTrips.delete(context, id); onBack() }) { Text("Delete this trip") }
        }
        SectionTitle("What played")
        Timeline(heard.orEmpty(), if (heard == null) "Loading…" else "No plays were recorded during this trip.")
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Hub

/** What list rows can do: open a page, fly to the item on the map, or open its hold menu. */
private class RowActions(val open: (MapPage) -> Unit, val show: (MapTarget) -> Unit, val hold: (MapTarget) -> Unit)

/** A rounded card: badge, name, details; tap to unfold a map and buttons, hold for options. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemCard(
    emoji: String, title: String, subtitle: String, detail: String?, expanded: Boolean, onToggle: () -> Unit, onHold: () -> Unit,
    trailing: (@Composable () -> Unit)? = null, body: @Composable ColumnScope.() -> Unit,
) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.fillMaxWidth().combinedClickable(onClick = onToggle, onLongClick = onHold).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) { Text(emoji, fontSize = 22.sp) }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            trailing?.invoke()
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = if (expanded) "Collapse" else "Expand", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (expanded) Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), content = body)
    }
}

/** The list of everything: Places and Trips tabs. Only regular places and routes are listed. */
@Composable
internal fun PlacesTripsHub(startOnTrips: Boolean, plays: List<MapPlay>, onClose: () -> Unit, onOpen: (MapPage) -> Unit, onNewPlace: () -> Unit, onShow: (MapTarget) -> Unit) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(if (startOnTrips) 1 else 0) }
    var version by remember { mutableIntStateOf(0) }
    val infos by produceState<List<Regular.PlaceInfo>?>(null, plays, version) {
        value = withContext(Dispatchers.Default) { Regular.places(JwPlaces.all(context), plays) }
    }
    val trips by JwTrips.trips.collectAsState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { JwTrips.load(context) } }
    var menu by remember { mutableStateOf<MapTarget?>(null) }
    val rows = RowActions(onOpen, onShow) { menu = it }
    Page("Places & trips", onClose) {
        TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Places") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Trips") })
        }
        if (tab == 0) PlacesTab(infos, rows, onNewPlace) else TripsTab(trips, rows) { version++ }
    }
    menu?.let { ItemMenu(it, onClose = { menu = null }, onOpen = onOpen, onShow = onShow, onChanged = { version++ }) }
}

@Composable
private fun PlacesTab(infos: List<Regular.PlaceInfo>?, rows: RowActions, onNewPlace: () -> Unit) {
    var open by remember { mutableStateOf<Int?>(null) }
    Hint("Places you've listened at on ${Regular.MIN_PLACE_DAYS}+ different days, plus any you name. One-off spots stay hidden.")
    Actions { FilledTonalButton(onClick = onNewPlace) { Text("New place") } }
    if (infos == null) Hint("Loading…")
    else if (infos.isEmpty()) Hint("No regular places yet.")
    infos.orEmpty().forEach { i ->
        val p = i.place
        ItemCard(
            placeEmoji(p.label), p.label.ifBlank { "Unnamed place" },
            "${i.plays.size} plays · ${i.days} days" + if (p.hidden) " · hidden on map" else "", i.usual.takeIf { it.isNotBlank() },
            expanded = open == p.id, onToggle = { open = if (open == p.id) null else p.id }, onHold = { rows.hold(MapTarget.P(p)) },
        ) {
            MiniMapCard(listOf(listOf(p.lat to p.lng)))
            Actions {
                FilledTonalButton(onClick = { rows.open(MapPage.Place(p.id)) }) { Text("Open") }
                TextButton(onClick = { rows.show(MapTarget.P(p)) }) { Text("Show on big map") }
            }
        }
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
    var open by remember { mutableStateOf<Long?>(null) }
    val routes = remember(trips) { Regular.routes(trips) }
    val places = remember(trips) { JwPlaces.all(context) }

    Card(
        Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = if (recording) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Record trips", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (recording) "Recording with GPS. A trip is saved when you stop moving." else "Off. Turn on before you set off; it uses GPS and shows a notification.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(checked = recording, onCheckedChange = { on ->
                if (!on) TripService.stop(context)
                else if (ContextCompat.checkSelfPermission(context, fine) == PackageManager.PERMISSION_GRANTED) TripService.start(context)
                else ask.launch(arrayOf(fine, Manifest.permission.ACCESS_COARSE_LOCATION))
            })
        }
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
    status?.let { Hint(it) }
    Hint("Routes you've taken ${Regular.MIN_ROUTE_TRIPS}+ times, plus any you label. One-off drives stay hidden.")
    if (routes.isEmpty()) Hint("No regular routes yet.")
    routes.forEach { r ->
        val key = r.first.id
        ItemCard(
            tripEmoji(r.first), routeTitle(r, places),
            "${r.trips.size} trips · %.1f km · ${r.minutes} min".format(r.km) + if (r.hidden) " · hidden on map" else "", r.usual,
            expanded = open == key, onToggle = { open = if (open == key) null else key }, onHold = { rows.hold(MapTarget.R(r)) },
            trailing = {
                FilledTonalIconButton(onClick = {
                    scope.launch {
                        status = "Finding your songs…"
                        status = soundtrack(context, withContext(Dispatchers.IO) { TripMusic.songs(context, r.trips) }) { player.playQueue(it, 0, sourceLabel = routeTitle(r, places) + " soundtrack") }
                    }
                }) { Icon(Icons.Rounded.PlayArrow, contentDescription = "Play this route's music") }
            },
        ) {
            MiniMapCard(r.trips.map { t -> t.pts.map { it.lat to it.lng } })
            Actions {
                FilledTonalButton(onClick = { rows.open(MapPage.Route(key)) }) { Text("Open") }
                TextButton(onClick = { rows.show(MapTarget.R(r)) }) { Text("Show on big map") }
            }
            Text("Recent trips", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            r.trips.take(4).forEach { t ->
                Text(tripSummary(t), Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { rows.open(MapPage.Trip(t.id)) }.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    val oneOffs = trips.size - routes.sumOf { it.trips.size }
    if (oneOffs > 0) Hint("$oneOffs one-off trip${if (oneOffs == 1) " is" else "s are"} hidden until ${if (oneOffs == 1) "it repeats" else "they repeat"}.")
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
                // A hand-made trip always has a label, which is what keeps it listed even before it has repeated.
                onCreated(JwTrips.create(context, name.ifBlank { if (a.id != b.id) "${a.label} → ${b.label}" else a.label }, JwTrips.Pt(a.lat, a.lng, start), JwTrips.Pt(b.lat, b.lng, end)).id)
            }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
