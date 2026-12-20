package com.lastwave.app.data.dj

import android.content.Context
import com.lastwave.app.data.taste.TasteEngine
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.MusicPlayerState
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class DjUi(
    val active: Boolean = false,
    val request: String = "",
    val planning: Boolean = false,
    val nowPick: DjPick? = null,
    /** 1 = thumbs up on the current pick, -1 = down, 0 = none yet. */
    val thumb: Int = 0,
    val voiceOn: Boolean = true,
    /** "dj" (starts as Pick for me, can be pushed in a direction) or "radio" (one chosen genre, era, mood or artist). */
    val mode: String = "dj",
    val message: String? = null,
    /** A line about the current set, written by the phone model a moment after the set starts. */
    val blurb: String? = null,
)

/**
 * Runs a DJ session on top of the normal player: plans a set, queues it, keeps the queue topped up, speaks the
 * lines, and turns skips, thumbs and category skips into what the taste engine learns.
 */
@Singleton
class DjController @Inject constructor(
    @ApplicationContext private val context: Context,
    val engine: DjEngine,
    private val taste: TasteEngine,
    val voices: DjVoiceManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("jw_dj", Context.MODE_PRIVATE)
    private val _ui = MutableStateFlow(DjUi(voiceOn = prefs.getBoolean("voice", true)))
    val ui: StateFlow<DjUi> = _ui.asStateFlow()

    private val voice: DjVoice get() = voices.current()
    private val picks = ConcurrentHashMap<String, DjPick>()
    private val avoid = HashSet<String>()
    private val quickSkips = HashMap<String, Int>()
    private var base: DjRequest = DjRequest.Auto
    private var radio = false
    /** DJ only: the direction the listener pushed it in, applied to the next [leanBatches] batches. */
    private var lean: DjRequest? = null
    private var leanBatches = 0
    private var watchJob: Job? = null
    private var progressJob: Job? = null
    /** Tracks whose line already played early (over the end of the previous song). */
    private val spokenEarly = HashSet<String>()
    private var speakJob: Job? = null
    private var lastKey: String? = null
    private var lastStart = 0L
    @Volatile private var planning = false
    /** Songs since the DJ last spoke, and how many to let pass before the next line (2 or 3, so it keeps coming back). */
    private var sinceLine = 0
    private var gap = 2
    /** One-off remark (a mood move, a switch-up) the next batch's first line carries. */
    private var pendingNote: String? = null
    private var batchNo = 0
    private var lastBatchGenres: List<String> = emptyList()

    /**
     * Gives the picks of a fresh batch their lines: the ones the engine already wrote (intro, fresh finds, memories) stay,
     * and every 2nd or 3rd quiet pick gets patter linking what just played to what's on and next. [before] is what came before the batch.
     */
    private fun decorate(batch: List<DjPick>, before: com.lastwave.app.playback.PlayableTrack?): List<DjPick> {
        val rewrites = ArrayList<suspend () -> Pair<String, String?>>()
        var prevTag = before?.let { picks[keyOf(it)]?.tag }
        var prev = before
        return batch.mapIndexed { i, p ->
            val next = batch.getOrNull(i + 1)?.track
            val note = if (i == 0) pendingNote else null
            var line = p.line
            if (line != null) {
                sinceLine = 0
                if (note != null) { line = note.trim() + " " + line; pendingNote = null }
            } else if (radio) {
                // Radio: a host who talks every song or two about what just played and what's coming up.
                sinceLine++
                if (note != null || sinceLine >= gap) {
                    val station = when (val r = base) {
                        is DjRequest.Genre -> "${r.name} radio"
                        is DjRequest.Mood -> "${r.name} radio"
                        is DjRequest.Era -> "${r.label} radio"
                        else -> null
                    }
                    line = DjScript.radio(station, p.track, prev, next, note)
                    if (note != null) pendingNote = null
                    else { val pt = prev; rewrites += { keyOf(p.track) to DjWriter.radio(context, station, p.track, pt, next) } }
                    sinceLine = 0; gap = (1..2).random()
                }
            } else {
                // DJ: only speaks when the category changes, to say what's coming up.
                val changed = prevTag != null && p.tag != prevTag
                if (note != null || changed) {
                    line = DjScript.swap(p.tag, p.why, p.track, note)
                    if (note != null) pendingNote = null
                    else rewrites += { keyOf(p.track) to DjWriter.swap(context, DjScript.swapTopic(p.tag, p.why), p.track) }
                }
            }
            prev = p.track; prevTag = p.tag
            if (line === p.line) p else p.copy(line = line)
        }.also { out ->
            // The templates above are ready at once; the phone model's wording replaces one only if it arrives before the song starts.
            if (rewrites.isNotEmpty()) rewriteJobs += scope.launch {
                for (r in rewrites) {
                    val (key, text) = runCatching { r() }.getOrNull() ?: continue
                    val pick = picks[key] ?: continue
                    if (text != null && key != lastKey && key !in spokenEarly && pick.line != null) picks[key] = pick.copy(line = text)
                }
            }
        }
    }

    private val rewriteJobs = java.util.concurrent.CopyOnWriteArrayList<Job>()
    private fun cancelRewrites() { rewriteJobs.forEach { it.cancel() }; rewriteJobs.clear() }

    private var duckGen = 0
    private var lastOnline = true
    private var curVol = -1f

    private suspend fun ramp(player: MusicPlayer, to: Float, ms: Long) {
        val from = if (curVol < 0f) to else curVol
        val steps = (ms / 40).toInt().coerceAtLeast(1)
        for (i in 1..steps) {
            val t = i / steps.toFloat()
            val e = t * t * (3 - 2 * t) // smoothstep
            curVol = from + (to - from) * e
            player.setSpeechVolume(curVol)
            kotlinx.coroutines.delay(40)
        }
    }

    /** The sleep timer is about to stop the music: stay quiet rather than talk over the fade. */
    private fun closingForSleep(player: MusicPlayer) = player.state.value.sleepTimerRemainingMs?.let { it < 90_000L } == true

    /** Reads an answer out loud (voice control's read-out mode): the music eases down while it talks, unless it is paused. */
    suspend fun readOut(player: MusicPlayer, text: String) = say(player, text, duck = player.state.value.isPlaying)

    /** Speaks [line], easing the music down first and back up afterwards (unless the music is paused for it). */
    private suspend fun say(player: MusicPlayer, line: String, duck: Boolean) {
        if (closingForSleep(player)) return
        if (!duck) { runCatching { voice.speak(line) }; return }
        val full = player.state.value.appVolume
        if (curVol < 0f) curVol = full
        val gen = ++duckGen
        try {
            ramp(player, full * 0.22f, 700)
            runCatching { voice.speak(line) }
        } finally {
            if (gen == duckGen) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                ramp(player, full, 1800)
                curVol = -1f
            }
        }
    }

    /** Drops the music to the DJ level right away (no ramp), so a song that starts under a line never starts loud. */
    private fun duckNow(player: MusicPlayer) {
        if (closingForSleep(player)) return
        val full = player.state.value.appVolume
        curVol = full * 0.22f
        player.setSpeechVolume(curVol)
    }

    private fun pick3(vararg o: String) = o.random()

    private val preDucked = HashSet<String>()

    private fun keyOf(t: com.lastwave.app.playback.PlayableTrack) = t.internalTrackId ?: (TasteEngine.norm(t.artist) + "|" + TasteEngine.norm(t.title))

    /** Starts (or restarts) the DJ with [request]. The first song begins as soon as the set is ready. */
    fun start(player: MusicPlayer, request: DjRequest, asRadio: Boolean = false) {
        // A request while the DJ is on just pushes it in that direction; it doesn't restart.
        if (!asRadio && _ui.value.active && !radio) { nudge(player, request); return }
        watchJob?.cancel(); progressJob?.cancel(); spokenEarly.clear(); preDucked.clear(); speakJob?.cancel(); voice.stop(); cancelRewrites()
        this.radio = asRadio
        base = if (asRadio) request else DjRequest.Auto
        lean = if (!asRadio && request !is DjRequest.Auto) request else null
        leanBatches = if (lean != null) 2 else 0
        avoid.clear(); quickSkips.clear(); picks.clear(); lastKey = null
        sinceLine = 0; gap = if (asRadio) 1 else 2; pendingNote = null; batchNo = 0; lastBatchGenres = emptyList()
        com.lastwave.app.data.taste.PlaySource.dj = true; DjDrift.reset()
        _ui.update { it.copy(active = true, request = labelNow(), mode = if (asRadio) "radio" else "dj", planning = true, nowPick = null, thumb = 0, message = null, blurb = null) }
        planning = true
        scope.launch(kotlinx.coroutines.Dispatchers.Default) { runCatching { engine.analyzeEnergy() } }
        scope.launch {
            val set = runCatching { if (lean != null) blend(lean!!, emptyList(), intro = true) else engine.plan(base, emptyList(), avoid) }.getOrNull()
            planning = false
            if (set == null || set.picks.isEmpty()) {
                _ui.update { it.copy(active = false, planning = false, message = "I couldn't find anything to play. Your server may be unreachable and nothing suitable is downloaded yet.") }
                return@launch
            }
            val firstBatch = decorate(set.picks, null)
            firstBatch.forEach { picks[keyOf(it.track)] = it }
            lastBatchGenres = firstBatch.map { it.tag }.filter { it.startsWith("genre:") }
            // Have the opening line ready (a natural voice takes a moment to prepare it) before the music starts.
            firstBatch.firstOrNull()?.line?.let { line ->
                if (_ui.value.voiceOn) kotlinx.coroutines.withTimeoutOrNull(25_000L) { runCatching { voice.prepare(line) } }
            }
            player.playQueue(firstBatch.map { it.track }, 0, sourceLabel = "DJ")
            _ui.update { it.copy(planning = false) }
            watch(player)
            // Written after the music has started, so it never delays the set; it shows in the DJ sheet when it arrives.
            scope.launch {
                val facts = "Set: ${set.theme}\nSongs: " + firstBatch.take(5).joinToString("; ") { "${it.track.title} by ${it.track.artist}" }
                val text = runCatching { com.lastwave.app.data.behind.LyricMeaning.get(context).blurb(if (asRadio) "a radio station" else "a DJ set", facts) }.getOrNull()
                if (text != null && _ui.value.active) _ui.update { it.copy(blurb = text) }
            }
        }
    }

    /** Stops the DJ; whatever is playing carries on as a normal queue. */
    fun stop() {
        watchJob?.cancel(); progressJob?.cancel(); spokenEarly.clear(); preDucked.clear(); speakJob?.cancel(); voice.stop(); cancelRewrites()
        com.lastwave.app.data.taste.PlaySource.dj = false
        _ui.update { it.copy(active = false, planning = false, nowPick = null, thumb = 0) }
    }

    fun setVoice(on: Boolean) {
        prefs.edit().putBoolean("voice", on).apply()
        if (!on) { speakJob?.cancel(); voice.stop() }
        _ui.update { it.copy(voiceOn = on) }
    }

    fun dismissMessage() = _ui.update { it.copy(message = null) }

    /** Thumbs on the DJ's suggestion, separate from hearting or skipping the song itself. */
    fun thumb(up: Boolean) {
        val p = _ui.value.nowPick ?: return
        taste.feedback(if (up) "up" else "down", p.entities)
        (base as? DjRequest.Mood)?.let { engine.learnMood(it.name, p.genres, if (up) 0.5f else -1f, p.track) }
        if (!up) avoid += p.tag
        _ui.update { it.copy(thumb = if (up) 1 else -1, message = if (up) null else "Noted. I'll ease off ${p.why}.") }
    }

    /** A spoken or typed ask with no mode: pushes a running DJ; otherwise a genre, mood or decade starts a radio, and a song or artist starts the DJ leaning that way. */
    fun ask(player: MusicPlayer, request: DjRequest) {
        val specific = request is DjRequest.Song || request is DjRequest.Artist
        start(player, request, asRadio = !specific && !(_ui.value.active && !radio))
    }

    /** What the bar shows: "Pick for me", plus the direction it has been pushed in. */
    private fun labelNow(): String = if (radio) base.label else lean?.let { "Pick for me, leaning ${it.label}" } ?: "Pick for me"

    /** A DJ batch pushed toward [dir]: mostly that, with the usual picks mixed in. */
    private suspend fun blend(dir: DjRequest, queue: List<com.lastwave.app.playback.PlayableTrack>, intro: Boolean): DjSet? {
        val leanFirst = dir is DjRequest.Song || dir is DjRequest.Artist
        val a = engine.plan(dir, queue, avoid, size = 4, intro = intro && leanFirst)
        val b = engine.plan(DjRequest.Auto, queue + a.picks.map { it.track }, avoid, size = 2, intro = intro && !leanFirst)
        if (a.picks.isEmpty() && b.picks.isEmpty()) return null
        val order = if (leanFirst) "aabaab" else "baabaa"
        val ai = a.picks.iterator(); val bi = b.picks.iterator()
        val out = ArrayList<DjPick>()
        for (c in order) { val it = if (c == 'a') ai else bi; if (it.hasNext()) out += it.next() }
        while (ai.hasNext()) out += ai.next()
        while (bi.hasNext()) out += bi.next()
        return DjSet(a.theme, out)
    }

    /** DJ: push it in a direction (a genre, mood, era, artist, song...). The queue ahead is replaced; after a couple of batches it eases back to Pick for me. */
    fun nudge(player: MusicPlayer, request: DjRequest) {
        if (request is DjRequest.Auto) {
            lean = null; leanBatches = 0
            _ui.update { it.copy(request = labelNow(), message = "Back to picking for you.") }
            return
        }
        lean = request; leanBatches = 2
        if (planning) { _ui.update { it.copy(request = labelNow()) }; return }
        planning = true
        _ui.update { it.copy(request = labelNow(), message = "Leaning toward ${request.label}.") }
        scope.launch {
            try {
                val st = player.state.value
                var removed = 0
                for (i in st.queue.indices.reversed()) {
                    if (i <= st.currentIndex) break
                    if (picks[keyOf(st.queue[i])] != null) { player.removeQueueItem(i); removed++ }
                }
                val kept = st.queue.take(st.currentIndex + 1) + st.queue.drop(st.currentIndex + 1).filter { picks[keyOf(it)] == null }
                val set = runCatching { blend(request, kept, intro = false) }.getOrNull()
                if (set == null) { lean = null; leanBatches = 0; _ui.update { it.copy(request = labelNow(), message = "I couldn't find anything for ${request.label}.") }; return@launch }
                pendingNote = pick3("Okay, leaning into ${request.label}.", "Sure, a bit more ${request.label}.", "Got it, let's go toward ${request.label}.")
                leanBatches = 1 // this batch is the first of the two
                val batch = decorate(set.picks, st.current)
                batch.forEach { picks[keyOf(it.track)] = it; player.addToQueue(it.track) }
            } finally {
                planning = false
            }
        }
    }

    /** The kind of category a pick belongs to: mood, genre, new, memory, artist, era or favourites. */
    private fun kindOf(tag: String) = when {
        tag.startsWith("mood:") -> "mood"
        tag.startsWith("genre:") -> "genre"
        tag == "explore" -> "new"
        tag == "memory" -> "memory"
        tag.startsWith("artist:") || tag == "seed" || tag == "similar" -> "artist"
        tag.startsWith("era:") -> "era"
        else -> "favourites"
    }

    /** What to move to when a category is skipped: a different kind (mood, genre, new, memory, favourites), in random order. */
    private suspend fun otherCategories(skipKind: String): List<DjRequest> {
        val current = (base as? DjRequest.Mood)?.name
        val moods = engine.moodNames.filter { it != current }.shuffled().take(2).map { DjRequest.Mood(it) }
        val genres = genreChips().filter { "genre:$it" !in avoid }.shuffled().take(2).map { DjRequest.Genre(it) }
        val all = buildList<Pair<String, DjRequest>> {
            moods.forEach { add("mood" to it) }
            genres.forEach { add("genre" to it) }
            add("new" to DjRequest.Discover)
            add("memory" to DjRequest.BackInTime)
            add("favourites" to DjRequest.Tops)
        }
        // Different kinds first, shuffled; the same kind last as a fallback.
        return all.filter { it.first != skipKind }.shuffled().map { it.second } + all.filter { it.first == skipKind }.map { it.second }
    }

    /**
     * "Not this kind of thing right now": drops everything of this category that's still lined up, remembers the skip, and
     * moves on to a different kind of category (a mood, a genre, something new, a memory...), starting it straight away.
     */
    fun skipCategory(player: MusicPlayer) {
        val p = _ui.value.nowPick
        if (p == null || radio) { player.next(); return }
        if (p.tag != "explore") taste.feedback("cat", p.entities)
        avoid += p.tag
        val skipKind = kindOf(p.tag)
        val st = player.state.value
        // Everything of this category (or kind, for the DJ's own picks) still lined up goes.
        var removed = 0
        for (i in st.queue.indices.reversed()) {
            if (i <= st.currentIndex) break
            val q = picks[keyOf(st.queue[i])] ?: continue
            if (q.tag == p.tag) { player.removeQueueItem(i); removed++ }
        }
        val remaining = st.queue.size - removed
        _ui.update { it.copy(message = "Okay, no more ${p.why} for now.") }
        if (planning) { player.next(); return }
        planning = true
        scope.launch {
            try {
                var chosen: DjRequest? = null
                var set: DjSet? = null
                for (req in otherCategories(skipKind)) {
                    val s = runCatching { engine.plan(req, st.queue, avoid, intro = false) }.getOrNull()
                    if (s != null && s.picks.size >= 2) { chosen = req; set = s; break }
                }
                if (chosen == null || set == null) { player.next(); return@launch }
                lean = chosen; leanBatches = 2
                pendingNote = pick3("Let's try something different.", "Okay, switching it up.", "Moving on to something else.")
                val batch = decorate(set.picks, null)
                batch.forEach { picks[keyOf(it.track)] = it; player.addToQueue(it.track) }
                lastBatchGenres = batch.map { it.tag }.filter { it.startsWith("genre:") }.ifEmpty { lastBatchGenres }
                _ui.update { it.copy(request = labelNow(), message = "Okay, no more ${p.why}. Trying ${chosen.label}.") }
                // The new songs go in at the end of the queue; jump to the first of them once they are there.
                val target = remaining
                var tries = 0
                while (player.state.value.queue.size <= target && tries++ < 40) kotlinx.coroutines.delay(50)
                if (player.state.value.queue.size > target) player.seekToQueueItem(target)
            } finally {
                planning = false
            }
        }
    }

    /** Suggestion chips for the request bar: what you like around now, else any genre. */
    suspend fun genreChips(): List<String> {
        val now = runCatching { taste.topGenresNow(6) }.getOrDefault(emptyList())
        return now.ifEmpty { runCatching { taste.genreNames().take(8) }.getOrDefault(emptyList()) }
    }

    private fun watch(player: MusicPlayer) {
        watchJob?.cancel()
        watchJob = scope.launch {
            // While the music is lowered for the DJ, keep re-applying that level: a new song (or a blend) resets the player to
            // full volume, which made it start loud, drop when the fade-up began, then climb back.
            launch {
                while (true) {
                    kotlinx.coroutines.delay(30)
                    val v = curVol
                    if (v >= 0f) player.setSpeechVolume(v)
                }
            }
            player.stateWithoutProgress.collect { st -> onState(player, st) }
        }
        progressJob?.cancel()
        progressJob = scope.launch {
            // "Over the end" mode: start the next song's line while the current one is finishing.
            player.progressState.collect { pr ->
                // "Over the start" mode: the last moment of a song already lowers the music, so the next one begins quietly under the voice.
                if (voices.talk.value == "start" && _ui.value.voiceOn && pr.durationMs > 0L) {
                    val s0 = player.state.value
                    val nk = s0.queue.getOrNull(s0.currentIndex + 1)?.let { keyOf(it) }
                    if (nk != null && picks[nk]?.line != null && nk !in preDucked && pr.durationMs - pr.positionMs in 0L..500L) {
                        preDucked += nk; duckNow(player)
                    }
                }
                if (voices.talk.value != "overlap" || !_ui.value.voiceOn || pr.durationMs < 45_000L) return@collect
                val st = player.state.value
                val next = st.queue.getOrNull(st.currentIndex + 1) ?: return@collect
                val key = keyOf(next)
                val line = picks[key]?.line ?: return@collect
                if (key in spokenEarly) return@collect
                val lead = (line.length * 65L * 0.6).toLong().coerceIn(2_000L, 9_000L)
                if (pr.durationMs - pr.positionMs in 1_000L..lead) {
                    spokenEarly += key
                    speakJob?.cancel(); voice.stop()
                    speakJob = scope.launch { say(player, line, duck = true) }
                }
            }
        }
    }

    private fun onState(player: MusicPlayer, st: MusicPlayerState) {
        val cur = st.current ?: return
        val key = keyOf(cur)
        if (key != lastKey) {
            val prev = lastKey?.let { picks[it] }
            val now = System.currentTimeMillis()
            if (prev != null && lastStart > 0L && !player.wasErrorSkipped(lastKey)) {
                DjDrift.played(); if (now - lastStart < 20_000L && prev.tag != "explore") DjDrift.skipped()
                if (now - lastStart < 20_000L && prev.tag != "explore") {
                    (base as? DjRequest.Mood)?.let { engine.learnMood(it.name, prev.genres, -0.4f, prev.track) }
                    val n = (quickSkips[prev.tag] ?: 0) + 1
                    quickSkips[prev.tag] = n
                    if (n >= 2 && prev.tag !in avoid) {
                        // Two quick skips in a row from the same category: not the moment for it.
                        taste.feedback("cat", prev.entities)
                        avoid += prev.tag
                        pendingNote = "Since you've been skipping, let's try something different."
                        _ui.update { it.copy(message = "You've skipped ${prev.why} twice, so I'll ease off.") }
                    }
                } else quickSkips[prev.tag] = 0
            }
            lastKey = key; lastStart = now
            val pick = picks[key]
            _ui.update { it.copy(nowPick = pick, thumb = 0) }
            val line = pick?.line
            if (line != null && _ui.value.voiceOn && !spokenEarly.remove(key)) {
                speakJob?.cancel(); voice.stop()
                val between = voices.talk.value == "between"
                if (!between) duckNow(player) // quiet from the first instant; say() then holds it there and brings it back after
                speakJob = scope.launch {
                    if (between && player.state.value.isPlaying) player.pause()
                    else if (between) { /* already paused: leave it */ }
                    say(player, line, duck = !between)
                    if (between) player.resume()
                }
            }
        }
        if (curVol >= 0f && speakJob?.isActive != true) {
            // The music was lowered for a line that never played (voice off, or no line): bring it back.
            scope.launch { ramp(player, player.state.value.appVolume, 500); curVol = -1f }
        }
        if (_ui.value.voiceOn) {
            for (i in (st.currentIndex + 1)..(st.currentIndex + 2)) {
                val line = st.queue.getOrNull(i)?.let { picks[keyOf(it)]?.line } ?: continue
                scope.launch { runCatching { voice.prepare(line) } }
            }
        }
        // Connection lost mid-set: swap what's lined up for downloaded copies (and drop what can't be played offline),
        // so the music carries on with no gap; the top-up below then fills the rest from your downloads.
        val onlineNow = engine.hasConnection()
        if (!onlineNow && lastOnline) {
            for (i in st.queue.indices.reversed()) {
                if (i <= st.currentIndex) break
                val t = st.queue[i]
                if (picks[keyOf(t)] == null || t.playbackUrl?.startsWith("file://") == true) continue // only the DJ's own streamed picks
                val local = engine.localCopy(t)
                player.removeQueueItem(i)
                if (local !== t) player.addToQueue(local)
            }
        }
        lastOnline = onlineNow
        val left = st.queue.size - st.currentIndex - 1
        if (left <= 2 && !planning) {
            planning = true
            scope.launch {
                val req = driftedContinuation()
                batchNo++
                val leanNow = if (!radio) lean else null
                // Every other top-up of a "pick for me" set steps away from the genres just played, and says so.
                val pivot = leanNow == null && base == DjRequest.Auto && batchNo % 2 == 0 && lastBatchGenres.isNotEmpty() && pendingNote == null
                var next = runCatching {
                    if (leanNow != null) blend(leanNow, st.queue, intro = false)
                    else engine.plan(req, st.queue, if (pivot) avoid + lastBatchGenres else avoid, intro = false)
                }.getOrNull()
                if (leanNow != null) {
                    leanBatches--
                    if (leanBatches <= 0) { lean = null; pendingNote = pendingNote ?: "Easing back to your usual mix."; _ui.update { it.copy(request = labelNow()) } }
                }
                if (pivot && next != null && next.picks.size >= 3) pendingNote = pick3("Let's switch things up.", "Time to change it up a little.", "Let's go somewhere different.")
                else if (pivot) next = runCatching { engine.plan(req, st.queue, avoid, intro = false) }.getOrNull()
                if (next != null) {
                    val batch = decorate(next.picks, st.queue.lastOrNull())
                    batch.forEach { picks[keyOf(it.track)] = it; player.addToQueue(it.track) }
                    lastBatchGenres = batch.map { it.tag }.filter { it.startsWith("genre:") }.ifEmpty { lastBatchGenres }
                    if (next.picks.isEmpty() && avoid.isNotEmpty()) avoid.clear()
                }
                planning = false
            }
        }
    }

    /** The continuation, after letting a mood session drift into a neighbouring mood now and then. */
    private fun driftedContinuation(): DjRequest {
        DjDrift.maybe(context, base)?.let { to ->
            val from = base
            base = to
            pendingNote = "Let's drift from ${from.label} into ${to.label}."
            _ui.update { it.copy(request = to.label, message = "Moving from ${from.label} to ${to.label}. Thumbs down or skip if you'd rather stay.") }
        }
        return continuation(base)
    }

    /** What to keep playing once the first set is used up. */
    private fun continuation(r: DjRequest): DjRequest = when (r) {
        is DjRequest.Song, DjRequest.Tops -> DjRequest.Auto
        else -> r
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry { fun dj(): DjController }

    companion object {
        fun get(context: Context): DjController =
            EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java).dj()
    }
}
