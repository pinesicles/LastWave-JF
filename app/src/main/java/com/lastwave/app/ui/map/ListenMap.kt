package com.lastwave.app.ui.map

import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.lastwave.app.data.jellyfin.JellyfinRepository
import com.lastwave.app.data.taste.JwPlaces
import com.lastwave.app.data.taste.MapData
import com.lastwave.app.data.taste.MapPlay
import com.lastwave.app.data.taste.TasteEngine
import com.lastwave.app.data.taste.TasteHook
import com.lastwave.app.ui.common.JellyRepoEntry
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/** Which map the listening map draws. OpenStreetMap needs no key; Mapbox and MapTiler use yours (free tiers). */
object MapSettings {
    private fun p(c: Context) = c.applicationContext.getSharedPreferences("jw_map", Context.MODE_PRIVATE)
    fun provider(c: Context) = p(c).getString("provider", "osm") ?: "osm"
    fun key(c: Context) = p(c).getString("key", "") ?: ""
    fun set(c: Context, provider: String, key: String) = p(c).edit().putString("provider", provider).putString("key", key.trim()).apply()
    private fun active(c: Context) = if (key(c).isBlank()) "osm" else provider(c)
    fun url(c: Context, z: Int, x: Int, y: Int): String = when (active(c)) {
        "mapbox" -> "https://api.mapbox.com/styles/v1/mapbox/streets-v12/tiles/256/$z/$x/$y?access_token=${key(c)}"
        "maptiler" -> "https://api.maptiler.com/maps/streets-v2/256/$z/$x/$y.png?key=${key(c)}"
        else -> "https://tile.openstreetmap.org/$z/$x/$y.png"
    }
    fun credit(c: Context) = when (active(c)) { "mapbox" -> "© Mapbox © OpenStreetMap"; "maptiler" -> "© MapTiler © OpenStreetMap contributors"; else -> "© OpenStreetMap contributors" }
}

internal object Tiles {
    private var client: OkHttpClient? = null
    private val mem = object : LinkedHashMap<String, ImageBitmap>(160, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 160
    }

    @Synchronized private fun http(c: Context): OkHttpClient = client ?: OkHttpClient.Builder()
        .cache(Cache(File(c.cacheDir, "jw-tiles"), 60L * 1024 * 1024)).build().also { client = it }

    suspend fun get(c: Context, url: String): ImageBitmap? {
        synchronized(mem) { mem[url] }?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                http(c).newCall(Request.Builder().url(url).header("User-Agent", "JellyWave/1.0 (personal listening map)").build()).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    r.body?.byteStream()?.let { BitmapFactory.decodeStream(it) }?.asImageBitmap()
                }
            }.getOrNull()?.also { synchronized(mem) { mem[url] = it } }
        }
    }
}

private class Tile(val x: Int, val y: Int, val url: String)
private class Spot(val fx: Double, val fy: Double, val plays: MutableList<MapPlay> = ArrayList())
private class Cluster(val sx: Float, val sy: Float, val plays: List<MapPlay>)

internal fun wx(lng: Double) = (lng + 180.0) / 360.0
internal fun wy(lat: Double): Double {
    val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
    return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0
}

@Composable
fun ListenMapDialog(onDismiss: () -> Unit, onOpenArtist: (String) -> Unit, onOpenAlbum: (String, String) -> Unit, startOnTrips: Boolean = false) {
    var stack by remember { mutableStateOf(if (startOnTrips) listOf<MapPage>(MapPage.Hub(true)) else emptyList()) }
    var picking by remember { mutableStateOf(false) }
    // Back closes the top page or cancels placing a pin before it closes the map.
    val back = { if (picking) picking = false else if (stack.isNotEmpty()) stack = stack.dropLast(1) else onDismiss() }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            ListenMap(onDismiss, onOpenArtist, onOpenAlbum, stack, { stack = it }, picking, { picking = it })
        }
    }
}

/** What a long press on the map opened a menu for. */
private sealed interface MapTarget {
    class P(val p: JwPlaces.Place) : MapTarget
    class T(val t: com.lastwave.app.data.trips.JwTrips.Trip) : MapTarget
}

private fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax; val dy = by - ay
    val t = if (dx == 0f && dy == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
    return kotlin.math.hypot(px - (ax + t * dx), py - (ay + t * dy))
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ListenMap(
    onDismiss: () -> Unit, onOpenArtist: (String) -> Unit, onOpenAlbum: (String, String) -> Unit,
    stack: List<MapPage>, setStack: (List<MapPage>) -> Unit, picking: Boolean, setPicking: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val musicPlayer = com.lastwave.app.ui.player.LocalMusicPlayer.current
    val plays by produceState<List<MapPlay>?>(null) { value = withContext(Dispatchers.IO) { TasteHook.get(context)?.mapPlays().orEmpty() } }
    // Plays made during a trip sit on its route instead of showing as loose dots.
    val tripsNow by com.lastwave.app.data.trips.JwTrips.trips.collectAsState()
    val spots = remember(plays, tripsNow) {
        val m = HashMap<String, Spot>()
        plays.orEmpty().filter { p -> tripsNow.none { p.ts in (it.start - 60_000L)..(it.end + 60_000L) } }.forEach { p -> m.getOrPut("${p.lat},${p.lng}") { Spot(wx(p.lng), wy(p.lat)) }.plays.add(p) }
        m.values.toList()
    }
    val titleOf = remember(plays) { plays.orEmpty().associate { it.key to it.title } }
    var cfx by remember { mutableStateOf(0.5) }
    var cfy by remember { mutableStateOf(0.5) }
    var zoom by remember { mutableStateOf(12.0) }
    var inited by remember { mutableStateOf(false) }
    var w by remember { mutableStateOf(1) }
    var h by remember { mutableStateOf(1) }
    var cluster by remember { mutableStateOf<List<MapPlay>?>(null) }
    var track by remember { mutableStateOf<MapPlay?>(null) }
    val tiles = remember { mutableStateMapOf<String, ImageBitmap>() }
    val stackNow by androidx.compose.runtime.rememberUpdatedState(stack)
    var showPlays by remember { mutableStateOf(true) }
    var showPlaces by remember { mutableStateOf(true) }
    var showTrips by remember { mutableStateOf(true) }
    var focusTrip by remember { mutableStateOf<Long?>(null) }
    var menu by remember { mutableStateOf<MapTarget?>(null) }
    var renaming by remember { mutableStateOf<MapTarget?>(null) }
    var pinName by remember { mutableStateOf("") }
    var placesVersion by remember { mutableStateOf(0) }
    val placesNow = remember(placesVersion, stack, picking) { JwPlaces.all(context).filter { it.label.isNotBlank() && !it.hidden } }
    val trips by com.lastwave.app.data.trips.JwTrips.trips.collectAsState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { com.lastwave.app.data.trips.JwTrips.load(context) } }

    LaunchedEffect(plays) {
        val first = plays?.firstOrNull() ?: return@LaunchedEffect
        if (!inited) { cfx = wx(first.lng); cfy = wy(first.lat); inited = true }
    }

    val tz = floor(zoom).toInt().coerceIn(0, 18)
    val ts = 256.0 * 2.0.pow(zoom - tz)
    val n = 1 shl tz
    val left = cfx * n - (w / 2.0) / ts
    val top = cfy * n - (h / 2.0) / ts
    val x0 = floor(left).toInt(); val x1 = floor(left + w / ts).toInt()
    val y0 = floor(top).toInt(); val y1 = floor(top + h / ts).toInt()
    val wanted = buildList {
        for (ty in y0..y1) for (tx in x0..x1) if (ty in 0 until n) add(Tile(tx, ty, MapSettings.url(context, tz, ((tx % n) + n) % n, ty)))
    }
    val wantedUrls = wanted.map { it.url }
    LaunchedEffect(wantedUrls) {
        wantedUrls.filter { it !in tiles }.forEach { u -> launch { Tiles.get(context, u)?.let { tiles[u] = it } } }
    }

    val cell = with(density) { 64.dp.toPx() }
    val worldPx = 256.0 * 2.0.pow(zoom)
    val clusters = remember(spots, zoom, cfx, cfy, w, h) {
        val g = HashMap<Long, MutableList<Spot>>()
        spots.forEach { s ->
            val sx = (s.fx - cfx) * worldPx + w / 2.0; val sy = (s.fy - cfy) * worldPx + h / 2.0
            if (sx < -cell || sy < -cell || sx > w + cell || sy > h + cell) return@forEach
            g.getOrPut(floor(sx / cell).toLong() * 100000L + floor(sy / cell).toLong()) { ArrayList() }.add(s)
        }
        g.values.map { l ->
            val sx = l.map { (it.fx - cfx) * worldPx + w / 2.0 }.average().toFloat()
            val sy = l.map { (it.fy - cfy) * worldPx + h / 2.0 }.average().toFloat()
            Cluster(sx, sy, l.flatMap { it.plays }.sortedByDescending { it.ts })
        }.sortedByDescending { it.plays.size }.take(80)
    }

    Box(Modifier.fillMaxSize().background(Color(0xFFE8E4DC)).onSizeChanged { w = it.width.coerceAtLeast(1); h = it.height.coerceAtLeast(1) }
        .pointerInput(Unit) {
            detectTransformGestures { centroid, pan, zc, _ ->
                val world = 256.0 * 2.0.pow(zoom)
                val px = cfx + (centroid.x - w / 2.0) / world; val py = cfy + (centroid.y - h / 2.0) / world
                val nz = (zoom + ln(zc.toDouble()) / ln(2.0)).coerceIn(2.0, 18.0)
                val nw = 256.0 * 2.0.pow(nz)
                cfx = px - (centroid.x + pan.x - w / 2.0) / nw
                cfy = (py - (centroid.y + pan.y - h / 2.0) / nw).coerceIn(0.0, 1.0)
                zoom = nz
            }
        }.pointerInput(Unit) {
            // Routes aren't composables, so taps are matched to the nearest one within ~22 dp.
            fun tripAt(o: Offset): com.lastwave.app.data.trips.JwTrips.Trip? {
                if (!showTrips) return null
                val world = 256.0 * 2.0.pow(zoom)
                fun sx(lng: Double) = ((wx(lng) - cfx) * world + w / 2.0).toFloat()
                fun sy(lat: Double) = ((wy(lat) - cfy) * world + h / 2.0).toFloat()
                val reach = 22.dp.toPx()
                return trips.filter { !it.hidden }.mapNotNull { t ->
                    val d = t.pts.zipWithNext { a, b -> segDist(o.x, o.y, sx(a.lng), sy(a.lat), sx(b.lng), sy(b.lat)) }.minOrNull()
                    d?.takeIf { it < reach }?.let { t to it }
                }.minByOrNull { it.second }?.first
            }
            detectTapGestures(
                onTap = { o -> tripAt(o)?.let { setStack(stackNow + MapPage.Trip(it.id)) } },
                onLongPress = { o ->
                    val t = tripAt(o)
                    if (t != null) menu = MapTarget.T(t)
                    else {
                        // Empty ground: centre on it and offer to put a place there.
                        val world = 256.0 * 2.0.pow(zoom)
                        cfx += (o.x - w / 2.0) / world; cfy = (cfy + (o.y - h / 2.0) / world).coerceIn(0.0, 1.0)
                        pinName = ""; setPicking(true)
                    }
                },
            )
        }) {
        Canvas(Modifier.fillMaxSize()) {
            wanted.forEach { t ->
                val bmp = tiles[t.url] ?: return@forEach
                val sx = ((t.x - left) * ts).toFloat(); val sy = ((t.y - top) * ts).toFloat()
                drawImage(bmp, dstOffset = IntOffset(Math.round(sx), Math.round(sy)), dstSize = IntSize(Math.ceil(ts).toInt() + 1, Math.ceil(ts).toInt() + 1))
            }
        }
        if (showTrips) Canvas(Modifier.fillMaxSize()) {
            trips.filter { !it.hidden }.forEach { t ->
                val on = t.id == focusTrip
                val path = androidx.compose.ui.graphics.Path()
                t.pts.forEachIndexed { i, p ->
                    val x = ((wx(p.lng) - cfx) * worldPx + w / 2.0).toFloat(); val y = ((wy(p.lat) - cfy) * worldPx + h / 2.0).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, if (on) Color(0xFFE53935) else Color(0xFF1E88E5).copy(alpha = 0.65f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = (if (on) 6.dp else 4.dp).toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            }
        }
        if (showPlays) clusters.forEach { c ->
            val cover = c.plays.firstOrNull { !it.artwork.isNullOrBlank() }?.artwork
            val half = with(density) { 26.dp.toPx() }.toInt()
            Box(
                Modifier.offset { IntOffset(c.sx.toInt() - half, c.sy.toInt() - half) }.size(52.dp)
                    .clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                    .clickable { cluster = c.plays; track = null },
            ) {
                AsyncImage(model = cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (c.plays.size > 1) Box(
                    Modifier.align(Alignment.TopEnd).clip(CircleShape).background(MaterialTheme.colorScheme.primary).padding(horizontal = 5.dp, vertical = 1.dp),
                ) { Text(if (c.plays.size > 99) "99+" else c.plays.size.toString(), color = MaterialTheme.colorScheme.onPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
            }
        }

        if (showPlaces) placesNow.forEach { p ->
            val x = ((wx(p.lng) - cfx) * worldPx + w / 2.0).toInt(); val y = ((wy(p.lat) - cfy) * worldPx + h / 2.0).toInt()
            if (x < -200 || y < -200 || x > w + 200 || y > h + 200) return@forEach
            val half = with(density) { 24.dp.toPx() }.toInt()
            Box(
                Modifier.offset { IntOffset(x - half, y - half) }.size(48.dp)
                    .combinedClickable(onClick = { setStack(stack + MapPage.Place(p.id)) }, onLongClick = { menu = MapTarget.P(p) }),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.tertiaryContainer).border(2.dp, MaterialTheme.colorScheme.tertiary, CircleShape), contentAlignment = Alignment.Center) { Text("📍", fontSize = 16.sp) }
                Text(
                    p.label, Modifier.align(Alignment.BottomCenter).wrapContentWidth(unbounded = true).offset(y = 16.dp).clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)).padding(horizontal = 6.dp, vertical = 1.dp),
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                )
            }
        }

        Column(Modifier.statusBarsPadding().padding(8.dp).align(Alignment.TopStart), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Map", fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { setStack(listOf(MapPage.Hub(false))) }) { Text("Places & trips") }
            TextButton(onClick = onDismiss) { Text("Close") }
        }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(Triple("Plays", showPlays, { v: Boolean -> showPlays = v }), Triple("Places", showPlaces, { v: Boolean -> showPlaces = v }), Triple("Trips", showTrips, { v: Boolean -> showTrips = v }))
                    .forEach { (l, on, set) -> androidx.compose.material3.FilterChip(selected = on, onClick = { set(!on); cluster = null; track = null }, label = { Text(l) }) }
            }
        }
        Column(Modifier.align(Alignment.CenterEnd).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("+" to 1.0, "−" to -1.0).forEach { (l, d) ->
                Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)).clickable { zoom = (zoom + d).coerceIn(2.0, 18.0) }, contentAlignment = Alignment.Center) { Text(l, fontSize = 20.sp) }
            }
        }
        Text(MapSettings.credit(context), fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).background(Color.White.copy(alpha = 0.7f)).padding(horizontal = 4.dp), color = Color.Black)
        if (showPlays && plays != null && plays!!.isEmpty()) Surface(Modifier.align(Alignment.Center).padding(32.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Text("No located plays yet. Turn on \"Where you listen\" in Settings > What it learned, and plays from then on appear here.", Modifier.padding(20.dp))
        }

        val sheetPlays = cluster
        if (sheetPlays != null) Surface(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = 380.dp).navigationBarsPadding(),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp,
        ) {
            val sel = track
            if (sel == null) {
                val grouped = remember(sheetPlays) { sheetPlays.groupBy { it.key }.values.map { it.first() to it.size } }
                val placeLabel = sheetPlays.firstNotNullOfOrNull { p -> p.place?.let { JwPlaces.label(context, it) } }
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(placeLabel ?: "Here", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                            Text("${sheetPlays.size} plays · ${grouped.size} songs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { cluster = null }) { Text("Close") }
                    }
                    LazyColumn {
                        items(grouped, key = { it.first.key + it.first.ts }) { (p, count) ->
                            Row(Modifier.fillMaxWidth().clickable { track = p }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                AsyncImage(model = p.artwork, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)))
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                    Text(p.artist + if (count > 1) " · ${count}×" else "", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            } else TrackDetail(sel, sheetPlays.count { it.key == sel.key }, titleOf, onBack = { track = null }, onClose = { cluster = null; track = null },
                onArtist = { onOpenArtist(sel.artist.split(Regex("[,;&]| feat\\.? ")).first().trim()) },
                onAlbum = { onOpenAlbum(sel.album, sel.artist.split(Regex("[,;&]| feat\\.? ")).first().trim()) },
                onPlay = {
                    scope.launch {
                        val t = withContext(Dispatchers.IO) { resolve(context, sel) }
                        if (t == null) Toast.makeText(context, "Couldn't find it on your server", Toast.LENGTH_SHORT).show()
                        else musicPlayer.playQueue(listOf(t), 0, "Map")
                    }
                })
        }

        // Placing a pin: the cross-hair is the map centre, so drag the map until it sits where the place is.
        if (picking) {
            Text("📍", Modifier.align(Alignment.Center).offset(y = (-14).dp), fontSize = 28.sp)
            Surface(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(12.dp), shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp,
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.OutlinedTextField(value = pinName, onValueChange = { pinName = it }, label = { Text("Name this place") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(enabled = pinName.isNotBlank(), onClick = {
                            val lat = Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(PI * (1 - 2 * cfy))))
                            val p = JwPlaces.add(context, lat, cfx * 360.0 - 180.0, pinName)
                            setPicking(false); placesVersion++; setStack(listOf(MapPage.Place(p.id)))
                        }) { Text("Save place") }
                        TextButton(onClick = { setPicking(false) }) { Text("Cancel") }
                    }
                }
            }
        }

        // Pages open over the map; "Show on map" drops them and flies to the item.
        fun fit(xs: List<Double>, ys: List<Double>) {
            cfx = (xs.min() + xs.max()) / 2; cfy = (ys.min() + ys.max()) / 2
            fun z(px: Int, span: Double) = if (span <= 1e-9) 16.0 else ln(0.6 * px / (256.0 * span)) / ln(2.0)
            zoom = minOf(z(w, xs.max() - xs.min()), z(h, ys.max() - ys.min())).coerceIn(2.0, 18.0)
        }
        when (val page = stack.lastOrNull()) {
            null -> Unit
            is MapPage.Hub -> PlacesTripsHub(page.trips, onClose = { setStack(emptyList()) }, onOpen = { setStack(stack + it) }, onNewPlace = { setStack(emptyList()); pinName = ""; setPicking(true) })
            is MapPage.Place -> PlacePage(page.id, plays.orEmpty(), onBack = { setStack(stack.dropLast(1)) }, onShow = { p ->
                setStack(emptyList()); showPlaces = true; placesVersion++; fit(listOf(wx(p.lng)), listOf(wy(p.lat)))
            })
            is MapPage.Trip -> TripPage(page.id, onBack = { setStack(stack.dropLast(1)) }, onShow = { t ->
                setStack(emptyList()); showTrips = true; focusTrip = t.id
                if (t.hidden) com.lastwave.app.data.trips.JwTrips.setHidden(context, t.id, false)
                fit(t.pts.map { wx(it.lng) }, t.pts.map { wy(it.lat) })
            })
        }

        menu?.let { m ->
            val name = when (m) { is MapTarget.P -> m.p.label; is MapTarget.T -> m.t.label.ifBlank { "Unlabelled trip" } }
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { menu = null },
                title = { Text(name) },
                text = {
                    Column {
                        listOf<Pair<String, () -> Unit>>(
                            "Open" to { setStack(stack + when (m) { is MapTarget.P -> MapPage.Place(m.p.id); is MapTarget.T -> MapPage.Trip(m.t.id) }) },
                            "Rename" to { renaming = m },
                            "Remove from map" to { when (m) { is MapTarget.P -> { JwPlaces.setHidden(context, m.p.id, true); placesVersion++ }; is MapTarget.T -> com.lastwave.app.data.trips.JwTrips.setHidden(context, m.t.id, true) } },
                            "Delete" to { when (m) { is MapTarget.P -> { JwPlaces.remove(context, m.p.id); placesVersion++ }; is MapTarget.T -> com.lastwave.app.data.trips.JwTrips.delete(context, m.t.id) } },
                        ).forEach { (l, act) -> TextButton(onClick = { menu = null; act() }, modifier = Modifier.fillMaxWidth()) { Text(l) } }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { menu = null }) { Text("Cancel") } },
            )
        }
        renaming?.let { m ->
            NameDialog(
                "Rename", when (m) { is MapTarget.P -> m.p.label; is MapTarget.T -> m.t.label }, emptyList(),
                { v -> when (m) { is MapTarget.P -> { JwPlaces.rename(context, m.p.id, v); placesVersion++ }; is MapTarget.T -> com.lastwave.app.data.trips.JwTrips.rename(context, m.t.id, v) }; renaming = null },
                { renaming = null },
            )
        }
    }
}

