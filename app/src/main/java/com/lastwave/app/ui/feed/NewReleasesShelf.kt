package com.lastwave.app.ui.feed

import com.lastwave.app.data.follow.Release
import com.lastwave.app.data.jellyfin.importer.ImportMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lastwave.app.data.follow.followEntry
import com.lastwave.app.ui.library.CoverCard
import java.text.DateFormat
import java.util.Date

/**
 * Opens a release from the followed-artists shelf as an album page from YouTube Music, where a track can be picked or the
 * whole album played (the release list itself comes from Apple's catalogue, but nothing opens in Apple Music).
 */
@Composable
fun rememberOpenRelease(): (Release) -> Unit {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    return remember(context) {
        { r: Release ->
            scope.launch {
                val entry = followEntry(context)
                val best = withContext(Dispatchers.IO) {
                    runCatching {
                        val wantTitle = ImportMatcher.norm(r.title)
                        val wantArtist = ImportMatcher.norm(r.artist)
                        val found = entry.innerTube().searchAlbums("${r.artist} ${r.title}", limit = 10)
                        found.firstOrNull { ImportMatcher.norm(it.name) == wantTitle && it.artist?.let { a -> ImportMatcher.norm(a).contains(wantArtist) || wantArtist.contains(ImportMatcher.norm(a)) } != false }
                            ?: found.firstOrNull { ImportMatcher.norm(it.name) == wantTitle }
                            ?: found.firstOrNull()
                    }.getOrNull()
                }
                if (best != null) entry.albumNavigator().openAlbum(best.name, best.artist ?: r.artist, best.browseId, youtubeOnly = true)
                else android.widget.Toast.makeText(context, "Couldn't find \"${r.title}\" on YouTube Music yet", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/** Newest releases of the artists you follow. Tapping one opens the album from YouTube Music. */
@Composable
fun NewReleasesShelf() {
    val context = LocalContext.current
    val entry = remember(context) { followEntry(context) }
    val names by entry.followed().names.collectAsState()
    val list by entry.releases().releases.collectAsState()
    LaunchedEffect(names) { runCatching { entry.releases().refresh() } }
    if (names.isEmpty() || list.isEmpty()) return
    val lookup = com.lastwave.app.ui.library.rememberReleaseLookup()
    val openRelease = rememberOpenRelease()
    val df = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    Column {
        Text("New releases", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 2.dp))
        Text(
            "From artists you follow", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list.take(24), key = { it.artist + "|" + it.title }) { r ->
                val st = lookup(r.artist, r.title)
                CoverCard(
                    badge = st.badge,
                    title = r.title,
                    subtitle = r.artist + " · " + df.format(Date(r.dateMs)),
                    coverUrl = r.cover,
                    round = false,
                    onClick = { openRelease(r) },
                    modifier = Modifier.width(150.dp),
                )
            }
        }
    }
}
