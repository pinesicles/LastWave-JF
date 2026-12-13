package com.lastwave.wear.data

import com.lastwave.core.sync.PlaybackCommand
import com.lastwave.core.sync.WearJellyfinSession
import com.lastwave.core.sync.WearPlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Another Jellyfin device (the desktop app, the phone's other apps, Jellyfin web, ...) that the watch can drive. */
data class WearRemote(
    val id: String,
    val deviceId: String,
    val name: String,
    val client: String,
    val itemId: String?,
    val title: String,
    val artist: String,
    val album: String,
    val cover: String?,
    val positionMs: Long,
    val durationMs: Long,
    val paused: Boolean,
    val volume: Float,
    val shuffle: Boolean,
    val repeatMode: Int,
    val video: Boolean,
    val fetchedAt: Long,
)

/**
 * Jelly Connect on the watch: lists the other devices signed in to the same Jellyfin account and controls one through
 * the server (the same sessions the phone and desktop apps use). Nothing extra is needed on the server.
 * While a device is controlled (or the device list is open) the server is polled every few seconds.
 */
class WearConnect(
    private val client: OkHttpClient,
    private val session: () -> WearJellyfinSession?,
    private val scope: CoroutineScope,
    private val appContext: android.content.Context,
) {
    private val _sessions = MutableStateFlow<List<WearRemote>>(emptyList())
    val sessions: StateFlow<List<WearRemote>> = _sessions.asStateFlow()
    private val _targetId = MutableStateFlow<String?>(null)
    val targetId: StateFlow<String?> = _targetId.asStateFlow()
    private val _target = MutableStateFlow<WearRemote?>(null)
    val target: StateFlow<WearRemote?> = _target.asStateFlow()
    /** What the controlled device is playing, shaped like the watch's own playback state so Now Playing can show it. */
    private val _state = MutableStateFlow<WearPlaybackState?>(null)
    val state: StateFlow<WearPlaybackState?> = _state.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    @Volatile private var watching = 0
    @Volatile private var missing = 0
    private val liked = HashSet<String>()
    private var loop: kotlinx.coroutines.Job? = null

    val available: Boolean get() = session() != null

    /** Call with true when the device list opens and false when it closes. */
    fun watch(on: Boolean) {
        watching = (watching + if (on) 1 else -1).coerceAtLeast(0)
        ensureLoop()
        if (on) scope.launch { refresh() }
    }

    fun control(device: WearRemote) {
        missing = 0
        _targetId.value = device.id
        publish(device)
        ensureLoop()
    }

    fun stop() {
        _targetId.value = null
        _target.value = null
        _state.value = null
    }

    private fun ensureLoop() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            while (isActive) {
                if (_targetId.value != null || watching > 0) refresh()
                else { loop = null; return@launch }
                delay(if (_targetId.value != null) 2_000L else 4_000L)
            }
        }
    }

    suspend fun refresh() {
        val s = session() ?: run { _error.value = "Sign in on your phone first"; return }
        if (!isOnline(appContext)) { _error.value = "No internet. Playback from your phone still works over Bluetooth"; return }
        _loading.value = true
        try {
            val body = withContext(Dispatchers.IO) { get(s, "Sessions", mapOf("controllableByUserId" to s.userId)) }
            val arr = org.json.JSONArray(body)
            val now = System.currentTimeMillis()
            val list = (0 until arr.length()).mapNotNull { parse(s, arr.optJSONObject(it), now) }
                .filter { it.deviceId != s.deviceId }
            _sessions.value = list
            _error.value = null
            val t = _targetId.value
            if (t != null) {
                val cur = list.firstOrNull { it.id == t }
                if (cur != null) { missing = 0; publish(cur) } else if (++missing >= 4) stop()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = "Couldn't reach the server (${e.message ?: e.javaClass.simpleName})"
        } finally {
            _loading.value = false
        }
    }

    private fun parse(s: WearJellyfinSession, o: JSONObject?, now: Long): WearRemote? {
        o ?: return null
        if (!o.optBoolean("SupportsRemoteControl", false)) return null
        val item = o.optJSONObject("NowPlayingItem")
        val ps = o.optJSONObject("PlayState")
        val artists = item?.optJSONArray("Artists")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val video = item != null && (item.optString("MediaType").equals("Video", true) || item.optString("Type") in setOf("Movie", "Episode", "Video"))
        val base = s.serverUrl.trimEnd('/')
        val cover = item?.takeIf { !video }?.let {
            val tag = it.optJSONObject("ImageTags")?.optString("Primary").orEmpty()
            val albumTag = it.optString("AlbumPrimaryImageTag")
            when {
                tag.isNotBlank() -> "$base/Items/${it.optString("Id")}/Images/Primary?maxWidth=240&tag=$tag&api_key=${s.token}"
                albumTag.isNotBlank() && it.optString("AlbumId").isNotBlank() ->
                    "$base/Items/${it.optString("AlbumId")}/Images/Primary?maxWidth=240&tag=$albumTag&api_key=${s.token}"
                else -> null
            }
        }
        val repeat = when (ps?.optString("RepeatMode")) { "RepeatOne" -> 1; "RepeatAll" -> 2; else -> 0 }
        val shuffle = ps?.optString("PlaybackOrder").equals("Shuffle", true) || ps?.optBoolean("ShuffleMode") == true
        return WearRemote(
            id = o.optString("Id"), deviceId = o.optString("DeviceId"),
            name = o.optString("DeviceName").ifBlank { o.optString("Client") }, client = o.optString("Client"),
            itemId = if (video) null else item?.optString("Id")?.ifBlank { null },
            title = if (video) "" else item?.optString("Name").orEmpty(),
            artist = if (video) "" else artists.joinToString(", "),
            album = if (video) "" else item?.optString("Album").orEmpty(),
            cover = cover,
            positionMs = (ps?.optLong("PositionTicks") ?: 0L) / 10_000L,
            durationMs = (item?.optLong("RunTimeTicks") ?: 0L) / 10_000L,
            paused = ps?.optBoolean("IsPaused", false) ?: false,
            volume = ((ps?.optInt("VolumeLevel", 70) ?: 70).coerceIn(0, 100)) / 100f,
            shuffle = shuffle, repeatMode = repeat, video = video, fetchedAt = now,
        )
    }

    private fun publish(r: WearRemote) {
        _target.value = r
        _state.value = WearPlaybackState(
            songId = r.itemId, title = r.title, artist = r.artist, album = r.album, artworkUrl = r.cover,
            isPlaying = r.itemId != null && !r.paused, positionMs = r.positionMs, durationMs = r.durationMs,
            isLiked = r.itemId in liked, shuffleEnabled = r.shuffle, repeatMode = r.repeatMode,
            volumeFraction = r.volume, updatedAtEpochMs = r.fetchedAt,
        )
    }

    // ---- commands ----------------------------------------------------------------------------------------

    fun command(c: PlaybackCommand) {
        val id = _targetId.value ?: return
        val cur = _target.value
        scope.launch {
            when (c.action) {
                PlaybackCommand.Action.PLAY -> post("Sessions/$id/Playing/Unpause")
                PlaybackCommand.Action.PAUSE -> post("Sessions/$id/Playing/Pause")
                PlaybackCommand.Action.TOGGLE_PLAY_PAUSE -> post("Sessions/$id/Playing/PlayPause")
                PlaybackCommand.Action.SKIP_NEXT -> post("Sessions/$id/Playing/NextTrack")
                PlaybackCommand.Action.SKIP_PREVIOUS -> post("Sessions/$id/Playing/PreviousTrack")
                PlaybackCommand.Action.SEEK -> c.positionMs?.let { post("Sessions/$id/Playing/Seek", mapOf("seekPositionTicks" to (it * 10_000L).toString())) }
                PlaybackCommand.Action.ADJUST_VOLUME -> c.volumeDelta?.let { setVolume(id, ((cur?.volume ?: 0.7f) + it).coerceIn(0f, 1f)) }
                PlaybackCommand.Action.SET_VOLUME -> c.volumeFraction?.let { setVolume(id, it.coerceIn(0f, 1f)) }
                PlaybackCommand.Action.TOGGLE_SHUFFLE -> general(id, "SetShuffleQueue", "ShuffleMode" to if (cur?.shuffle == true) "Sorted" else "Shuffle")
                PlaybackCommand.Action.CYCLE_REPEAT -> general(id, "SetRepeatMode",
                    "RepeatMode" to when (cur?.repeatMode) { 0, null -> "RepeatAll"; 2 -> "RepeatOne"; else -> "RepeatNone" })
                PlaybackCommand.Action.TOGGLE_LIKE -> toggleLike(cur)
                else -> Unit
            }
            // Show the change right away, then the real state once the device has caught up.
            optimistic(c)
            delay(600)
            refresh()
        }
    }

    private fun optimistic(c: PlaybackCommand) {
        val r = _target.value ?: return
        val now = System.currentTimeMillis()
        val pos = if (r.paused) r.positionMs else r.positionMs + (now - r.fetchedAt)
        when (c.action) {
            PlaybackCommand.Action.TOGGLE_PLAY_PAUSE -> publish(r.copy(paused = !r.paused, positionMs = pos, fetchedAt = now))
            PlaybackCommand.Action.PLAY -> publish(r.copy(paused = false, positionMs = pos, fetchedAt = now))
            PlaybackCommand.Action.PAUSE -> publish(r.copy(paused = true, positionMs = pos, fetchedAt = now))
            PlaybackCommand.Action.SEEK -> c.positionMs?.let { publish(r.copy(positionMs = it, fetchedAt = now)) }
            PlaybackCommand.Action.ADJUST_VOLUME -> c.volumeDelta?.let { publish(r.copy(volume = (r.volume + it).coerceIn(0f, 1f), positionMs = pos, fetchedAt = now)) }
            PlaybackCommand.Action.TOGGLE_SHUFFLE -> publish(r.copy(shuffle = !r.shuffle, positionMs = pos, fetchedAt = now))
            PlaybackCommand.Action.CYCLE_REPEAT -> publish(r.copy(repeatMode = (r.repeatMode + 2) % 3, positionMs = pos, fetchedAt = now))
            PlaybackCommand.Action.TOGGLE_LIKE -> publish(r.copy(positionMs = pos, fetchedAt = now))
            else -> Unit
        }
    }

    private suspend fun setVolume(id: String, v: Float) = general(id, "SetVolume", "Volume" to (v * 100).toInt().toString())

    private suspend fun general(id: String, name: String, vararg args: Pair<String, String>) {
        val body = JSONObject().put("Name", name).put("Arguments", JSONObject().also { o -> args.forEach { o.put(it.first, it.second) } })
        post("Sessions/$id/Command", json = body.toString())
    }

    private suspend fun toggleLike(r: WearRemote?) {
        val s = session() ?: return
        val item = r?.itemId ?: return
        val add = liked.add(item)
        if (!add) liked.remove(item)
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url("${s.serverUrl.trimEnd('/')}/Users/${s.userId}/FavoriteItems/$item")
                    .header("Authorization", auth(s)).header("User-Agent", "JellyWave Wear")
                    .let { if (add) it.post("".toRequestBody()) else it.delete() }.build()
                client.newCall(req).execute().close()
            }
        }
    }

    private suspend fun post(path: String, query: Map<String, String> = emptyMap(), json: String? = null) {
        val s = session() ?: return
        withContext(Dispatchers.IO) {
            try {
                val url = "${s.serverUrl.trimEnd('/')}/$path".toHttpUrl().newBuilder().also { b -> query.forEach { (k, v) -> b.addQueryParameter(k, v) } }.build()
                val req = Request.Builder().url(url).header("Authorization", auth(s)).header("User-Agent", "JellyWave Wear")
                    .post((json ?: "").toRequestBody("application/json".toMediaType())).build()
                client.newCall(req).execute().use { if (!it.isSuccessful) _error.value = "That device didn't respond" }
            } catch (e: Exception) { _error.value = "That device didn't respond" }
        }
    }

    private fun auth(s: WearJellyfinSession) =
        "MediaBrowser Client=\"LastWave\", Device=\"Android\", DeviceId=\"${s.deviceId}\", Version=\"1.0\", Token=\"${s.token}\""

    private fun get(s: WearJellyfinSession, path: String, query: Map<String, String>): String {
        val url = "${s.serverUrl.trimEnd('/')}/$path".toHttpUrl().newBuilder().also { b -> query.forEach { (k, v) -> b.addQueryParameter(k, v) } }.build()
        val req = Request.Builder().url(url).header("Authorization", auth(s)).header("User-Agent", "JellyWave Wear").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code} from ${s.serverUrl}")
            return r.body?.string().orEmpty()
        }
    }
}