private suspend fun resolve(context: Context, p: MapPlay): com.lastwave.app.playback.PlayableTrack? {
    val repo = runCatching { EntryPointAccessors.fromApplication(context.applicationContext, JellyRepoEntry::class.java).repo() }.getOrNull() ?: return null
    if (p.key.startsWith("jf:")) runCatching { repo.tracksByIds(listOf(p.key.removePrefix("jf:"))).firstOrNull() }.getOrNull()?.let { return it }
    val hits = runCatching { repo.searchSongs("${p.title} ${p.artist.split(Regex("[,;&]")).first().trim()}", 10) }.getOrDefault(emptyList())
    return hits.firstOrNull { TasteEngine.norm(it.title) == TasteEngine.norm(p.title) } ?: hits.firstOrNull()
}

@Composable
private fun TrackDetail(
    p: MapPlay, here: Int, titleOf: Map<String, String>, onBack: () -> Unit, onClose: () -> Unit,
    onArtist: () -> Unit, onAlbum: () -> Unit, onPlay: () -> Unit,
) {
    val context = LocalContext.current
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val lines = buildList {
        add("Last played here ${fmt.format(Date(p.ts))}" + if (here > 1) " · $here times here" else "")
        p.place?.let { JwPlaces.label(context, it) }?.let { add("Place: $it") }
        p.route?.takeIf { it.isNotBlank() }?.let { add("Listening on: $it") }
        val wx = MapData.weather(p.wcode)
        if (p.temp != null || wx != null) add("Weather: " + listOfNotNull(p.temp?.let { "${Math.round(it)}°" }, wx).joinToString(" "))
        add(when (p.src) { "manual" -> "You picked it"; "auto" -> "It came on by itself"; "dj" -> "The DJ picked it"; else -> "Started: ${p.src ?: "unknown"}" })
        p.prev?.let { titleOf[it] }?.let { add("Played right after: $it") }
    }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(model = p.artwork, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(p.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(p.artist + if (p.album.isNotBlank()) " · ${p.album}" else "", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onClose) { Text("Close") }
        }
        lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = onPlay) { Text("Play") }
            FilledTonalButton(onClick = onArtist) { Text("Artist") }
            if (p.album.isNotBlank()) FilledTonalButton(onClick = onAlbum) { Text("Album") }
            TextButton(onClick = onBack) { Text("Back") }
        }
    }
}
