package com.lastwave.app.ui.map

import android.Manifest
import android.content.Context
import android.location.LocationManager
import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.lastwave.app.data.taste.JwPlaces
import com.lastwave.app.data.taste.TasteHook
import com.lastwave.app.data.trips.JwTrips
import com.lastwave.app.data.trips.Regular
import com.lastwave.app.data.trips.TripMusic
import com.lastwave.app.ui.home.ArtistAlbumNavBridgeHome
import com.lastwave.app.ui.player.LocalMusicPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor
import kotlin.math.pow

private class PlaceStat(val label: String, val plays: Int, val cover: String?, val lat: Double?, val lng: Double?)
private class CardData(val centerLat: Double?, val centerLng: Double?, val placed: Int, val places: List<PlaceStat>)

private const val MINI_ZOOM = 14

private fun load(context: Context): CardData {
    val plays = TasteHook.get(context)?.mapPlays().orEmpty()
    val spots = JwPlaces.all(context)
    // Only places you named or keep coming back to; a single song somewhere once isn't a "place".
    val places = plays.filter { it.place != null }.groupBy { it.place!! }.filter { (id, l) ->
        spots.firstOrNull { it.id == id }?.label?.isNotBlank() == true || l.map { Regular.dayStart(it.ts) }.distinct().size >= Regular.MIN_PLACE_DAYS
    }.map { (id, l) ->
        val spot = spots.firstOrNull { it.id == id }
        val cover = l.groupBy { it.key }.maxByOrNull { it.value.size }?.value?.firstNotNullOfOrNull { it.artwork }
        PlaceStat(spot?.label?.takeIf { it.isNotBlank() }.orEmpty(), l.size, cover, spot?.lat, spot?.lng)
    }.sortedByDescending { it.plays }.take(3)
    // Where you are now if the phone knows (and allows it), otherwise where you last played something.
    val here = if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    } else null
    val last = plays.firstOrNull()
    return CardData(here?.latitude ?: last?.lat, here?.longitude ?: last?.lng, plays.size, places)
}

internal fun placeEmoji(label: String): String {
    val l = label.lowercase()
    return when {
        "home" in l -> "🏠"; "work" in l || "office" in l -> "💼"; "gym" in l -> "💪"; "uni" in l || "school" in l || "campus" in l -> "🎓"
        "cafe" in l || "café" in l || "coffee" in l -> "☕"; "park" in l -> "🌳"; "beach" in l -> "🏖️"; else -> "📍"
    }
}

internal fun tripEmoji(t: JwTrips.Trip): String {
    val mps = t.metres / ((t.end - t.start) / 1000.0).coerceAtLeast(1.0)
    return if (mps > 5.5) "🚗" else if (mps > 2.2) "🚲" else "🚶"
}

