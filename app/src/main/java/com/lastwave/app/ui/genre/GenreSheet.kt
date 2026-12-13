package com.lastwave.app.ui.genre

import com.lastwave.app.ui.common.scrollIfLong
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.lastwave.app.data.jellyfin.JellyConnectivity
import com.lastwave.app.data.jellyfin.JellyfinRepository
import com.lastwave.app.data.jellyfin.jellyfinItemIdOrNull
import com.lastwave.app.data.search.SearchRepository
import com.lastwave.app.data.search.SearchTab
import com.lastwave.app.data.taste.TasteEngine
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.PlayableTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One song on the genre page: how often you've played it, and (for the rest) how much I think you'd like it. */
data class GenreRow(val track: PlayableTrack, val plays: Int, val guess: Double)

data class GenreUi(
    val loading: Boolean = true,
    /** Where the list came from, in words. */
    val source: String = "",
    val rows: List<GenreRow> = emptyList(),
)

/**
 * The genre page behind the genre tag on Now Playing.
 * Server reachable: your library's songs of that genre. Online without the server: YouTube Music songs for it plus your
 * downloads. Offline: your downloads. Each list puts what you play most first, then the rest by how much you'd probably enjoy it.
 */
@HiltViewModel
class GenreViewModel @Inject constructor(
    private val taste: TasteEngine,
    private val repo: JellyfinRepository,
    private val connectivity: JellyConnectivity,
    private val search: SearchRepository,
    val player: MusicPlayer,
) : ViewModel() {
    private val _ui = MutableStateFlow(GenreUi())
    val ui: StateFlow<GenreUi> = _ui.asStateFlow()

    /** The first genre of [track] (as normalised text), or null when it has none. */
    suspend fun genreOf(track: PlayableTrack): String? =
        runCatching { taste.genresFor(track).firstOrNull() }.getOrNull()

    private fun keyOf(t: PlayableTrack): String =
        t.jellyfinItemIdOrNull()?.let { "jf:$it" } ?: (TasteEngine.norm(t.artist) + "|" + TasteEngine.norm(t.title))

    private fun matches(t: PlayableTrack, g: String) = taste.cachedGenres(t).any { it == g }

    fun load(genre: String) {
        val g = TasteEngine.norm(genre)
        _ui.value = GenreUi(loading = true)
        viewModelScope.launch(Dispatchers.IO) {
            val plays = runCatching { taste.plays(0L, System.currentTimeMillis() + 1) }.getOrDefault(emptyList())
            val counts = HashMap<String, Int>()
            plays.forEach { counts[it.key] = (counts[it.key] ?: 0) + 1 }
            val artistsInGenre = plays.filter { r -> r.genres.any { TasteEngine.norm(it) == g } }
                .groupingBy { TasteEngine.norm(it.artist) }.eachCount().entries.sortedByDescending { it.value }.take(3).map { it.key }
            val profile = taste.profile()
            fun rank(tracks: List<PlayableTrack>, genresOf: (PlayableTrack) -> List<String>, fav: (PlayableTrack) -> Boolean = { false }) =
                tracks.map { t ->
                    GenreRow(t, counts[keyOf(t)] ?: 0, profile.score(t, genresOf(t).ifEmpty { listOf(g) }, fav(t), explore = 0.35))
                }.sortedWith(compareByDescending<GenreRow> { it.plays }.thenByDescending { it.guess })
            fun downloads() = runCatching { repo.downloadedTracks() }.getOrDefault(emptyList()).filter { matches(it, g) }

            val online = connectivity.online.value
            val serverUp = online && repo.currentSession() != null &&
                withTimeoutOrNull(3_000L) { runCatching { repo.genreNames(); true }.getOrDefault(false) } == true
            if (serverUp) {
                val items = runCatching { repo.djSongs(genres = listOf(taste.raw(g)), limit = 200) }.getOrDefault(emptyList())
                val pairs = runCatching { repo.playablePairs(items) }.getOrDefault(emptyList())
                if (pairs.isNotEmpty()) {
                    val byId = pairs.associate { (item, t) -> (t.internalTrackId ?: t.title) to item }
                    val rows = rank(
                        pairs.map { it.second },
                        genresOf = { t -> byId[t.internalTrackId ?: t.title]?.genres?.map { TasteEngine.norm(it) }.orEmpty() },
                        fav = { t -> byId[t.internalTrackId ?: t.title]?.isFavorite == true },
                    )
                    _ui.value = GenreUi(false, "From your library", rows)
                    return@launch
                }
            }
            if (online) {
                // No server: YouTube Music for the genre and for the artists you play in it, plus what's downloaded.
                val queries = listOf("$genre music") + artistsInGenre.map { "$it $genre" }
                val found = ArrayList<PlayableTrack>()
                for (q in queries) {
                    val hits = runCatching { search.search(SearchTab.TRACKS, q) }.getOrDefault(emptyList())
                    hits.filter { !it.videoId.isNullOrBlank() }.forEach {
                        found += PlayableTrack(
                            title = it.name, artist = it.artist.orEmpty(), album = it.subtitle, artworkUrl = it.artworkUrl,
                            videoId = it.videoId, durationMs = it.durationMs,
                        )
                    }
                }
                val dl = downloads()
                val all = (dl + found).distinctBy { keyOf(it) }
                if (all.isNotEmpty()) {
                    _ui.value = GenreUi(false, "YouTube Music and your downloads", rank(all, genresOf = { taste.cachedGenres(it) }))
                    return@launch
                }
            }
            val dl = downloads()
            _ui.value = GenreUi(false, if (dl.isEmpty()) "" else "Your downloads", rank(dl, genresOf = { taste.cachedGenres(it) }))
        }
    }

    fun play(rows: List<GenreRow>, index: Int, genre: String, shuffle: Boolean = false) {
        if (rows.isEmpty()) return
        player.playQueue(rows.map { it.track }, index, sourceLabel = genre, startShuffled = shuffle)
    }
}

