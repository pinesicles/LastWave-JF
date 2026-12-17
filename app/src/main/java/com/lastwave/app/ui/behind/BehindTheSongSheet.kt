package com.lastwave.app.ui.behind

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.lastwave.app.data.behind.Behind
import com.lastwave.app.data.behind.BehindRepository
import com.lastwave.app.playback.PlayableTrack
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class BehindViewModel @Inject constructor(val repo: BehindRepository, val meaning: com.lastwave.app.data.behind.LyricMeaning) : ViewModel()

private sealed interface BehindUi {
    data object Loading : BehindUi
    data class Done(val data: Behind?) : BehindUi
}

/** Who made a song and what it's about. Saved on the phone after the first look, so it works offline. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BehindTheSongSheet(track: PlayableTrack, onDismiss: () -> Unit, viewModel: BehindViewModel = hiltViewModel()) {
    var ui by remember(track.title, track.artist) { mutableStateOf<BehindUi>(BehindUi.Loading) }
    var retry by remember { mutableStateOf(0) }
    // With Data saver on, nothing is looked up until the button is pressed (what's saved on the phone still shows).
    val saving by com.lastwave.app.data.network.DataMeter.saving.collectAsStateWithLifecycle()
    var allowOnline by remember(track.title, track.artist) { mutableStateOf(false) }
    val waiting = saving && !allowOnline && retry == 0
    LaunchedEffect(track.title, track.artist, retry, waiting) {
        ui = BehindUi.Loading
        // Show what's saved straight away, then refresh quietly if it's old.
        val saved = viewModel.repo.cached(track)
        if (waiting) { ui = BehindUi.Done(saved); return@LaunchedEffect }
        if (saved != null && retry == 0) ui = BehindUi.Done(saved)
        ui = BehindUi.Done(viewModel.repo.load(track, force = retry > 0) ?: saved)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Behind the song", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            Text(track.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
            Text(track.artist, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when (val s = ui) {
                BehindUi.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Looking this up. The first time takes a few seconds.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                is BehindUi.Done -> {
                    val d = s.data
                    when {
                        waiting && d == null -> {
                            Text("Data saver is on, so this isn't looked up automatically. It uses a little data (Genius, Last.fm, MusicBrainz, Wikipedia).",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(onClick = { allowOnline = true }) { Text("Look this song up") }
                        }
                        d == null -> Empty("Nothing saved for this song yet, and you're offline. Open this again once you're connected.") { retry++ }
                        d.isEmpty -> Empty("Couldn't find anything about this song.") { retry++ }
                        else -> {
                            Content(d, viewModel.repo.hasGenius)
                            if (waiting) TextButton(onClick = { allowOnline = true }) { Text("Look up the latest (uses data)") }
                        }
                    }
                }
            }
            LyricInsightCard(track, viewModel.meaning, (ui as? BehindUi.Done)?.data)
        }
    }
}

@Composable
private fun Empty(message: String, onRetry: () -> Unit) {
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TextButton(onClick = onRetry) { Text("Try again") }
}

@Composable
private fun Content(d: Behind, hasGenius: Boolean) {
    val uri = LocalUriHandler.current
    d.story?.let { story ->
        Card {
            Text("The story", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(story.text, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            val link = story.url
            Text(
                "From ${story.source}" + if (link != null) "  ·  Read more" else "",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                modifier = if (link != null) Modifier.clickableNoRipple { runCatching { uri.openUri(link) } } else Modifier,
            )
        }
    }
    if (d.credits.isNotEmpty()) {
        Card {
            Text("The people", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            val grouped = d.credits.groupBy { it.role }
            grouped.entries.forEachIndexed { i, (role, list) ->
                if (i > 0) Spacer(Modifier.height(10.dp))
                Text(role, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    list.joinToString(", ") { c -> if (c.detail != null) "${c.name} (${c.detail})" else c.name },
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                )
            }
        }
    }
    if (d.annotations.isNotEmpty()) {
        Text("Lyric annotations", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        d.annotations.forEach { AnnotationCard(it) }
        d.geniusUrl?.let { link ->
            Text(
                "Annotations from Genius  ·  Open the song page", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickableNoRipple { runCatching { uri.openUri(link) } },
            )
        }
    } else if (!hasGenius) {
        Text(
            "Add a Genius token in Settings to see lyric annotations and a fuller story.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    val facts = listOfNotNull(d.album?.let { "Album" to it }, d.released?.let { "Released" to it }, d.genres.takeIf { it.isNotEmpty() }?.let { "Genres" to it.joinToString(", ") })
    if (facts.isNotEmpty()) {
        Card {
            facts.forEachIndexed { i, (k, v) ->
                if (i > 0) Spacer(Modifier.height(8.dp))
                Text(k, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(v, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }
        }
    }
    Text(
        "Credits from your file tags, MusicBrainz and Genius. Stories from Genius, Last.fm and Wikipedia. Saved on this phone.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) { content() }
    }
}

private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)

/** A quoted lyric line with its explanation. Long explanations fold until tapped. */
@Composable
private fun AnnotationCard(a: com.lastwave.app.data.behind.Annotation) {
    var open by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().clickableNoRipple { open = !open },
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "\u201c${a.fragment}\u201d", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary, maxLines = if (open) Int.MAX_VALUE else 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                a.text, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) Int.MAX_VALUE else 5,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            if (!open && a.text.length > 260) {
                Text("Tap to read more", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The lyrics on their own: the lines the song keeps repeating and its recurring words, plus an optional on-device explanation. */
@Composable
internal fun LyricInsightCard(
    track: PlayableTrack,
    meaning: com.lastwave.app.data.behind.LyricMeaning,
    behind: Behind?,
    wrap: @Composable (@Composable () -> Unit) -> Unit = { Card(it) },
) {
    val enabled by meaning.enabled.collectAsStateWithLifecycle()
    val installed by meaning.installed.collectAsStateWithLifecycle()
    val hasGemini by meaning.hasGemini.collectAsStateWithLifecycle()
    if (!(enabled && installed) && !hasGemini) return
    var answer by remember(track.title, track.artist) { mutableStateOf(meaning.saved(track)) }
    var viaGemini by remember(track.title, track.artist) { mutableStateOf(meaning.savedViaGemini(track)) }
    var busy by remember(track.title, track.artist) { mutableStateOf(false) }
    var note by remember(track.title, track.artist) { mutableStateOf<String?>(null) }
    val error by meaning.error.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun run() {
        busy = true; note = null
        scope.launch {
            val text = kotlinx.coroutines.withTimeoutOrNull(30_000) { meaning.lyricsOf(track) }
            if (text == null) note = "No lyrics found for this song."
            else {
                val others = behind?.let { b -> listOfNotNull(b.story?.text) + b.annotations.take(3).map { it.text } }?.joinToString(" ")
                meaning.explain(track, text, others)?.let { answer = it; viaGemini = meaning.lastViaGemini }
            }
            busy = false
        }
    }
    wrap {
        Text("What the lyrics mean", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        val a = answer
        when {
            busy -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(if (hasGemini) "Reading the lyrics\u2026" else "Reading the lyrics. This can take up to a minute.", style = MaterialTheme.typography.bodySmall)
            }
            a != null -> {
                Text(a, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Text(if (viaGemini) "Written by Gemini. It can still be wrong about slang and in-jokes." else "Written on this phone by a small model. It can be wrong, especially for songs that aren\u2019t in English.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.material3.TextButton(onClick = { run() }) { Text("Try again") }
            }
            else -> androidx.compose.material3.TextButton(onClick = { run() }) { Text("Explain this song") }
        }
        (note ?: error)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}
