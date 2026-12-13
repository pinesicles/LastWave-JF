package com.lastwave.wear.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.lastwave.core.sync.WearLyricsPayload
import com.lastwave.core.sync.WearPlaybackState
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Lyrics over a fluid background in the cover's colours. The current line sits in the middle, the lines around it
 * shrink and fade towards the top and bottom. Tap a line to jump to it (timed lyrics).
 */
@Composable
fun LyricsScreen(state: WearPlaybackState, lyrics: WearLyricsPayload?, connected: Boolean,
    onRetry: () -> Unit, onRequestLyrics: (Long) -> Unit, onSeekTo: (Long) -> Unit,
    outputOnWatch: Boolean = false) {
    val position = playbackPosition(state, connected || outputOnWatch)
    val lines = lyrics?.lines.orEmpty()
    val synced = lyrics?.isSynced == true
    val active = if (synced) lines.indexOfLast { it.timeMs <= position } else -1
    val needsWindow = lyrics == null || (synced && lines.isNotEmpty() &&
        ((position < lines.first().timeMs && lyrics.startIndex > 0) ||
            (active >= lines.lastIndex - 2 && lyrics.startIndex + lines.size < lyrics.totalLines)))
    var timedOut by remember(state.songId) { mutableStateOf(false) }
    LaunchedEffect(state.songId, lyrics?.startIndex, connected, needsWindow, outputOnWatch) {
        if (!state.songId.isNullOrBlank() && needsWindow) onRequestLyrics(position)
    }
    LaunchedEffect(state.songId, lyrics) { if (lyrics == null) { delay(9000); timedOut = true } }

    val base = MaterialTheme.colorScheme
    val colors = rememberCoverColors(state.artworkUrl, listOf(base.primaryContainer, base.tertiaryContainer, base.secondaryContainer))
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        FluidBackground(colors)
        val height = LocalConfiguration.current.screenHeightDp.dp
        when {
            state.songId == null -> Message("Nothing playing")
            lyrics == null && timedOut -> Message("Lyrics unavailable", "Tap to retry") { timedOut = false; onRequestLyrics(position) }
            lyrics == null -> Message(if (!connected && !outputOnWatch) "Waiting for phone, then the web" else "Loading lyrics…")
            lyrics.isInstrumental -> Message("Instrumental")
            lines.isNotEmpty() -> {
                val list = rememberLazyListState()
                LaunchedEffect(active, lyrics.startIndex) {
                    if (active < 0) return@LaunchedEffect
                    val visible = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == active }
                    if (visible == null) { list.scrollToItem(active); return@LaunchedEffect }
                    val info = list.layoutInfo
                    val center = info.viewportStartOffset + (info.viewportEndOffset - info.viewportStartOffset) / 2
                    list.animateScrollBy((visible.offset + visible.size / 2 - center).toFloat(), tween(450))
                }
                LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = height / 2),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    itemsIndexed(lines, key = { index, _ -> lyrics.startIndex + index }) { index, line ->
                        val distance = if (active < 0) 1 else abs(index - active)
                        val scale by animateFloatAsState(when (distance) { 0 -> 1f; 1 -> 0.8f; else -> 0.64f }, tween(350), label = "scale")
                        val alpha by animateFloatAsState(when (distance) { 0 -> 1f; 1 -> 0.55f; 2 -> 0.32f; else -> 0.18f }, tween(350), label = "alpha")
                        Text(line.text,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (distance == 0) FontWeight.Bold else FontWeight.Medium,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                                .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
                                .clickable(enabled = synced) { onSeekTo(line.timeMs) }
                                .padding(horizontal = 26.dp, vertical = 10.dp))
                    }
                }
            }
            !lyrics.plainLyrics.isNullOrBlank() -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = height / 3),
                horizontalAlignment = Alignment.CenterHorizontally) {
                itemsIndexed(lyrics.plainLyrics.orEmpty().lines()) { _, line ->
                    Text(line, color = Color.White.copy(alpha = 0.9f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 6.dp))
                }
            }
            else -> Message("No lyrics found")
        }
        if (!connected && !outputOnWatch) {
            Text("Phone not connected", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp).clickable(onClick = onRetry))
        }
    }
}

@Composable
private fun BoxScope.Message(title: String, sub: String? = null, onClick: (() -> Unit)? = null) {
    Column(Modifier.align(Alignment.Center).padding(32.dp).let { if (onClick != null) it.clickable(onClick = onClick) else it },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall)
        if (sub != null) Text(sub, color = Color.White.copy(alpha = 0.7f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
    }
}
