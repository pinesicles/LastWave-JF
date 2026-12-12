package com.lastwave.app.data.behind

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.lastwave.app.data.lyrics.LyricsRepository
import com.lastwave.app.data.lyrics.LyricsResult
import com.lastwave.app.playback.PlayableTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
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

    /** Downloads the model (about 550 MB) to the app's private storage. Safe to call again after a failure. */
    suspend fun download() = withContext(Dispatchers.IO) {
        if (_progress.value != null) return@withContext
        _error.value = null
        _progress.value = 0f
        val part = File(dir, "model.part")
        try {
            http.newCall(Request.Builder().url(modelUrl).apply { hfToken.takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") } }.build()).execute().use { r ->
                if (!r.isSuccessful) error("The download link answered ${r.code}")
                val body = r.body ?: error("Empty answer")
                val total = body.contentLength().takeIf { it > 0 } ?: 0L
                var done = 0L
                body.byteStream().use { input -> part.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) _progress.value = done.toFloat() / total
                    }
                } }
            }
            closeEngine()
            modelFile.delete()
            if (!part.renameTo(modelFile)) error("Couldn't save the model")
            _installed.value = true
        } catch (e: Exception) {
            part.delete()
            _error.value = e.message ?: "Download failed"
        } finally {
            _progress.value = null
        }
    }

    fun delete() {
        closeEngine()
        modelFile.delete()
        _installed.value = false
        File(dir, "answers").deleteRecursively()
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
        return (r.plainLyrics?.takeIf { it.isNotBlank() } ?: r.lines.joinToString("\n") { it.text }).takeIf { it.isNotBlank() }
    }

    private fun answerFile(t: PlayableTrack): File {
        val h = MessageDigest.getInstance("SHA-1").digest("${t.artist}|${t.title}".lowercase().toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(dir, "answers").apply { mkdirs() }, "$h.txt")
    }

    fun saved(t: PlayableTrack): String? = answerFile(t).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }

    /** [extra]: what others wrote about the song (Genius story, annotations), when available. */
    suspend fun explain(t: PlayableTrack, text: String, extra: String?): String? = withContext(Dispatchers.Default) {
        lock.withLock {
            val llm = engine ?: runCatching {
                LlmInference.createFromOptions(
                    context,
                    LlmInference.LlmInferenceOptions.builder().setModelPath(modelFile.absolutePath).setMaxTokens(1280).build(),
                )
            }.onFailure { _error.value = "The model couldn't start: ${it.message}" }.getOrNull()?.also { engine = it } ?: return@withLock null
            val ctx = extra?.takeIf { it.isNotBlank() }?.let { "\nWhat others have written about it:\n" + it.take(500) } ?: ""
            val ask = "Song: \"${t.title}\" by ${t.artist}\nLyrics:\n${text.take(1500)}\n$ctx\n\n" +
                "Write 2 or 3 plain sentences on what this song is about and its mood. Use only what the lyrics say. " +
                "Don't make up facts, names or events. If you can't tell, say the meaning is unclear."
            val gemma = modelUrl.contains("gemma", ignoreCase = true)
            val prompt = if (gemma) "<start_of_turn>user\n$ask<end_of_turn>\n<start_of_turn>model\n"
            else "<|im_start|>system\nYou explain what songs mean in plain, short English. You never invent facts.<|im_end|>\n<|im_start|>user\n$ask<|im_end|>\n<|im_start|>assistant\n"
            val out = runCatching { llm.generateResponse(prompt) }
                .onFailure { _error.value = "The model failed: ${it.message}" }.getOrNull()
                ?.replace("<|im_end|>", "")?.replace("<end_of_turn>", "")?.replace("\\n", "\n")?.trim()
            out?.takeIf { it.isNotBlank() }?.also { runCatching { answerFile(t).writeText(it) } }
        }
    }

    private fun closeEngine() {
        runCatching { engine?.close() }
        engine = null
    }

    companion object {
        const val DEFAULT_URL = "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
    }
}
