package com.lastwave.wear.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.math.cos
import kotlin.math.sin

/** Slowly drifting blobs of the cover's colours over a dark base: the lyrics background. */
@Composable
fun FluidBackground(colors: List<Color>, modifier: Modifier = Modifier.fillMaxSize()) {
    val t = rememberInfiniteTransition(label = "fluid")
    val phase by t.animateFloat(0f, (2 * Math.PI).toFloat(),
        infiniteRepeatable(tween(26_000, easing = LinearEasing), RepeatMode.Restart), label = "phase")
    Canvas(modifier) {
        drawRect(Color.Black)
        val w = size.width
        val h = size.height
        colors.take(3).forEachIndexed { i, color ->
            val speed = 1f + i * 0.45f
            val dir = if (i % 2 == 0) 1f else -1f
            val c = Offset(
                w * (0.5f + 0.32f * cos(phase * speed * dir + i * 2.1f)),
                h * (0.5f + 0.34f * sin(phase * speed * 0.8f * dir + i * 1.3f)),
            )
            val r = maxOf(w, h) * (0.62f + 0.08f * sin(phase * 2 + i))
            drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.95f), Color.Transparent), c, r), r, c)
        }
        // Keeps the text area calm.
        drawRect(Color.Black.copy(alpha = 0.22f))
    }
}
