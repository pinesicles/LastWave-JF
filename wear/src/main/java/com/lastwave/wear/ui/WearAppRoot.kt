package com.lastwave.wear.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.lastwave.core.sync.PlaybackCommand
import com.lastwave.core.sync.WearTrackItem
import com.lastwave.wear.WearApp
import com.lastwave.wear.ui.screens.*
import kotlinx.coroutines.launch

@Composable
fun WearAppRoot(app: WearApp) {
    val scope = rememberCoroutineScope()
    val nav = rememberSwipeDismissableNavController()
    val phoneOrWatchState by app.repository.activePlaybackState.collectAsStateWithLifecycle()
    val remoteState by app.connect.state.collectAsStateWithLifecycle()
    val remoteTarget by app.connect.target.collectAsStateWithLifecycle()
    val devices by app.connect.sessions.collectAsStateWithLifecycle()
    val devicesLoading by app.connect.loading.collectAsStateWithLifecycle()
    val devicesError by app.connect.error.collectAsStateWithLifecycle()
    // While another Jellyfin device is being controlled, Now Playing, lyrics and the controls all follow it.
    val controlling = remoteTarget != null
    val state = remoteState ?: phoneOrWatchState
    val connected by app.repository.isPhoneConnected.collectAsStateWithLifecycle()
    val outputOnWatch by app.repository.isOutputOnWatch.collectAsStateWithLifecycle()
    val queue by app.repository.activeQueue.collectAsStateWithLifecycle()
    val playlists by app.repository.syncedPlaylists.collectAsStateWithLifecycle()
    val tracks by app.repository.playlistTracks.collectAsStateWithLifecycle()
    val totals by app.repository.playlistTotalCounts.collectAsStateWithLifecycle()
    val lyrics by app.repository.lyricsCache.collectAsStateWithLifecycle()
    val syncError by app.repository.syncError.collectAsStateWithLifecycle()
    val isSyncingPlaylists by app.repository.isSyncingPlaylists.collectAsStateWithLifecycle()
    val loadingPlaylistIds by app.repository.loadingPlaylistIds.collectAsStateWithLifecycle()
    val playbackError by app.repository.playbackError.collectAsStateWithLifecycle()

    LaunchedEffect(playlists, connected) {
        if (connected && playlists.isNotEmpty()) {
            app.syncClient.prefetchPlaylistTracksIfNeeded()
        }
    }

    // Lyrics: ask the phone first (when it is the one playing), and fall back to the web (LRCLIB) when it can't help,
    // is out of reach, or the watch is playing by itself.
    val lyricsTried = androidx.compose.runtime.remember { mutableSetOf<String>() }
    fun requestLyrics(position: Long) {
        val songId = state.songId ?: return
        // Lyrics seen before are kept on the watch, so they show with no phone and no internet.
        app.repository.storedLyrics(songId)?.let { if (app.repository.lyricsCache.value[songId] == null) app.repository.updateLyrics(it) }
        scope.launch {
            val askPhone = connected && !outputOnWatch && !controlling
            if (askPhone) {
                app.syncClient.requestLyrics(songId, state.title, state.artist, state.album.ifBlank { null },
                    (state.durationMs / 1000).toInt().takeIf { it > 0 }, position)
            }
            val cached = app.repository.lyricsCache.value[songId]
            val useful = cached != null && (cached.lines.isNotEmpty() || !cached.plainLyrics.isNullOrBlank() || cached.isInstrumental)
            if (useful || !lyricsTried.add(songId)) return@launch
            if (askPhone) kotlinx.coroutines.delay(3500)
            if (!com.lastwave.wear.data.isOnline(app)) return@launch
            val now = app.repository.lyricsCache.value[songId]
            if (now != null && (now.lines.isNotEmpty() || !now.plainLyrics.isNullOrBlank() || now.isInstrumental)) return@launch
            app.webLyrics.fetch(songId, state.title, state.artist, state.album.ifBlank { null },
                (state.durationMs / 1000).toInt().takeIf { it > 0 })?.let { app.repository.updateLyrics(it) }
        }
    }

    fun command(value: PlaybackCommand) {
        if (controlling) { app.connect.command(value); return }
        if (!outputOnWatch) {
            app.repository.optimistic(value.action, value.positionMs)
            scope.launch { app.syncClient.sendCommand(value) }
            return
        }
        val controller = app.playbackController
        when (value.action) {
            PlaybackCommand.Action.PLAY -> controller.play()
            PlaybackCommand.Action.PAUSE -> controller.pause()
            PlaybackCommand.Action.TOGGLE_PLAY_PAUSE -> controller.togglePlayPause()
            PlaybackCommand.Action.SKIP_NEXT -> controller.skipNext()
            PlaybackCommand.Action.SKIP_PREVIOUS -> controller.skipPrevious()
            PlaybackCommand.Action.SEEK -> value.positionMs?.let(controller::seekTo)
            PlaybackCommand.Action.ADJUST_VOLUME -> value.volumeDelta?.let(controller::adjustVolume)
            PlaybackCommand.Action.SET_VOLUME -> value.volumeFraction?.let(controller::setVolume)
            PlaybackCommand.Action.TOGGLE_SHUFFLE -> controller.toggleShuffle()
            PlaybackCommand.Action.CYCLE_REPEAT -> controller.cycleRepeat()
            PlaybackCommand.Action.PLAY_QUEUE_INDEX -> value.trackIndex?.let(controller::skipToQueueIndex)
            PlaybackCommand.Action.PLAY_PLAYLIST, PlaybackCommand.Action.PLAY_TRACK -> {
                val playlistId = value.playlistId ?: return
                val playlistTracks = tracks[playlistId].orEmpty()
                val index = value.trackIndex ?: 0
                val target = playlistTracks.getOrNull(index) ?: return
                if (value.songId != null && value.songId != target.id) return
                controller.playTracks(playlistTracks, index)
            }
            PlaybackCommand.Action.TOGGLE_LIKE -> if (connected) scope.launch { app.syncClient.sendCommand(value) }
        }
    }

    fun adjustVolume(delta: Float) = command(
        PlaybackCommand(PlaybackCommand.Action.ADJUST_VOLUME, volumeDelta = delta, songId = state.songId),
    )

    fun toggleOutput() {
        if (outputOnWatch) {
            app.playbackController.pause()
            app.repository.setOutputOnWatch(false)
            scope.launch { app.syncClient.requestFullState() }
            return
        }
        val localTracks = queue.tracks
        val currentSongId = state.songId
        if (localTracks.isNotEmpty()) {
            app.playbackController.playTracks(localTracks, queue.currentIndex.coerceAtLeast(0), state.positionMs)
        } else if (currentSongId != null) {
            app.playbackController.playTracks(
                listOf(WearTrackItem(currentSongId, state.title, state.artist, state.album, state.artworkUrl, state.durationMs)),
                positionMs = state.positionMs,
            )
        } else {
            app.repository.setOutputOnWatch(true)
        }
    }

    val retry: () -> Unit = { scope.launch { app.syncClient.setVisible(true) } }
    val nowPlaying: () -> Unit = { nav.navigate("playing") { launchSingleTop = true } }

    AppScaffold {
        SwipeDismissableNavHost(navController = nav, startDestination = "home") {
            composable("home") {
                HomeScreen(connected, outputOnWatch, onRetry = retry, onNowPlaying = nowPlaying,
                    onToggleOutput = ::toggleOutput, onPlaylists = { nav.navigate("playlists") }, onDevices = { nav.navigate("devices") },
                    onQueue = { nav.navigate("queue") })
            }
            composable("playing") {
                NowPlayingScreen(state, connected || controlling, outputOnWatch && !controlling, onToggleOutput = ::toggleOutput, onRetry = retry,
                    onAction = { action -> command(PlaybackCommand(action, songId = state.songId)) },
                    onSeekTo = { position -> command(PlaybackCommand(PlaybackCommand.Action.SEEK, positionMs = position, songId = state.songId)) },
                    onAdjustVolume = ::adjustVolume,
                    onLyrics = { nav.navigate("lyrics") }, onQueue = { nav.navigate("queue") },
                    lyrics = lyrics[state.songId.orEmpty()], onRequestLyrics = ::requestLyrics,
                    playbackError = if (outputOnWatch && !controlling) playbackError else null,
                    remoteName = remoteTarget?.name, onDevices = { nav.navigate("devices") },
                    onStopControl = { app.connect.stop() })
            }
            composable("devices") {
                DevicesScreen(app.connect, devices, remoteTarget?.id, devicesLoading, devicesError,
                    hasSession = app.repository.jellyfinSession != null,
                    onControl = { d -> app.connect.control(d); nowPlaying() }, onStop = { app.connect.stop() })
            }
            composable("playlists") {
                BrowseScreen(playlists, connected, retry, onOpenPlaylist = { playlist ->
                    if (playlist.isRadio) {
                        // Radio and DJ are made by the phone on the fly: start them there and follow along.
                        app.repository.setOutputOnWatch(false)
                        scope.launch {
                            app.syncClient.sendCommand(PlaybackCommand(PlaybackCommand.Action.PLAY_PLAYLIST, playlistId = playlist.id, trackIndex = 0))
                        }
                        nowPlaying()
                    } else {
                        nav.navigate("playlist/${Uri.encode(playlist.id)}")
                    }
                }, standalone = outputOnWatch, isSyncing = isSyncingPlaylists, syncError = syncError,
                    onRefresh = { scope.launch { app.syncClient.requestPlaylists() } })
            }
            composable("playlist/{id}") { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                val playlist = playlists.firstOrNull { it.id == id }
                val items = tracks[id]
                PlaylistDetailScreen(
                    playlistTitle = playlist?.title ?: "Playlist", tracks = items,
                    onLoadTracks = { if (connected) scope.launch { app.syncClient.requestPlaylistTracks(id) } },
                    onPlayAll = {
                        command(PlaybackCommand(PlaybackCommand.Action.PLAY_PLAYLIST, playlistId = id, trackIndex = 0))
                        nowPlaying()
                    },
                    onPlayTrackAt = { index, track ->
                        command(PlaybackCommand(PlaybackCommand.Action.PLAY_TRACK, playlistId = id,
                            trackIndex = index, songId = track.id))
                        nowPlaying()
                    },
                    hasMore = (items?.size ?: 0) < (totals[id] ?: 0),
                    onLoadMore = { if (connected) scope.launch { app.syncClient.requestPlaylistTracks(id, items?.size ?: 0) } },
                    connected = connected,
                    onRetry = retry,
                    contentVersion = playlist?.contentVersion ?: 0,
                    standalone = outputOnWatch,
                    isLoading = id in loadingPlaylistIds,
                    syncError = syncError,
                )
            }
            composable("queue") {
                QueueScreen(queue, connected, retry, onSelectIndex = { index ->
                    command(PlaybackCommand(PlaybackCommand.Action.PLAY_QUEUE_INDEX,
                        trackIndex = queue.startIndex + index, songId = queue.tracks[index].id))
                    nowPlaying()
                }, standalone = outputOnWatch)
            }
            composable("lyrics") {
                val songId = state.songId.orEmpty()
                LyricsScreen(state, lyrics[songId], connected || controlling, onRetry = retry,
                    onRequestLyrics = ::requestLyrics,
                    onSeekTo = { position -> command(PlaybackCommand(PlaybackCommand.Action.SEEK,
                        positionMs = position, songId = state.songId)) },
                    outputOnWatch = outputOnWatch && !controlling,
                )
            }
        }
    }
}