package com.lastwave.app.ui.player

import androidx.compose.runtime.Composable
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
