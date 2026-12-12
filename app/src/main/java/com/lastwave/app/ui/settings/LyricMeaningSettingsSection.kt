package com.lastwave.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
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

/** Optional on-device model that explains what a song's lyrics mean in Behind the song. */
@Composable
fun LyricMeaningSettingsSection(vm: LyricMeaningViewModel = hiltViewModel()) {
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
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel("Lyric meaning")
        SettingsGroup(rowCount = if (installed) 2 else 1) { index, position ->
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
            value = url, onValueChange = { url = it; m.modelUrl = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Model link") }, supportingText = { Text("Qwen2.5 0.5B, 8-bit. Change it only if the link stops working.") }, maxLines = 2,
        )
        if (!installed) OutlinedTextField(
            value = token, onValueChange = { token = it; m.hfToken = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Hugging Face token (optional)") },
            supportingText = { Text("Only for models behind a licence, like Gemma. Gemma 3 1B understands Russian and other languages far better than the default.") }, maxLines = 1,
        )
    }
}