/** The genre as shown on Now Playing and the page: "hip hop" becomes "Hip Hop". */
fun prettyGenre(g: String) = g.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

/** A small tappable genre label for Now Playing; shows nothing for songs without a genre. */
@Composable
fun GenreTag(track: PlayableTrack, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier, viewModel: GenreViewModel = hiltViewModel()) {
    var genre by remember(track.title, track.artist) { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(track.title, track.artist, track.internalTrackId) { genre = viewModel.genreOf(track) }
    val g = genre ?: return
    Surface(
        onClick = { open = true },
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.14f),
        contentColor = color.copy(alpha = 0.9f),
        modifier = modifier,
    ) {
        Text(
            prettyGenre(g),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
    if (open) GenreSheet(g, onDismiss = { open = false }, viewModel = viewModel)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GenreSheet(genre: String, onDismiss: () -> Unit, viewModel: GenreViewModel = hiltViewModel()) {
    val ui by viewModel.ui.collectAsState()
    LaunchedEffect(genre) { viewModel.load(genre) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text(prettyGenre(genre), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold)
            if (ui.source.isNotBlank()) {
                Text(ui.source, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { viewModel.play(ui.rows, 0, genre); onDismiss() }, enabled = ui.rows.isNotEmpty()) { Text("Play") }
                OutlinedButton(onClick = { viewModel.play(ui.rows, 0, genre, shuffle = true); onDismiss() }, enabled = ui.rows.isNotEmpty()) { Text("Shuffle") }
            }
            Spacer(Modifier.height(8.dp))
        }
        when {
            ui.loading -> Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            ui.rows.isEmpty() -> Box(Modifier.fillMaxWidth().height(160.dp).padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Nothing in ${prettyGenre(genre)} to play right now. Connect to your server or download some songs of this genre.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(Modifier.fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
                itemsIndexed(ui.rows, key = { i, r -> "$i|${r.track.internalTrackId ?: r.track.videoId ?: r.track.title}" }) { i, r ->
                    Row(
                        Modifier.fillMaxWidth().clickable { viewModel.play(ui.rows, i, genre); onDismiss() }.padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = r.track.artworkUrl, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.scrollIfLong())
                            Text(r.track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.scrollIfLong())
                        }
                        Text(
                            if (r.plays > 0) "${r.plays} ${if (r.plays == 1) "play" else "plays"}" else "Not played",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
