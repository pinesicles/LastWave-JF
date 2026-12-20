package com.lastwave.app.data.behind

import android.content.Context
import com.lastwave.app.data.taste.PlayStats
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.lastwave.app.data.lyrics.LyricsRepository
import com.lastwave.app.data.lyrics.LyricsResult
import com.lastwave.app.playback.PlayableTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "What the lyrics mean", written on the phone by a small downloaded model (off until switched on in Settings > Lyrics).
 * It reads the lyrics, plus what Genius and others wrote about the song when that was fetched, so it still works offline.
 * Answers are saved per song.
 */
@Singleton
class LyricMeaning @Inject constructor(
    @ApplicationContext private val context: Context,
    private val http: OkHttpClient,
    private val lyrics: LyricsRepository,
    private val jellyLyrics: com.lastwave.app.data.jellyfin.JellyLyrics,
) {
    private val prefs = context.getSharedPreferences("jw_lyric_model", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "lyric-model").apply { mkdirs() }
    private val modelFile get() = File(dir, "model.task")
    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    private val _installed = MutableStateFlow(modelFile.exists())
    private val _progress = MutableStateFlow<Float?>(null)
    private val _error = MutableStateFlow<String?>(null)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val installed: StateFlow<Boolean> = _installed.asStateFlow()
    val progress: StateFlow<Float?> = _progress.asStateFlow()
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Where the model comes from. Editable in Settings in case the file moves. */
    var modelUrl: String
        get() = prefs.getString("url", DEFAULT_URL) ?: DEFAULT_URL
        set(v) { prefs.edit().putString("url", v.trim().ifBlank { DEFAULT_URL }).apply() }

    /** Only needed for models behind a licence (Gemma): a Hugging Face "read" token. */
    var hfToken: String
        get() = prefs.getString("hf", "") ?: ""
        set(v) { prefs.edit().putString("hf", v.trim()).apply() }

    val ready: Boolean get() = _enabled.value && _installed.value

    /** Optional free Google AI Studio key: when set and online, Gemini writes the explanation (far better than a phone-sized model). */
    var geminiKey: String
        get() = prefs.getString("gemini_key", "") ?: ""
        set(v) { prefs.edit().putString("gemini_key", v.trim()).apply(); _hasGemini.value = v.isNotBlank() }

    /** Model names change often, so this is editable. */
    var geminiModel: String
        get() = prefs.getString("gemini_model", DEFAULT_GEMINI) ?: DEFAULT_GEMINI
        set(v) { prefs.edit().putString("gemini_model", v.trim().ifBlank { DEFAULT_GEMINI }).apply() }

    private val _hasGemini = MutableStateFlow(prefs.getString("gemini_key", "").orEmpty().isNotBlank())
    val hasGemini: StateFlow<Boolean> = _hasGemini.asStateFlow()

    /** True when the answer on screen came from Gemini, so the card can say who wrote it. */
    @Volatile var lastViaGemini = false

    private val lock = Mutex()
    private var engine: LlmInference? = null

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean("enabled", on).apply()
        _enabled.value = on
        if (!on) closeEngine()
    }

    /** Starts (or resumes) the model download as background work with a notification, so leaving Settings or the app doesn't stop it. */
    @Suppress("RedundantSuspendModifier")
    suspend fun download() {
        if (_installed.value) return
        _error.value = null
        _progress.value = 0f
        androidx.work.WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME, androidx.work.ExistingWorkPolicy.KEEP,
            androidx.work.OneTimeWorkRequestBuilder<LyricModelWorker>()
                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 30, java.util.concurrent.TimeUnit.SECONDS)
                .build(),
        )
    }

    /**
     * The download itself, run by [LyricModelWorker]. Keeps what it already has in model.part and carries on from there
     * after an interruption. Returns false for a failure worth retrying (no network), throws for one that isn't.
     */
    suspend fun downloadNow(onProgress: (Float) -> Unit): Boolean = withContext(Dispatchers.IO) {
        _error.value = null
        val part = File(dir, "model.part")
        try {
            val have = if (part.exists()) part.length() else 0L
            val req = Request.Builder().url(modelUrl).apply {
                hfToken.takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") }
                if (have > 0) header("Range", "bytes=$have-")
            }.build()
            http.newBuilder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                if (r.code == 416) { // already complete
                    if (part.length() > 0) return@use
                }
                if (!r.isSuccessful) {
                    if (r.code in 500..599) return@withContext false
                    error(
                        when (r.code) {
                            401, 403 -> "Hugging Face refused the download (${r.code}). Accept the model's licence on its page and check the token."
                            404 -> "The model link wasn't found (404). Check the link."
                            else -> "The download link answered ${r.code}"
                        },
                    )
                }
                val resumed = r.code == 206 && have > 0
                val body = r.body ?: error("Empty answer")
                val total = body.contentLength().takeIf { it > 0 }?.let { if (resumed) it + have else it } ?: 0L
                var done = if (resumed) have else 0L
                body.byteStream().use { input -> java.io.FileOutputStream(part, resumed).use { out ->
                    val buf = ByteArray(256 * 1024)
                    var lastReport = -1
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val f = done.toFloat() / total
                            _progress.value = f
                            val pct = (f * 100).toInt()
                            if (pct != lastReport) { lastReport = pct; onProgress(f) }
                        }
                    }
                } }
            }
            closeEngine()
            modelFile.delete()
            clearEngineCache()
            if (!part.renameTo(modelFile)) error("Couldn't save the model")
            _installed.value = true
            _progress.value = null
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            // Network dropped: keep the partial file and let WorkManager retry.
            false
        } catch (e: Exception) {
            part.delete()
            _error.value = e.message ?: "Download failed"
            _progress.value = null
            throw e
        }
    }

    /** Marks the download as not running (used when the worker gives up). */
    fun downloadStopped(message: String? = null) {
        _progress.value = null
        if (message != null) _error.value = message
    }

    fun delete() {
        androidx.work.WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        File(dir, "model.part").delete()
        _progress.value = null
        closeEngine()
        modelFile.delete()
        clearEngineCache()
        _installed.value = false
        File(dir, "answers").deleteRecursively()
    }

    /** The runtime keeps model.task.xnnpack_cache next to the model, built for that exact file; a different model loaded against it aborts the app. */
    private fun clearEngineCache() {
        dir.listFiles()?.filter { it.name.startsWith("model.task.") }?.forEach { it.delete() }
    }

    /** The song's plain lyrics, or null when none were found (or it's an instrumental). */
    suspend fun lyricsOf(t: PlayableTrack): String? {
        val r = runCatching {
            // Same sources as the Now Playing lyrics: the lyrics file on your Jellyfin server first, then the online providers.
            lyrics.getLyrics(
                title = t.title, artist = t.artist, album = t.album, durationSeconds = t.durationMs?.takeIf { it > 0 }?.let { (it / 1000).toInt() },
                wordByWord = false, videoId = t.videoId, localLrcPath = runCatching { jellyLyrics.pathFor(t) }.getOrNull(),
                localAudioUrl = t.playbackUrl?.takeIf { it.startsWith("file://") || it.startsWith("content://") },
            )
        }.getOrNull() as? LyricsResult.Success ?: return null
        if (r.isInstrumental) return null
        // Choruses repeat; read each line once so the verses fit the model's small window.
        val lines = r.lines.ifEmpty { r.plainLyrics.orEmpty().lines().map { com.lastwave.app.data.lyrics.LyricLine(timeMs = 0L, text = it) } }
            .filter { it.text.isNotBlank() && !it.text.trim().startsWith("[") }
            .distinctBy { it.text.trim().lowercase() }
        return lines.joinToString("\n") { it.text }.takeIf { it.isNotBlank() } ?: r.plainLyrics?.takeIf { it.isNotBlank() }
    }

    /** A 0.5B model can't read Russian, Japanese and the like, so give it the English translation the lyrics screen already makes. */
    private suspend fun forSmallModel(t: PlayableTrack, original: String): String {
        val letters = original.filter { it.isLetter() }
        if (letters.isEmpty() || letters.count { it.code > 0x024F } * 3 <= letters.length) return original
        val lines = original.lines().map { com.lastwave.app.data.lyrics.LyricLine(timeMs = 0L, text = it) }
        val tr = runCatching { com.lastwave.app.data.lyrics.LyricsTranslation.translate("${t.artist}|${t.title}", lines, "en") }
            .getOrNull() as? com.lastwave.app.data.lyrics.LyricsTranslation.Result.Translated ?: return original
        return lines.mapIndexed { i, l -> tr.subLines.getOrNull(i) ?: l.text }.joinToString("\n")
    }

    private fun answerFile(t: PlayableTrack): File {
        val h = MessageDigest.getInstance("SHA-1").digest("${t.artist}|${t.title}".lowercase().toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(dir, "answers").apply { mkdirs() }, "$h.txt")
    }

    private fun savedRaw(t: PlayableTrack): String? = answerFile(t).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }

    fun saved(t: PlayableTrack): String? = savedRaw(t)?.removePrefix(GEMINI_MARK)

    fun savedViaGemini(t: PlayableTrack): Boolean = savedRaw(t)?.startsWith(GEMINI_MARK) == true

    /** [extra]: what others wrote about the song (Genius story, annotations), when available. */
    suspend fun explain(
        t: PlayableTrack, text: String, extra: String?,
        useGemini: Boolean = true, useDevice: Boolean = true,
        // Preloading must not touch what the open card shows (errors, who wrote it).
        quiet: Boolean = false,
    ): String? = withContext(Dispatchers.Default) {
        val keptError = _error.value
        _error.value = null
        val g = if (useGemini && geminiKey.isNotBlank()) askGemini(t, text, extra) else null to null
        val online = g.first
        val geminiError = g.second
        if (!quiet) lastViaGemini = online != null
        val out = online ?: if (useDevice && _enabled.value && _installed.value) onDevice(t, text, extra, quiet) else null
        // Never hide why Gemini failed just because the phone model answered instead.
        if (quiet) _error.value = keptError
        else if (online == null && geminiError != null) _error.value = if (out != null) "$geminiError Showing the phone model\u2019s answer instead." else geminiError
        else if (out == null && _error.value == null) _error.value = "Couldn\u2019t explain this one."
        out?.takeIf { it.isNotBlank() }?.also { runCatching { answerFile(t).writeText(if (online != null) GEMINI_MARK + it else it) } }
    }

    // Preloading for songs about to play. Wi-Fi is on by default; mobile data and the phone model (offline only) are opt-in.
    var preloadWifi: Boolean
        get() = prefs.getBoolean("preload_wifi", true)
        set(v) { prefs.edit().putBoolean("preload_wifi", v).apply() }
    var preloadData: Boolean
        get() = prefs.getBoolean("preload_data", false)
        set(v) { prefs.edit().putBoolean("preload_data", v).apply() }
    var preloadDevice: Boolean
        get() = prefs.getBoolean("preload_device", false)
        set(v) { prefs.edit().putBoolean("preload_device", v).apply() }

    private val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
    private var preloadJob: kotlinx.coroutines.Job? = null
    private val noLyrics = HashSet<String>()

    /** Explains the playing song and the next few in the queue in the background, so the card is already filled when opened. */
    fun preloadAround(queue: List<PlayableTrack>, index: Int) {
        if (!preloadWifi && !preloadData && !preloadDevice) return
        // Data saver: nothing is written ahead of time; the card has a button.
        if (com.lastwave.app.data.network.DataMeter.savingNow()) return
        preloadJob?.cancel()
        preloadJob = appScope.launch {
            for (t in queue.drop(index.coerceAtLeast(0)).take(4)) {
                ensureActive()
                val key = "${t.artist}|${t.title}"
                if (saved(t) != null || key in noLyrics) continue
                val net = netKind(context)
                val viaGemini = hasGemini.value && ((net == 1 && preloadWifi) || (net == 2 && preloadData))
                val viaPhone = net == 0 && preloadDevice && ready
                if (!viaGemini && !viaPhone) continue
                val text = kotlinx.coroutines.withTimeoutOrNull(30_000) { lyricsOf(t) }
                if (text == null) { noLyrics += key; continue }
                explain(t, text, null, useGemini = viaGemini, useDevice = viaPhone, quiet = true)
                // A failed Gemini call is usually the free-tier limit: stop until the next song instead of hammering it.
                if (saved(t) == null && viaGemini) break
                kotlinx.coroutines.delay(4_000)
            }
        }
    }

    /** Pair(answer, null) on success; Pair(null, reason) when Gemini can't be used (the caller then falls back to the phone model). */
    private suspend fun askGemini(t: PlayableTrack, text: String, extra: String?): Pair<String?, String?> = withContext(Dispatchers.IO) {
        val model = geminiModel
        val started = android.os.SystemClock.elapsedRealtime()
        val ask = "Song: \"${t.title}\" by ${t.artist}\nLyrics:\n${text.take(6000)}\n" +
            (extra?.takeIf { it.isNotBlank() }?.let { "\nWhat others have written about it:\n${it.take(1500)}\n" } ?: "") +
            "\nIn two short paragraphs of plain English, say what this song is about and what its tone is. " +
            "If the lyrics are in another language, explain slang and cultural references. " +
            "Say clearly whether it is serious or humour, parody or shock-value. Don't quote the lyrics beyond a few words, don't invent facts, and say so if you can't tell."
        val body = org.json.JSONObject().put("contents", org.json.JSONArray().put(
            org.json.JSONObject().put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", ask)))
        )).toString()
        try {
            val req = okhttp3.Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .header("x-goog-api-key", geminiKey)
                .post(body.toRequestBody("application/json".toMediaTypeOrNull()))
                .build()
            // The shared client gives up after a few seconds; Gemini can take longer than that to start answering.
            http.newBuilder()
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(150, java.util.concurrent.TimeUnit.SECONDS)
                .build().newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    // Google's own explanation is the useful part (wrong key, unknown model, "limit 0" on a model that isn't free).
                    val why = runCatching { org.json.JSONObject(r.body?.string().orEmpty()).getJSONObject("error").getString("message") }.getOrNull()?.take(200)
                    val short = when (r.code) {
                        400, 401, 403 -> "Gemini turned the key down."
                        404 -> "Gemini doesn\u2019t know the model \u201c$model\u201d."
                        429 -> "Gemini\u2019s free limit for \u201c$model\u201d is used up (or 0)."
                        else -> "Gemini answered ${r.code}."
                    }
                    return@withContext null to (short + (why?.let { " \u201c$it\u201d" } ?: ""))
                }
                val parts = org.json.JSONObject(r.body?.string().orEmpty()).optJSONArray("candidates")
                    ?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                val answer = (0 until (parts?.length() ?: 0)).joinToString("") { parts!!.getJSONObject(it).optString("text") }.replace(Regex("\\*+"), "").trim()
                if (answer.isBlank()) null to "Gemini gave no answer (it may have refused this song)." else answer to null
            }
        } catch (e: java.io.IOException) {
            val secs = (android.os.SystemClock.elapsedRealtime() - started) / 1000
            null to (if (e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException) "Gemini took too long to answer (gave up after ${secs}s: ${e.message?.take(60)})."
            else "Couldn\u2019t reach Gemini (${e.javaClass.simpleName}: ${e.message?.take(120)}).")
        } catch (e: org.json.JSONException) {
            null to "Gemini\u2019s answer couldn\u2019t be read."
        }
    }

    private suspend fun onDevice(t: PlayableTrack, original: String, extra: String?, background: Boolean): String? {
        val text = forSmallModel(t, original)
        // Prompt + answer must fit the model's 1280-token window or the native library aborts the whole app.
        // Non-Latin text (Cyrillic, CJK) costs roughly a token per character, so budget by estimated tokens, not characters.
        val ctx = extra?.takeIf { it.isNotBlank() }?.let { "\nWhat others have written about it:\n" + fitTokens(it, 120) } ?: ""
        val ask = "Song: \"${fitTokens(t.title, 30)}\" by ${fitTokens(t.artist, 30)}\nLyrics:\n${fitTokens(text, 520)}\n$ctx\n\n" +
            "In 3 or 4 plain sentences say what the singer is doing in this song and what it is about. " +
            "First decide whether it is serious or a joke: loud, exaggerated, crude brags and absurd images usually mean a joke or parody, not real events. " +
            "Say that tone clearly. Use only what the lyrics say, never call something disturbing or dark unless the lyrics are plainly serious, " +
            "and don't invent characters, fantasy worlds, names or events. If you can't tell, say the meaning is unclear."
        return generate("You explain what songs mean in plain, short English. You never invent facts.", ask, background)
    }

    /** Runs one prompt on the phone model and frees it again. Gemma has no system role, so [system] leads its user turn. */
    private suspend fun generate(system: String, ask: String, background: Boolean = false): String? = lock.withLock {
        // A cut-off or non-model file crashes the native loader instead of throwing, so look before loading.
        if (!looksLikeModel()) { _error.value = "The model file is damaged. Delete it and download it again."; return@withLock null }
        if (engine == null && !safeToLoad(background)) {
            if (!background) _error.value = "Not enough free memory to start the model right now. Close some apps and try again."
            return@withLock null
        }
        val llm = engine ?: runCatching {
            LlmInference.createFromOptions(
                context,
                LlmInference.LlmInferenceOptions.builder().setModelPath(modelFile.absolutePath).setMaxTokens(1280).build(),
            )
        }.onFailure { _error.value = "The model couldn't start: ${it.message}" }.getOrNull()?.also { engine = it } ?: return@withLock null
        val prompt = if (modelUrl.contains("gemma", ignoreCase = true)) "<start_of_turn>user\n$system\n\n$ask<end_of_turn>\n<start_of_turn>model\n"
        else "<|im_start|>system\n$system<|im_end|>\n<|im_start|>user\n$ask<|im_end|>\n<|im_start|>assistant\n"
        val out = runCatching { llm.generateResponse(prompt) }
            .onFailure { _error.value = "The model failed: ${it.message}" }.getOrNull()
            ?.replace("<|im_end|>", "")?.replace("<end_of_turn>", "")?.replace("\\n", "\n")?.trim()
        // Free the model's memory right away: leaving ~1 GB resident gets the app killed in the background.
        closeEngine()
        out
    }

    // ---- small jobs: things a small model does well (labels and short phrases, not facts) ----------------

    /** Lets the phone model label genres and understand loosely worded voice commands. */
    var smallJobs: Boolean
        get() = prefs.getBoolean("small_jobs", true)
        set(v) { prefs.edit().putBoolean("small_jobs", v).apply() }

    /** Lets the phone model rewrite the DJ's and radio host's template lines in fresh words. */
    var djLines: Boolean
        get() = prefs.getBoolean("dj_lines", true)
        set(v) { prefs.edit().putBoolean("dj_lines", v).apply() }

    /** One short piece of on-air patter from [facts], or null (not ready, off, or no usable answer). */
    suspend fun host(system: String, facts: String): String? {
        if (!ready || !djLines) return null
        val out = quick(system, facts) ?: return null
        val line = out.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?.replace(Regex("[*_#\"]+"), "")?.trim().orEmpty()
        return line.takeIf { it.length in 20..280 }
    }

    private var rematchWindowStart = 0L
    private var rematches = 0

    /**
     * A second spelling to search for when an imported song found no match: the title and artist as YouTube Music would list them
     * (no remaster or "from the film" tags, no extra credits, the usual transliteration). At most 40 per half hour so a big import of
     * unusual songs can't keep the model busy. The answer must still share words with the original, so it can't swap in another song.
     */
    suspend fun rematch(title: String, artist: String): Pair<String, String>? {
        if (!ready || !smallJobs) return null
        val now = System.currentTimeMillis()
        if (now - rematchWindowStart > 1_800_000L) { rematchWindowStart = now; rematches = 0 }
        if (rematches++ >= 40) return null
        val out = quick(
            "You help find a song on YouTube Music. Rewrite the title and the main artist the way YouTube Music would list them: remove remaster, version and soundtrack tags, " +
                "remove extra credits, keep the real name. Answer on one line as: title | artist. Add nothing else.",
            "Title: ${fitTokens(title, 40)}\nArtist: ${fitTokens(artist, 40)}",
            background = false,
        ) ?: return null
        val parts = out.lineSequence().firstOrNull().orEmpty().split('|').map { it.trim().trim('"') }
        if (parts.size != 2 || parts.any { it.length !in 1..120 }) return null
        fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }.toSet()
        if (words(parts[0]).intersect(words(title)).isEmpty() || words(parts[1]).intersect(words(artist)).isEmpty()) return null
        return (parts[0] to parts[1]).takeIf { it.first != title || it.second != artist }
    }

    /** One or two friendly sentences about [about] (a DJ set, a year in Reverb) using only [facts]; any number it writes must be in the facts. Null if unavailable or it doesn't check out. */
    suspend fun blurb(about: String, facts: String): String? {
        if (!ready || !smallJobs) return null
        val out = quick(
            "You write a friendly teaser of one or two short sentences about $about. Use only the facts given, add no others, no emoji, no lists.",
            fitTokens(facts, 300),
        ) ?: return null
        val line = out.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.replace(Regex("[*_#\"]+"), "")?.trim().orEmpty()
        return line.takeIf { it.length in 20..240 && Regex("\\d+").findAll(it).all { m -> m.value in facts } }
    }

    /** The moods that fit a song (any of [moods]), judged from its lyrics and genres. Empty when it can't tell, null when the model isn't available. */
    suspend fun tagMood(t: PlayableTrack, genres: List<String>, moods: List<String>): List<String>? {
        if (!ready || !smallJobs) return null
        val lyrics = kotlinx.coroutines.withTimeoutOrNull(15_000) { lyricsOf(t) }?.let { fitTokens(it, 250) }.orEmpty()
        val out = quick(
            "You decide what mood a song suits. Answer with one or two words from this list, separated by a comma, and nothing else: ${moods.joinToString(", ")}. " +
                "Judge by how the song feels (tempo, energy, sadness, joy), not by the topic. If you can't tell, answer none.",
            "Song: \"${fitTokens(t.title, 30)}\" by ${fitTokens(t.artist, 30)}\nGenres: ${genres.joinToString(", ").take(80)}\n" + if (lyrics.isBlank()) "" else "Lyrics:\n$lyrics",
        ) ?: return null
        return out.lowercase().split(Regex("[^a-z]+")).filter { it in moods }.distinct().take(2)
    }

    /** A short playlist name that fits [songs] ("title - artist" lines), or null. Asked for by a person, so it isn't held back for heat or battery. */
    suspend fun playlistName(songs: List<String>): String? {
        if (!ready || !smallJobs) return null
        val out = quick(
            "You name playlists. Read the songs and answer with a short, catchy playlist name of two to four words that fits their mood and style. Answer with the name only, no quotes.",
            "Songs:\n" + songs.take(15).joinToString("\n") { fitTokens(it, 24) },
            background = false,
        ) ?: return null
        return out.lineSequence().firstOrNull().orEmpty().trim().trim('"', '\'', '.', ' ').takeIf { it.length in 3..40 }
    }

    private val subPrefs by lazy { context.getSharedPreferences("jw_subgenre", Context.MODE_PRIVATE) }

    /** The remembered sub-genre of a song, or null if it hasn't been worked out. */
    fun cachedSubGenre(t: PlayableTrack): String? = subPrefs.getString(PlayStats.trackKeyOf(t.title, t.artist), null)?.takeIf { it.isNotBlank() }

    /** A finer genre than the tags give ("shoegaze" for rock), written once by the phone model and remembered. A person opened the song's tags, so it isn't held back for heat or battery. */
    suspend fun subGenre(t: PlayableTrack, genres: List<String>): String? {
        cachedSubGenre(t)?.let { return it }
        if (!ready || !smallJobs) return null
        val out = quick(
            "You name the most specific music sub-genre of a song, like shoegaze, trap soul, synthwave or math rock. Answer with one to three lowercase words and nothing else.",
            "Song: \"${fitTokens(t.title, 30)}\" by ${fitTokens(t.artist, 30)}\nGenres: ${genres.joinToString(", ").take(80)}",
            background = false,
        ) ?: return null
        val sub = out.lineSequence().firstOrNull().orEmpty().trim().trim('"', '\'', '.', ' ').lowercase()
            .takeIf { it.length in 3..30 && it.all { c -> c.isLetter() || c == ' ' || c == '-' || c == '&' } && it !in genres } ?: return null
        subPrefs.edit().putString(PlayStats.trackKeyOf(t.title, t.artist), sub).apply()
        return sub
    }

    private var genreGuesses = 0

    /** 1 to 3 genre names for a song with no tag, or null. Capped per run so a library scan can't keep the phone model busy. */
    suspend fun guessGenres(t: PlayableTrack): String? {
        if (!ready || !smallJobs || genreGuesses >= 15) return null
        genreGuesses++
        val out = quick(
            "You label songs with music genres. Answer with 1 to 3 lowercase genre names separated by commas, and nothing else.",
            "Song: \"${fitTokens(t.title, 30)}\" by ${fitTokens(t.artist, 30)}",
        ) ?: return null
        val g = out.lineSequence().firstOrNull().orEmpty().split(',').map { it.trim().lowercase() }
            .filter { it.length in 2..24 && it.all { c -> c.isLetter() || c == ' ' || c == '-' || c == '&' } }.take(3)
        return g.takeIf { it.isNotEmpty() }?.joinToString(",")
    }

    /** Turns a loosely worded request ("something sad but not slow", "make it louder") into a command the voice grammar knows, or null. */
    suspend fun interpret(said: String): String? {
        if (!ready || !smallJobs) return null
        val out = quick(
            // (spoken requests are answered right away like typed ones)
            "You turn a spoken request into one command for a music player. Commands: pause; play; next; previous; shuffle on; shuffle off; " +
                "repeat all; repeat one; repeat off; louder; quieter; like; restart; lyrics; queue; skip category; " +
                "play <mood, genre, decade, artist or song>; search <words>; open artist <name>; open album <name>; sleep timer <number> minutes. " +
                "Answer with the single closest command and nothing else. If nothing fits, answer none.",
            "Request: \"${fitTokens(said, 60)}\"",
        ) ?: return null
        val cmd = out.lineSequence().firstOrNull().orEmpty().trim().trim('"', '\'', '.', ' ').lowercase()
        return cmd.takeIf { it.isNotBlank() && it != "none" && it.length <= 60 }
    }

    /** What a typed DJ request means, as one line: "mood: x", "genre: x", "decade: 1990s", "artist: x", "song: title - artist", "tops", "new", "throwback" or "auto"; null if unavailable. */
    suspend fun djRequest(said: String, moods: List<String>, genres: List<String>): String? {
        if (!ready || !smallJobs) return null
        val out = quick(
            "You turn what a listener types into one instruction for a music DJ. Answer with exactly one line, in one of these forms and nothing else: " +
                "mood: <${moods.joinToString(" | ")}>; genre: <one from this list: ${genres.take(30).joinToString(", ")}>; decade: <like 1990s>; " +
                "artist: <name>; song: <title> - <artist>; tops (their favourites); new (something unplayed); throwback (old memories); auto (nothing fits). " +
                "Pick the closest mood for a feeling or activity (running is energetic, studying is focus).",
            "Request: \"${fitTokens(said, 60)}\"",
            background = false,
        ) ?: return null
        return out.lineSequence().firstOrNull().orEmpty().trim().trim('"', '\'', '.', ' ').lowercase().takeIf { it.isNotBlank() && it.length <= 80 }
    }

    // A person is waiting for the answer to what they typed or said, so only the background jobs hold back when the phone is hot or on battery saver.
    private suspend fun quick(system: String, ask: String, background: Boolean = true): String? = withContext(Dispatchers.Default) {
        // Small jobs must not replace what the lyric card shows.
        val kept = _error.value
        generate(system, ask, background).also { _error.value = kept }
    }

    /** Cuts [s] to about [budget] tokens: ASCII counts 0.3 per character, anything else 1.0 (worst case). */
    private fun fitTokens(s: String, budget: Int): String {
        var used = 0.0
        for ((i, ch) in s.withIndex()) {
            used += if (ch.code < 128) 0.3 else 1.0
            if (used > budget) return s.substring(0, i)
        }
        return s
    }

    /** A cut-off download crashes the native loader instead of throwing; real models are hundreds of MB. */
    private fun looksLikeModel(): Boolean = runCatching { modelFile.length() > 50_000_000L }.getOrDefault(false)

    /**
     * Loading ~1 GB of weights over and over on a phone that is short of memory, hot or on battery saver strains the whole system,
     * not just this app. Anything the user didn't ask for just now (background = true) waits for better conditions.
     */
    private fun safeToLoad(background: Boolean): Boolean {
        val mi = android.app.ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        if (mi.lowMemory || mi.availMem < modelFile.length() * 2) return false
        if (!background) return true
        val hot = android.os.Build.VERSION.SDK_INT >= 29 &&
            (context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE
        return !hot && !com.lastwave.app.data.power.PowerProfile.lowPowerNow()
    }

    /** Called when the system wants memory back; skipped if a job is running (it frees the model itself). */
    fun releaseForMemoryPressure() {
        if (!lock.tryLock()) return
        try { closeEngine() } finally { lock.unlock() }
    }

    private fun closeEngine() {
        runCatching { engine?.close() }
        engine = null
    }

    @dagger.hilt.EntryPoint
    @dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
    interface Entry { fun meaning(): LyricMeaning }

    companion object {
        const val WORK_NAME = "lyric-model-download"
        /** Google renames these often; the name is editable in Settings. */
        const val DEFAULT_GEMINI = "gemini-3.6-flash"
        private const val GEMINI_MARK = "\u00A7gemini\n"
        fun get(c: Context): LyricMeaning = dagger.hilt.android.EntryPointAccessors.fromApplication(c.applicationContext, Entry::class.java).meaning()
        const val DEFAULT_URL = "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
    }
}

/** Downloads the lyric model in the background with a progress notification, and picks up where it left off if interrupted. */
class LyricModelWorker(context: Context, params: androidx.work.WorkerParameters) : androidx.work.CoroutineWorker(context, params) {
    private fun info(percent: Int): androidx.work.ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        manager.createNotificationChannel(android.app.NotificationChannel("lyric_model", "Lyric model download", android.app.NotificationManager.IMPORTANCE_LOW))
        val n = androidx.core.app.NotificationCompat.Builder(applicationContext, "lyric_model")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading the lyric model")
            .setContentText(if (percent < 0) "Starting\u2026" else "$percent%")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .build()
        return androidx.work.ForegroundInfo(4713, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun getForegroundInfo(): androidx.work.ForegroundInfo = info(-1)

    override suspend fun doWork(): Result {
        val m = LyricMeaning.get(applicationContext)
        runCatching { setForeground(info(-1)) }
        return try {
            if (m.downloadNow { f -> runCatching { kotlinx.coroutines.runBlocking { setForeground(info((f * 100).toInt())) } } }) Result.success()
            else Result.retry()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) { m.downloadStopped(); throw e }
            m.downloadStopped(e.message)
            Result.failure()
        }
    }
}
