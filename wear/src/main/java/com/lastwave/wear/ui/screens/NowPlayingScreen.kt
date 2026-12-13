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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.lazy.rememberLazyListState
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
    remoteName: String? = null,
    onDevices: () -> Unit = {},
    onStopControl: () -> Unit = {},
) {
    val list = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val focus = remember { FocusRequester() }
    val threshold = with(LocalDensity.current) { 24.dp.toPx() }
    var rotary by remember { mutableFloatStateOf(0f) }
    var volume by remember(state.volumeFraction) { mutableFloatStateOf(state.volumeFraction) }
    var showVolume by remember { mutableStateOf(false) }
    var seeking by remember { mutableStateOf(false) }
    val pager = androidx.compose.foundation.pager.rememberPagerState(initialPage = 1) { 2 }
    val fade = Modifier.then(if (seeking) Modifier.blur(10.dp).alpha(0.35f) else Modifier)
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
                model = ImageRequest.Builder(LocalContext.current).data(state.artworkUrl).size(160).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(4.dp),
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(0.42f), Color.Black.copy(0.08f), Color.Black.copy(0.5f)))))
        ScreenScaffold(scrollState = list) { padding ->
            // Two screens that flick between each other: the cover with a clock above, the controls below.
            VerticalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            if (page == 0) CoverClockPage(state.artworkUrl) else LazyColumn(
                state = list,
                contentPadding = PaddingValues(0.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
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
                    Box(Modifier.fillParentMaxSize()) {
                        Column(Modifier.align(Alignment.TopCenter).then(fade).padding(top = 26.dp, start = 30.dp, end = 30.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(state.title.ifBlank { "Nothing playing" }, style = MaterialTheme.typography.titleSmall, color = onSurface,
                                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            Text(if (showVolume) "${if (remoteName != null) remoteName else if (outputOnWatch) "Watch" else "Phone"} volume ${(volume * 100).toInt()}%" else state.artist,
                                style = MaterialTheme.typography.bodySmall, color = onSurface.copy(alpha = 0.78f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        }
                        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(fade) { SideButton(Icons.Rounded.SkipPrevious, "Previous", active && state.songId != null) { onAction(PlaybackCommand.Action.SKIP_PREVIOUS) } }
                            PlayRing(progress, state.isPlaying, state.isBuffering, active && state.songId != null, state.durationMs, onSeekTo, { seeking = it }) {
                                onAction(PlaybackCommand.Action.TOGGLE_PLAY_PAUSE)
                            }
                            Box(fade) { SideButton(Icons.Rounded.SkipNext, "Next", active && state.songId != null) { onAction(PlaybackCommand.Action.SKIP_NEXT) } }
                        }
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().then(fade)
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.92f))))
                            .clickable { if (!connected && !outputOnWatch) onRetry() else onLyrics() }
                            .padding(top = 34.dp, bottom = 20.dp, start = 30.dp, end = 30.dp),
                            contentAlignment = Alignment.Center) {
                            if (!connected && !outputOnWatch) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("Phone not connected", style = MaterialTheme.typography.labelMedium, color = onSurface.copy(alpha = 0.9f))
                                    Text("Tap to retry", style = MaterialTheme.typography.labelSmall, color = onSurface.copy(alpha = 0.6f))
                                }
                            } else {
                                Text(lyricLine, style = MaterialTheme.typography.bodyMedium, color = onSurface.copy(alpha = if (activeLine >= 0) 1f else 0.7f),
                                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
                // Page two: everything else.
                if (outputOnWatch && !playbackError.isNullOrBlank()) {
                    item { PageButton("Playback error", playbackError) { onAction(PlaybackCommand.Action.PLAY) } }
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
                if (remoteName == null) item { PageButton("Queue", onClick = onQueue) }
                item { PageButton("Devices", if (remoteName != null) "Controlling $remoteName" else "Control another device", onDevices) }
                item {
                    if (remoteName != null) PageButton("Stop controlling", "Back to your phone and watch", onStopControl)
                    else PageButton(
                        if (outputOnWatch) "Back to phone" else "Detach from phone",
                        if (outputOnWatch) "Play on your phone again" else "Play on this watch by itself",
                        onToggleOutput,
                    )
                }
                item { Spacer(Modifier.height(40.dp)) }
            }
            }
        }
    }
}

/**
 * Play/pause in the middle of a progress ring. Hold the button to seek: the rest of the screen blurs, a pin appears on
 * the ring at the current spot, and moving a finger around the ring moves the pin. Lifting the finger jumps there.
 */
@Composable
private fun PlayRing(progress: Float, playing: Boolean, buffering: Boolean, enabled: Boolean, durationMs: Long,
    onSeekTo: (Long) -> Unit, onSeeking: (Boolean) -> Unit, onToggle: () -> Unit) {
    val track = Color.White.copy(alpha = 0.22f)
    val accent = MaterialTheme.colorScheme.primary
    val haptic = LocalHapticFeedback.current
    var seek by remember { mutableStateOf<Float?>(null) }
    val current by rememberUpdatedState(progress)
    val shown = seek ?: progress
    Box(
        Modifier.size(78.dp)
            .pointerInput(enabled) { detectTapGestures(onTap = { if (enabled) onToggle() }) }
            .pointerInput(enabled, durationMs) {
                if (!enabled || durationMs <= 0L) return@pointerInput
                fun frac(p: Offset): Float {
                    var t = atan2(p.x - size.width / 2f, -(p.y - size.height / 2f)) / (2f * PI.toFloat())
                    if (t < 0f) t += 1f
                    return t
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = { seek = current; onSeeking(true); haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                    onDrag = { change, _ -> change.consume(); seek = frac(change.position) },
                    onDragEnd = { seek?.let { onSeekTo((it * durationMs).toLong().coerceIn(0L, durationMs)) }; seek = null; onSeeking(false) },
                    onDragCancel = { seek = null; onSeeking(false) },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = (if (seek != null) 6.dp else 4.dp).toPx()
            val inset = stroke / 2
            val arc = Size(size.width - stroke, size.height - stroke)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(stroke))
            drawArc(accent, -90f, 360f * shown, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
            if (seek != null) {
                // The pin, riding on the ring.
                val ang = (-90f + 360f * shown) * (PI.toFloat() / 180f)
                val r = (size.width - stroke) / 2f
                val c = Offset(size.width / 2f + r * kotlin.math.cos(ang), size.height / 2f + r * kotlin.math.sin(ang))
                drawCircle(Color.White, 9.dp.toPx(), c)
                drawCircle(accent, 5.dp.toPx(), c)
            }
        }
        if (seek != null) {
            Text(formatTime((shown * durationMs).toLong()), style = MaterialTheme.typography.titleSmall, color = Color.White, fontWeight = FontWeight.Bold)
        } else {
            Box(Modifier.size(64.dp).glass(CircleShape, 1.5f), contentAlignment = Alignment.Center) {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = if (playing) "Pause" else "Play",
                    tint = Color.White.copy(alpha = if (enabled) 1f else 0.4f), modifier = Modifier.size(36.dp))
            }
        }
    }
}

@Composable
private fun SideButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    GlassIconButton(icon, label, size = 42, iconSize = 26, enabled = enabled, strength = 0.8f, onClick = onClick)
}

@Composable
private fun ControlRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
private fun TransportButton(icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(46.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
            contentColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(24.dp))
    }
}

/** An ordinary full-width button for the controls page. */
@Composable
private fun PageButton(title: String, subtitle: String = "", onClick: () -> Unit) {
    Box(Modifier.padding(horizontal = 26.dp, vertical = 2.dp)) { WatchAction(title, subtitle, onClick) }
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