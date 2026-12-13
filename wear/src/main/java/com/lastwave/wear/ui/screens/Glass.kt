package com.lastwave.wear.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

/**
 * Frosted-glass look for controls drawn over the blurred cover: a translucent light fill that is a bit brighter at the
 * top, with a thin bright rim. The cover behind is already blurred, so this reads as glass without a second blur pass.
 */
fun Modifier.glass(shape: Shape = RoundedCornerShape(22.dp), strength: Float = 1f): Modifier =
    this.clip(shape)
        .background(Brush.verticalGradient(listOf(Color.White.copy(0.26f * strength), Color.White.copy(0.10f * strength))))
        .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(0.55f), Color.White.copy(0.10f))), shape)

/** A round glass button holding an icon. */
@Composable
fun GlassIconButton(icon: ImageVector, label: String, size: Int = 44, iconSize: Int = 24, active: Boolean = false,
    enabled: Boolean = true, strength: Float = 1f, onClick: () -> Unit) {
    Box(
        Modifier.size(size.dp).glass(CircleShape, if (active) strength * 1.9f else strength)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = Color.White.copy(alpha = if (enabled) 1f else 0.4f), modifier = Modifier.size(iconSize.dp))
    }
}

/** A full-width glass row with a title and optional second line. */
@Composable
fun GlassAction(title: String, subtitle: String = "", onClick: () -> Unit) {
    Column(
        Modifier.padding(horizontal = 26.dp, vertical = 2.dp).fillMaxWidth().glass().clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(0.72f),
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** A glass pill wrapping arbitrary content. */
@Composable
fun GlassPill(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.glass(RoundedCornerShape(50)).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, content = content)
}
