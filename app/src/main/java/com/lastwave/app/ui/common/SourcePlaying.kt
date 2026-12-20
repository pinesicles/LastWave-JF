package com.lastwave.app.ui.common

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lastwave.app.ui.player.LocalMusicPlayer
import com.lastwave.app.ui.player.PlayingWaveBars

/**
 * The little equaliser bars on a playlist, album or DJ tile while that is what is playing: the player's source label is the
 * name the list was started under. Only flips when the answer changes, so scrolling tiles don't recompose every tick.
 */
@Composable
fun BoxScope.PlayingSourceBars(label: String, modifier: Modifier = Modifier) {
    val chrome = LocalMusicPlayer.current.chromeState.collectAsState()
    val on by remember(label) { derivedStateOf { chrome.value.isPlaying && chrome.value.sourceLabel.equals(label, ignoreCase = true) } }
    if (on) PlayingWaveBars(modifier.align(Alignment.BottomStart).padding(6.dp).size(24.dp, 18.dp))
}
