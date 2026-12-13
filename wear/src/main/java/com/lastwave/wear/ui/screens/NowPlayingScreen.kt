package com.lastwave.wear.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.clickable
import com.lastwave.core.sync.WearLyricsPayload
import kotlin.math.PI
import kotlin.math.atan2
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.rotary.onPreRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.material3.*
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lastwave.core.sync.PlaybackCommand
import com.lastwave.core.sync.WearPlaybackState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs

@Composable
fun NowPlayingScreen(
    state: WearPlaybackState,
    connected: Boolean,
    outputOnWatch: Boolean,
    onToggleOutput: () -> Unit,
    onRetry: () -> Unit,
    onAction: (PlaybackCommand.Action) -> Unit,
    onSeekTo: (Long) -> Unit,
    onAdjustVolume: (Float) -> Unit,
    onLyrics: () -> Unit,
    onQueue: () -> Unit,
    lyrics: WearLyricsPayload? = null,
    onRequestLyrics: (Long) -> Unit = {},
    playbackError: String? = null,
) {
    val list = rememberTransformingLazyColumnState()
    val haptic = LocalHapticFeedback.current
    val focus = remember { FocusRequester() }
    val threshold = with(LocalDensity.current) { 24.dp.toPx() }
    var rotary by remember { mutableFloatStateOf(0f) }
    var volume by remember(state.volumeFraction) { mutableFloatStateOf(state.volumeFraction) }
    var showVolume by remember { mutableStateOf(false) }
    LaunchedEffect(showVolume, volume) { if (showVolume) { delay(1500); showVolume = false } }
    val active = connected || outputOnWatch
    val position = playbackPosition(state, active)
    val progress = if (state.durationMs > 0) (position.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val onSurface = Color.White

    // Lyrics for the line under the controls; the screen asks for them as soon as a song is showing.
    LaunchedEffect(state.songId, connected, outputOnWatch) {
        if (!state.songId.isNullOrBlank() && lyrics == null) onRequestLyrics(state.positionMs)
    }
    val lines = lyrics?.lines.orEmpty()
    val activeLine = if (lyrics?.isSynced == true) lines.indexOfLast { it.timeMs <= position } else -1
    val lyricLine = when {
        lyrics?.isInstrumental == true -> "Instrumental"
        activeLine >= 0 -> lines[activeLine].text
        lyrics?.isSynced == true && lines.isNotEmpty() -> lines.first().text
        else -> "Lyrics"
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Blurred cover as the background. The image is tiny, so scaling it up already softens it; blur finishes the job.
        if (!state.artworkUrl.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(state.artworkUrl).size(96).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(22.dp).alpha(0.9f),
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(0.55f), Color.Black.copy(0.25f), Color.Black.copy(0.6f)))))
        ScreenScaffold(scrollState = list) { padding ->
            TransformingLazyColumn(
                state = list,
                contentPadding = padding,
                rotaryScrollableBehavior = null,
                modifier = Modifier.fillMaxSize().testTag("now-playing-list")
                    .requestFocusOnHierarchyActive().focusRequester(focus)
                    .onPreRotaryScrollEvent { event ->
                        if (!active) return@onPreRotaryScrollEvent false
                        rotary += event.verticalScrollPixels
                        if (abs(rotary) >= threshold) {
                            val delta = if (rotary > 0) 0.05f else -0.05f
                            volume = (volume + delta).coerceIn(0f, 1f)
                            showVolume = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onAdjustVolume(delta)
                            rotary = 0f
                        }
                        true
                    }.focusable(),
            ) {
                // Page one: title and artist on top, play with its progress ring and previous/next in the middle, lyrics below.
                item {
                    Box(Modifier.fillMaxWidth().height(screenHeight)) {
                        Column(Modifier.align(Alignment.TopCenter).padding(top = 26.dp, start = 30.dp, end = 30.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(state.title.ifBlank { "Nothing playing" }, style = MaterialTheme.typography.titleSmall, color = onSurface,
                                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            Text(if (showVolume) "${if (outputOnWatch) "Watch" else "Phone"} volume ${(volume * 100).toInt()}%" else state.artist,
                                style = MaterialTheme.typography.bodySmall, color = onSurface.copy(alpha = 0.78f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        }
                        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                            SideButton(Icons.Rounded.SkipPrevious, "Previous", active && state.songId != null) { onAction(PlaybackCommand.Action.SKIP_PREVIOUS) }
                            PlayRing(progress, state.isPlaying, state.isBuffering, active && state.songId != null, state.durationMs, onSeekTo) {
                                onAction(PlaybackCommand.Action.TOGGLE_PLAY_PAUSE)
                            }
                            SideButton(Icons.Rounded.SkipNext, "Next", active && state.songId != null) { onAction(PlaybackCommand.Action.SKIP_NEXT) }
                        }
                        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp, start = 34.dp, end = 34.dp)
                            .clickable { if (!connected && !outputOnWatch) onRetry() else onLyrics() },
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            if (!connected && !outputOnWatch) {
                                Text("Phone not connected", style = MaterialTheme.typography.labelMedium, color = onSurface.copy(alpha = 0.85f))
                                Text("Tap to retry", style = MaterialTheme.typography.labelSmall, color = onSurface.copy(alpha = 0.6f))
                            } else {
                                Text(lyricLine, style = MaterialTheme.typography.bodySmall, color = onSurface.copy(alpha = if (activeLine >= 0) 0.95f else 0.7f),
                                    maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
                // Page two: everything else.
                if (outputOnWatch && !playbackError.isNullOrBlank()) {
                    item { WatchAction("Playback error", playbackError) { onAction(PlaybackCommand.Action.PLAY) } }
                }
                if (active && state.songId != null) {
                    item {
                        ControlRow {
                            TransportButton(if (state.repeatMode == 1) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                when (state.repeatMode) { 1 -> "Repeat one"; 2 -> "Repeat all"; else -> "Repeat off" }, state.repeatMode != 0) {
                                onAction(PlaybackCommand.Action.CYCLE_REPEAT)
                            }
                            TransportButton(Icons.Rounded.Shuffle, if (state.shuffleEnabled) "Shuffle on" else "Shuffle off", state.shuffleEnabled) {
                                onAction(PlaybackCommand.Action.TOGGLE_SHUFFLE)
                            }
                            TransportButton(if (state.isLiked) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                                if (state.isLiked) "Unlike" else "Like", state.isLiked) { onAction(PlaybackCommand.Action.TOGGLE_LIKE) }
                        }
                    }
                    item {
                        ControlRow {
                            TransportButton(Icons.Rounded.VolumeDown, "Volume down") {
                                volume = (volume - 0.05f).coerceIn(0f, 1f); onAdjustVolume(-0.05f)
                            }
                            Text("${(volume * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, color = onSurface,
                                modifier = Modifier.widthIn(min = 44.dp), textAlign = TextAlign.Center)
                            TransportButton(Icons.Rounded.VolumeUp, "Volume up") {
                                volume = (volume + 0.05f).coerceIn(0f, 1f); onAdjustVolume(0.05f)
                            }
                        }
                    }
                }
                item { WatchAction("Queue", onClick = onQueue) }
                item {
                    WatchAction(
                        if (outputOnWatch) "Back to phone" else "Detach from phone",
                        if (outputOnWatch) "Play on your phone again" else "Play on this watch by itself",
                        onToggleOutput,
                    )
                }
            }
        }
    }
}

/** Play/pause in the middle of a progress ring; tapping the ring seeks. */
@Composable
private fun PlayRing(progress: Float, playing: Boolean, buffering: Boolean, enabled: Boolean, durationMs: Long,
    onSeekTo: (Long) -> Unit, onToggle: () -> Unit) {
    val track = Color.White.copy(alpha = 0.22f)
    val accent = MaterialTheme.colorScheme.primary
    Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().pointerInput(durationMs, enabled) {
            detectTapGestures { tap ->
                if (!enabled || durationMs <= 0L) return@detectTapGestures
                val dx = tap.x - size.width / 2f
                val dy = tap.y - size.height / 2f
                var turn = atan2(dx, -dy) / (2f * PI.toFloat())
                if (turn < 0f) turn += 1f
                onSeekTo((turn * durationMs).toLong().coerceIn(0L, durationMs))
            }
        }) {
            val stroke = 5.dp.toPx()
            val inset = stroke / 2
            val arc = Size(size.width - stroke, size.height - stroke)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(stroke))
            drawArc(accent, -90f, 360f * progress, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        FilledIconButton(onClick = onToggle, enabled = enabled, modifier = Modifier.size(64.dp)) {
            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (playing) "Pause" else "Play", modifier = Modifier.size(34.dp))
        }
    }
}

@Composable
private fun SideButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(44.dp)) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(30.dp))
    }
}

@Composable
private fun ControlRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
private fun TransportButton(icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(48.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
            contentColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(24.dp))
    }
}

@Composable
internal fun playbackPosition(state: WearPlaybackState, isActiveOutput: Boolean): Long {
    val owner = LocalLifecycleOwner.current
    var position by remember(state) { mutableLongStateOf(state.positionMs) }
    LaunchedEffect(owner, state, isActiveOutput) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            position = state.extrapolatedPositionMs()
            if (isActiveOutput && state.isPlaying && !state.isBuffering) {
                while (isActive) { delay(250); position = state.extrapolatedPositionMs() }
            }
        }
    }
    return position
}

private fun formatTime(ms: Long): String = "${ms.coerceAtLeast(0) / 60000}:${((ms.coerceAtLeast(0) / 1000) % 60).toString().padStart(2, '0')}"