/** Home section: a small live map of where you are, your top places on the left and latest trips on the right. Tap anything to open the full map. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeMapCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = LocalMusicPlayer.current
    val nav = hiltViewModel<ArtistAlbumNavBridgeHome>().navigator
    var open by remember { mutableStateOf(false) }
    var openOnTrips by remember { mutableStateOf(false) }
    val data by produceState<CardData?>(null) { value = withContext(Dispatchers.IO) { load(context) } }
    val trips by JwTrips.trips.collectAsState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { JwTrips.load(context) } }
    // The latest run of each regular route (one-off drives are left out).
    val latest = remember(trips) { Regular.routes(trips).filter { !it.hidden }.take(3).map { it.first } }

    if (open) ListenMapDialog(
        onDismiss = { open = false },
        onOpenArtist = { open = false; nav.openArtist(it) },
        onOpenAlbum = { t, a -> open = false; nav.openAlbum(t, a) },
        startOnTrips = openOnTrips,
    )

    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MiniMap(data, latest, onClick = { openOnTrips = false; open = true })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("📍 Places", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                val places = data?.places.orEmpty()
                if (places.isEmpty()) Hint("Play music out and about and your favourite spots pop up here.") { openOnTrips = false; open = true }
                places.forEachIndexed { i, p -> PlaceCard(i, p) { openOnTrips = false; open = true } }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("🧭 Trips", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                if (latest.isEmpty()) Hint("Switch on trip recording to see your journeys here.") { openOnTrips = true; open = true }
                latest.forEach { t ->
                    TripCard(
                        t,
                        onPlay = {
                            scope.launch {
                                val tracks = withContext(Dispatchers.IO) { TripMusic.playable(context, TripMusic.songs(context, TripMusic.sameLabel(trips, t))) }
                                if (tracks.isEmpty()) Toast.makeText(context, "Couldn't find any of this trip's songs", Toast.LENGTH_SHORT).show()
                                else player.playQueue(tracks, 0, sourceLabel = t.label.ifBlank { "Trip" } + " soundtrack")
                            }
                        },
                        onOpen = { openOnTrips = true; open = true },
                    )
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PlaceCard(rank: Int, p: PlaceStat, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                if (p.cover != null) AsyncImage(model = p.cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Text(placeEmoji(p.label), fontSize = 18.sp)
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(
                    (if (p.label.isBlank()) "New spot" else placeEmoji(p.label) + " " + p.label), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    (if (rank == 0) "🔥 " else "") + "${p.plays} plays", maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TripCard(t: JwTrips.Trip, onPlay: () -> Unit, onOpen: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onTertiaryContainer
    Surface(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).combinedClickable(onClick = onPlay, onLongClick = onOpen),
        shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // The route itself, scaled to fit the square.
            Canvas(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)).padding(6.dp)) {
                val xs = t.pts.map { it.lng }; val ys = t.pts.map { it.lat }
                val spanX = (xs.max() - xs.min()).coerceAtLeast(1e-9) * kotlin.math.cos(Math.toRadians(ys.average()))
                val spanY = (ys.max() - ys.min()).coerceAtLeast(1e-9)
                val k = minOf(size.width / spanX, size.height / spanY).toFloat()
                val ox = (size.width - (spanX * k).toFloat()) / 2f; val oy = (size.height - (spanY * k).toFloat()) / 2f
                val path = Path()
                t.pts.forEachIndexed { i, p ->
                    val x = ox + ((p.lng - xs.min()) * kotlin.math.cos(Math.toRadians(ys.average())) * k).toFloat()
                    val y = oy + ((ys.max() - p.lat) * k).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, ink, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(
                    tripEmoji(t) + " " + t.label.ifBlank { "Trip" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold, color = ink,
                )
                Text(
                    "%.1f km · %d min · ".format(t.metres / 1000.0, ((t.end - t.start) / 60_000L).coerceAtLeast(1)) + SimpleDateFormat("EEE", Locale.getDefault()).format(Date(t.start)),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = ink.copy(alpha = 0.75f),
                )
                Text("▶ tap for its music", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = ink.copy(alpha = 0.75f))
            }
        }
    }
}

/** The map strip: tiles around where you are, your top places as cover pins, your latest trips as coloured routes, and a pulsing dot for you. */
@Composable
private fun MiniMap(data: CardData?, trips: List<JwTrips.Trip>, onClick: () -> Unit) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(28.dp)
    val tiles = remember { mutableStateMapOf<String, ImageBitmap>() }
    var w by remember { mutableStateOf(1) }
    var h by remember { mutableStateOf(1) }
    val lat = data?.centerLat; val lng = data?.centerLng
    val routeColors = listOf(MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.primary)
    val pulse by rememberInfiniteTransition(label = "here").animateFloat(0f, 1f, infiniteRepeatable(tween(1800), RepeatMode.Restart), label = "p")

    Box(Modifier.fillMaxWidth().height(210.dp).clip(shape).background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer)))
        .clickable(onClick = onClick).onSizeChanged { w = it.width.coerceAtLeast(1); h = it.height.coerceAtLeast(1) }) {
        if (lat != null && lng != null) {
            val cfx = wx(lng); val cfy = wy(lat)
            val n = 1 shl MINI_ZOOM
            val left = cfx * n - (w / 2.0) / 256.0; val top = cfy * n - (h / 2.0) / 256.0
            val tx0 = floor(left).toInt(); val tx1 = floor(left + w / 256.0).toInt(); val ty0 = floor(top).toInt(); val ty1 = floor(top + h / 256.0).toInt()
            val wanted = buildList { for (ty in ty0..ty1) for (tx in tx0..tx1) if (ty in 0 until n) add(Triple(tx, ty, MapSettings.url(context, MINI_ZOOM, ((tx % n) + n) % n, ty))) }
            val urls = wanted.map { it.third }
            LaunchedEffect(urls) { urls.filter { it !in tiles }.forEach { u -> launch { Tiles.get(context, u)?.let { tiles[u] = it } } } }
            val world = 256.0 * 2.0.pow(MINI_ZOOM)
            fun sx(g: Double) = ((g - cfx) * world + w / 2.0).toFloat()
            fun sy(g: Double) = ((g - cfy) * world + h / 2.0).toFloat()
            Canvas(Modifier.fillMaxSize()) {
                wanted.forEach { (tx, ty, u) ->
                    val bmp = tiles[u] ?: return@forEach
                    drawImage(bmp, dstOffset = IntOffset(Math.round(((tx - left) * 256.0).toFloat()), Math.round(((ty - top) * 256.0).toFloat())), dstSize = IntSize(257, 257))
                }
                trips.forEachIndexed { i, t ->
                    val path = Path()
                    t.pts.forEachIndexed { j, p -> if (j == 0) path.moveTo(sx(wx(p.lng)), sy(wy(p.lat))) else path.lineTo(sx(wx(p.lng)), sy(wy(p.lat))) }
                    drawPath(path, routeColors[i % routeColors.size], style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round), alpha = 0.9f)
                }
                // You: a soft ring that grows and fades, then the dot.
                val c = Offset(size.width / 2f, size.height / 2f)
                drawCircle(Color(0xFF1E88E5).copy(alpha = 0.35f * (1f - pulse)), radius = 14.dp.toPx() + 26.dp.toPx() * pulse, center = c)
                drawCircle(Color.White, radius = 9.dp.toPx(), center = c)
                drawCircle(Color(0xFF1E88E5), radius = 6.dp.toPx(), center = c)
            }
            data?.places.orEmpty().forEach { p ->
                val pl = p.lat ?: return@forEach; val pg = p.lng ?: return@forEach
                val x = sx(wx(pg)); val y = sy(wy(pl))
                if (x < 0 || y < 0 || x > w || y > h) return@forEach
                val half = with(androidx.compose.ui.platform.LocalDensity.current) { 18.dp.toPx() }.toInt()
                Box(Modifier.offset { IntOffset(x.toInt() - half, y.toInt() - half) }.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface).border(2.dp, MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                    if (p.cover != null) AsyncImage(model = p.cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) else Text(placeEmoji(p.label), fontSize = 16.sp)
                }
            }
        } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("🌍 Where do you listen?\nPlay music out and about and it all lands here.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Medium)
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))).padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 12.dp)) {
            Column {
                Text("🗺️ Your map", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("${data?.placed ?: 0} plays pinned · ${trips.size.coerceAtLeast(0)} recent trips · tap to explore", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
