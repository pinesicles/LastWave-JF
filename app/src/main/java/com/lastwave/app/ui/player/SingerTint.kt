package com.lastwave.app.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lastwave.app.data.lyrics.LyricLine
import com.lastwave.app.data.lyrics.LyricSingers
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

private val SINGER_COLOURS = listOf(Color(0xFF8AB4FF), Color(0xFFFF9EC4), Color(0xFF9BE8A8), Color(0xFFFFD27A))

/**
 * Tints everything drawn inside [content] (lyric text reads the player's foreground colour) with the colour of [singer]
 * (1 = the track's first artist, 2 = the second...). 0, or the setting being off, leaves the row alone.
 */
@Composable
internal fun SingerTint(singer: Int, content: @Composable () -> Unit) {
    if (singer <= 0 || !JwPlayerPrefs.singerColours) { content(); return }
    val base = LocalPlayerForeground.current
    val tint = lerp(base, SINGER_COLOURS[(singer - 1) % SINGER_COLOURS.size], 0.7f)
    CompositionLocalProvider(LocalPlayerForeground provides tint) { content() }
}

/** Which colour is which singer: a dot and name for each artist who has lines. Nothing when the song isn't coloured. */
@Composable
internal fun SingerLegend(lines: List<LyricLine>, artist: String, modifier: Modifier = Modifier) {
    if (!JwPlayerPrefs.singerColours) return
    val used = remember(lines) { lines.map { it.singer }.filter { it > 0 }.toSortedSet().toList() }
    if (used.isEmpty()) return
    val names = remember(artist) { LyricSingers.displayArtists(artist) }
    Row(modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        used.forEach { n ->
            val name = names.getOrNull(n - 1) ?: return@forEach
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.size(8.dp).clip(CircleShape).background(SINGER_COLOURS[(n - 1) % SINGER_COLOURS.size]))
                Spacer(Modifier.width(5.dp))
                Text(name, style = MaterialTheme.typography.labelSmall, color = LocalPlayerForeground.current.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
