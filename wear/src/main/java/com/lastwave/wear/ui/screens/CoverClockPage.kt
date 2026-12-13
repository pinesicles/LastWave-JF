package com.lastwave.wear.ui.screens

import android.graphics.Typeface
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** The second Now Playing screen: the cover, full and sharp, with a clock whose colour comes from the cover. */
@Composable
fun CoverClockPage(artworkUrl: String?) {
    val context = LocalContext.current
    val accent = rememberCoverAccent(artworkUrl)
    val fallback = rememberCoverColors(artworkUrl, listOf(Color(0xFF1B1B2F), Color(0xFF16213E), Color(0xFF0F3460)))
    val is24 = remember { DateFormat.is24HourFormat(context) }
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalDateTime.now()
            delay(60_000L - System.currentTimeMillis() % 60_000L + 50L)
        }
    }
    val face = remember { FontFamily(Typeface.create("sans-serif-thin", Typeface.NORMAL)) }
    val label = remember { FontFamily(Typeface.create("sans-serif-light", Typeface.NORMAL)) }
    val shadow = Shadow(Color.Black.copy(alpha = 0.6f), blurRadius = 10f)

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(fallback))) {
        if (!artworkUrl.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(artworkUrl).size(480).crossfade(true).build(),
                contentDescription = "Album cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.72f))))
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(now.format(DateTimeFormatter.ofPattern(if (is24) "H:mm" else "h:mm")),
                style = TextStyle(fontFamily = face, fontSize = 46.sp, letterSpacing = 2.sp, color = accent, shadow = shadow))
            Text(now.format(DateTimeFormatter.ofPattern("EEE d MMM")).uppercase(),
                style = TextStyle(fontFamily = label, fontSize = 11.sp, letterSpacing = 3.sp, color = accent.copy(alpha = 0.85f), shadow = shadow))
        }
    }
}
