package com.lastwave.app.ui.common

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer

private fun DrawScope.star(cx: Float, cy: Float, r: Float, color: Color) {
    val p = Path().apply {
        moveTo(cx, cy - r); quadraticBezierTo(cx, cy, cx + r, cy); quadraticBezierTo(cx, cy, cx, cy + r)
        quadraticBezierTo(cx, cy, cx - r, cy); quadraticBezierTo(cx, cy, cx, cy - r); close()
    }
    drawPath(p, color)
}

/** Liked songs: a warm pink-to-violet gradient with a beating heart and sparkles. */
@Composable
fun LikedCover(modifier: Modifier = Modifier, animated: Boolean = true) {
    val t = rememberInfiniteTransition(label = "liked")
    val beat by t.animateFloat(
        1f, if (animated) 1.09f else 1f,
        infiniteRepeatable(tween(850, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "beat",
    )
    Box(
        modifier.background(Brush.linearGradient(listOf(Color(0xFFFF4D8D), Color(0xFFFF8A5B), Color(0xFF9B5CFF)), Offset.Zero, Offset.Infinite)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.28f), Color.Transparent), Offset(size.width * 0.25f, size.height * 0.2f), size.width * 0.65f), size.width, Offset.Zero)
            val m = minOf(size.width, size.height)
            star(size.width * 0.2f, size.height * 0.22f, m * 0.07f, Color.White.copy(alpha = 0.85f))
            star(size.width * 0.8f, size.height * 0.3f, m * 0.05f, Color.White.copy(alpha = 0.6f))
            star(size.width * 0.74f, size.height * 0.8f, m * 0.08f, Color.White.copy(alpha = 0.75f))
            star(size.width * 0.24f, size.height * 0.76f, m * 0.045f, Color.White.copy(alpha = 0.55f))
            star(size.width * 0.52f, size.height * 0.1f, m * 0.04f, Color.White.copy(alpha = 0.5f))
        }
        Icon(Icons.Filled.Favorite, null, tint = Color.White, modifier = Modifier.fillMaxSize(0.46f).graphicsLayer { scaleX = beat; scaleY = beat })
    }
}

/** The DJ: a spinning record centred on a dark violet-to-magenta gradient, with a needle resting on it. */
@Composable
fun DjCover(modifier: Modifier = Modifier, animated: Boolean = true) {
    val t = rememberInfiniteTransition(label = "dj")
    val spin by t.animateFloat(0f, if (animated) 360f else 0f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "spin")
    Box(Modifier.then(modifier).background(Brush.linearGradient(listOf(Color(0xFF2B1B7A), Color(0xFF7B2FF7), Color(0xFFF107A3)), Offset.Zero, Offset.Infinite))) {
        Canvas(Modifier.fillMaxSize()) {
            val m = minOf(size.width, size.height)
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = m * 0.34f
            val dark = Color(0xFF14121C)
            rotate(spin, c) {
                drawCircle(dark, r, c)
                for (k in 1..4) drawCircle(Color.White.copy(alpha = 0.07f), r * (0.42f + 0.13f * k), c, style = Stroke(m * 0.006f))
                drawArc(Color.White.copy(alpha = 0.14f), -50f, 50f, false, Offset(c.x - r * 0.9f, c.y - r * 0.9f), Size(r * 1.8f, r * 1.8f), style = Stroke(m * 0.03f))
                drawCircle(Brush.linearGradient(listOf(Color(0xFFFFC857), Color(0xFFFF5E87)), Offset(c.x - r * 0.36f, c.y - r * 0.36f), Offset(c.x + r * 0.36f, c.y + r * 0.36f)), r * 0.36f, c)
                drawCircle(dark, r * 0.07f, c)
            }
            // The needle stays still while the record turns: pivot top right, tip resting on the grooves.
            val pivot = Offset(size.width * 0.86f, size.height * 0.14f)
            val tip = Offset(c.x + r * 0.62f, c.y - r * 0.4f)
            drawLine(Color.White.copy(alpha = 0.92f), pivot, tip, m * 0.028f, StrokeCap.Round)
            drawCircle(Color.White.copy(alpha = 0.92f), m * 0.055f, pivot)
            drawCircle(dark, m * 0.02f, pivot)
            drawCircle(Color.White, m * 0.032f, tip)
        }
    }
}
