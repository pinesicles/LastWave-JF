package com.lastwave.wear.ui.screens

import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult

/** Three colours taken from the album cover (darkened so text stays readable); [fallback] until it loads or without a cover. */
@Composable
fun rememberCoverColors(url: String?, fallback: List<Color>): List<Color> {
    val context = LocalContext.current
    var colors by remember(url) { mutableStateOf(fallback) }
    LaunchedEffect(url) {
        if (url.isNullOrBlank()) return@LaunchedEffect
        val result = context.imageLoader.execute(
            ImageRequest.Builder(context).data(url).size(96).allowHardware(false).build(),
        ) as? SuccessResult ?: return@LaunchedEffect
        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap ?: return@LaunchedEffect
        val p = Palette.from(bitmap).maximumColorCount(12).generate()
        val picked = listOfNotNull(p.vibrantSwatch, p.darkVibrantSwatch, p.mutedSwatch, p.lightMutedSwatch, p.dominantSwatch)
            .map { it.rgb }.distinct().take(3)
        if (picked.isNotEmpty()) {
            // Blend with black so even a bright cover gives a background that white text reads on.
            colors = picked.map { Color(ColorUtils.blendARGB(it, 0xFF000000.toInt(), 0.35f)) }.let { c ->
                if (c.size >= 3) c else c + List(3 - c.size) { c.first() }
            }
        }
    }
    return colors
}

@Suppress("unused")
private fun Color.argb() = toArgb()
