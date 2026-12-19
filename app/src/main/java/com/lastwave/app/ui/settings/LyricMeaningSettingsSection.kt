package com.lastwave.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.data.behind.LyricMeaning
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LyricMeaningViewModel @Inject constructor(val model: LyricMeaning) : ViewModel()

private enum class AiPart { KEY, PRELOAD, PHONE }

/** Connectors: the free Gemini key that explains lyrics while online. */
@Composable
fun GeminiSettings() = LyricMeaningRows(AiPart.KEY)

/** Lyrics: write each queued song's meaning before you open it. */
@Composable
fun LyricPreloadSettings() = LyricMeaningRows(AiPart.PRELOAD)

/** Integrations: the optional on-device model and the jobs it does (lyrics, genres, voice, DJ lines). */
@Composable
fun PhoneModelSettings() = LyricMeaningRows(AiPart.PHONE)

@Composable
private fun LyricMeaningRows(part: AiPart, vm: LyricMeaningViewModel = hiltViewModel()) {
    val m = vm.model
    val enabled by m.enabled.collectAsStateWithLifecycle()
    val installed by m.installed.collectAsStateWithLifecycle()
    val progress by m.progress.collectAsStateWithLifecycle()
    val error by m.error.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(m.modelUrl) }
    var token by remember { mutableStateOf(m.hfToken) }
    val primary = MaterialTheme.colorScheme.primaryContainer
    val onPrimary = MaterialTheme.colorScheme.onPrimaryContainer
    var geminiKey by remember { mutableStateOf(m.geminiKey) }
    var geminiModel by remember { mutableStateOf(m.geminiModel) }
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    // Back the key up to the account on your Jellyfin server shortly after it changes, so your desktop can use it too.
    val appCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
    androidx.compose.runtime.LaunchedEffect(geminiKey, geminiModel) {
        if (part != AiPart.KEY) return@LaunchedEffect
        kotlinx.coroutines.delay(2_000)
        runCatching {
            val account = com.lastwave.app.data.account.AccountSync.get(appCtx)
            val session = account.session()
            if (session != null && account.hasKey()) account.push(session)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (part == AiPart.KEY) SectionLabel("Gemini")
        if (part == AiPart.KEY) OutlinedTextField(
            value = geminiKey, onValueChange = { geminiKey = it; m.geminiKey = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Gemini API key") }, maxLines = 1,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            supportingText = { Text("Free from Google AI Studio. With a key, \u201cExplain this song\u201d uses Gemini while you\u2019re online, and falls back to the model on this phone offline. On the free plan Google may use what you send (the lyrics) to improve its products.") },
        )
        if (part == AiPart.KEY) androidx.compose.material3.TextButton(onClick = { runCatching { uri.openUri("https://aistudio.google.com/apikey") } }) { Text("Get a free key") }
        if (part == AiPart.KEY && geminiKey.isNotBlank()) OutlinedTextField(
            value = geminiModel, onValueChange = { geminiModel = it; m.geminiModel = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Gemini model") }, maxLines = 1,
            supportingText = { Text("Google renames models often. If you see \u201cdoesn\u2019t know the model\u201d, check the current free model names in AI Studio.") },
        )
        if (part == AiPart.PRELOAD && (geminiKey.isNotBlank() || (enabled && installed))) {
            SectionLabel("Lyric meaning ahead of time")
            var wifi by remember { mutableStateOf(m.preloadWifi) }
            var data by remember { mutableStateOf(m.preloadData) }
            var phone by remember { mutableStateOf(m.preloadDevice) }
            SettingsGroup(rowCount = 3) { index, position ->
                when (index) {
                    0 -> SettingsToggleCard(
                        icon = Icons.Filled.Wifi, iconContainer = primary, iconTint = onPrimary,
                        title = "Explain queued songs on Wi-Fi", subtitle = "Writes the meaning of the playing and next songs with Gemini, so it is ready when you open it.",
                        checked = wifi, onCheckedChange = { wifi = it; m.preloadWifi = it }, position = position,
                    )
                    1 -> SettingsToggleCard(
                        icon = Icons.Filled.SignalCellularAlt, iconContainer = primary, iconTint = onPrimary,
                        title = "Also on mobile data", subtitle = "Uses a little data and your Gemini free allowance.",
                        checked = data, onCheckedChange = { data = it; m.preloadData = it }, position = position,
                    )
                    else -> SettingsToggleCard(
                        icon = Icons.Filled.PhoneAndroid, iconContainer = primary, iconTint = onPrimary,
                        title = "On this phone when offline", subtitle = "Uses the phone model. Slow and uses battery, so only while offline.",
                        checked = phone, onCheckedChange = { phone = it; m.preloadDevice = it }, position = position,
                    )
                }
            }
        }
        if (part == AiPart.PHONE) PhoneModelBody(m, enabled, installed, progress, error, url, { url = it }, token, { token = it }, scope)
    }
}

@Composable
private fun PhoneModelBody(
    m: LyricMeaning, enabled: Boolean, installed: Boolean, progress: Float?, error: String?,
    url: String, setUrl: (String) -> Unit, token: String, setToken: (String) -> Unit, scope: kotlinx.coroutines.CoroutineScope,
) {
    val primary = MaterialTheme.colorScheme.primaryContainer
    val onPrimary = MaterialTheme.colorScheme.onPrimaryContainer
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel("AI on this phone")
        var small by remember { mutableStateOf(m.smallJobs) }
        var host by remember { mutableStateOf(m.djLines) }
        SettingsGroup(rowCount = if (installed) 4 else 1) { index, position ->
            when (index) {
                0 -> SettingsToggleCard(
                    icon = Icons.Filled.AutoAwesome, iconContainer = primary, iconTint = onPrimary,
                    title = "Explain lyrics on this phone",
                    subtitle = when {
                        progress != null -> "Downloading the model\u2026"
                        installed -> "On. Behind the song gets an \u201cExplain this song\u201d button. Works offline."
                        enabled -> "Download the model (about 550 MB) to finish."
                        else -> "Off. Behind the song still shows repeated lines and words from the lyrics."
                    },
                    checked = enabled,
                    onCheckedChange = { on ->
                        m.setEnabled(on)
                        if (on && !installed) scope.launch { m.download() }
                    },
                    position = position,
                )
                1 -> SettingsToggleCard(
                    icon = Icons.Filled.AutoAwesome, iconContainer = primary, iconTint = onPrimary,
                    title = "Also use it for small jobs", subtitle = "Guesses genres for untagged songs and understands loosely worded voice commands, offline.",
                    checked = small, onCheckedChange = { small = it; m.smallJobs = it }, position = position,
                )
                2 -> SettingsToggleCard(
                    icon = Icons.Filled.AutoAwesome, iconContainer = primary, iconTint = onPrimary,
                    title = "Write DJ and radio lines with it", subtitle = "Fresh wording for category changes and radio announcements. The normal lines play if it's too slow.",
                    checked = host, onCheckedChange = { host = it; m.djLines = it }, position = position,
                )
                else -> SettingsActionCard(
                    icon = Icons.Filled.Delete, iconContainer = primary, iconTint = onPrimary,
                    title = "Delete the model", subtitle = "Frees the space and removes saved explanations", danger = true,
                    onClick = { m.delete() }, position = position,
                )
            }
        }
        progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
        if (enabled && !installed && progress == null) androidx.compose.material3.TextButton(onClick = { m.modelUrl = url; scope.launch { m.download() } }) {
            androidx.compose.material3.Icon(Icons.Filled.Download, null)
            Text("  Download again")
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 4.dp)) }
        if (!installed) OutlinedTextField(
            value = url, onValueChange = { setUrl(it); m.modelUrl = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Model link") }, supportingText = { Text("Qwen2.5 0.5B, 8-bit. Change it only if the link stops working.") }, maxLines = 2,
        )
        if (!installed) OutlinedTextField(
            value = token, onValueChange = { setToken(it); m.hfToken = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Hugging Face token (optional)") },
            supportingText = { Text("Only for models behind a licence, like Gemma. Gemma 3 1B understands Russian and other languages far better than the default.") }, maxLines = 1,
        )
    }
}
