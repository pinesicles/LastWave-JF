package com.lastwave.app.data.behind

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.lastwave.app.data.lyrics.LyricsRepository
import com.lastwave.app.data.lyrics.LyricsResult
import com.lastwave.app.playback.PlayableTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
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
        val original = lines.joinToString("\n") { it.text }.takeIf { it.isNotBlank() }
            ?: return r.plainLyrics?.takeIf { it.isNotBlank() }
        // A 0.5B model can't read Russian, Japanese and the like, so give it the English translation the lyrics screen already makes.
        val letters = original.filter { it.isLetter() }
        if (letters.isNotEmpty() && letters.count { it.code > 0x024F } * 3 > letters.length) {
            val tr = runCatching {
                com.lastwave.app.data.lyrics.LyricsTranslation.translate("${t.artist}|${t.title}", lines, "en")
            }.getOrNull() as? com.lastwave.app.data.lyrics.LyricsTranslation.Result.Translated
            if (tr != null) return lines.mapIndexed { i, l -> tr.subLines.getOrNull(i) ?: l.text }.joinToString("\n")
        }
        return original
    }

    private fun answerFile(t: PlayableTrack): File {
        val h = MessageDigest.getInstance("SHA-1").digest("${t.artist}|${t.title}".lowercase().toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(dir, "answers").apply { mkdirs() }, "$h.txt")
    }

    fun saved(t: PlayableTrack): String? = answerFile(t).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }

    /** [extra]: what others wrote about the song (Genius story, annotations), when available. */
    suspend fun explain(t: PlayableTrack, text: String, extra: String?): String? = withContext(Dispatchers.Default) {
        lock.withLock {
            // A cut-off or non-model file crashes the native loader instead of throwing, so look before loading.
            if (!looksLikeModel()) { _error.value = "The model file is damaged. Delete it and download it again."; return@withLock null }
            val llm = engine ?: runCatching {
                LlmInference.createFromOptions(
                    context,
                    LlmInference.LlmInferenceOptions.builder().setModelPath(modelFile.absolutePath).setMaxTokens(1280).build(),
                )
            }.onFailure { _error.value = "The model couldn't start: ${it.message}" }.getOrNull()?.also { engine = it } ?: return@withLock null
            // Prompt + answer must fit the model's 1280-token window or the native library aborts the whole app.
            // Non-Latin text (Cyrillic, CJK) costs roughly a token per character, so budget by estimated tokens, not characters.
            val ctx = extra?.takeIf { it.isNotBlank() }?.let { "\nWhat others have written about it:\n" + fitTokens(it, 120) } ?: ""
            val ask = "Song: \"${fitTokens(t.title, 30)}\" by ${fitTokens(t.artist, 30)}\nLyrics:\n${fitTokens(text, 520)}\n$ctx\n\n" +
                "In 3 or 4 plain sentences say what the singer is doing in this song and what it is about. " +
                "First decide whether it is serious or a joke: loud, exaggerated, crude brags and absurd images usually mean a joke or parody, not real events. " +
                "Say that tone clearly. Use only what the lyrics say, never call something disturbing or dark unless the lyrics are plainly serious, " +
                "and don't invent characters, fantasy worlds, names or events. If you can't tell, say the meaning is unclear."
            val gemma = modelUrl.contains("gemma", ignoreCase = true)
            val prompt = if (gemma) "<start_of_turn>user\n$ask<end_of_turn>\n<start_of_turn>model\n"
            else "<|im_start|>system\nYou explain what songs mean in plain, short English. You never invent facts.<|im_end|>\n<|im_start|>user\n$ask<|im_end|>\n<|im_start|>assistant\n"
            val out = runCatching { llm.generateResponse(prompt) }
                .onFailure { _error.value = "The model failed: ${it.message}" }.getOrNull()
                ?.replace("<|im_end|>", "")?.replace("<end_of_turn>", "")?.replace("\\n", "\n")?.trim()
            // Free the model's memory right away: leaving ~1 GB resident gets the app killed in the background.
            closeEngine()
            out?.takeIf { it.isNotBlank() }?.also { runCatching { answerFile(t).writeText(it) } }
        }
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

    private fun closeEngine() {
        runCatching { engine?.close() }
        engine = null
    }

    @dagger.hilt.EntryPoint
    @dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
    interface Entry { fun meaning(): LyricMeaning }

    companion object {
        const val WORK_NAME = "lyric-model-download"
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
