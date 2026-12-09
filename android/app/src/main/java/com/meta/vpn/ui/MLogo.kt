package com.meta.vpn.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp

/**
 * The M mark from the web UI (48x48 viewBox): polyline
 * `M11 39V13L24 27L37 13V39` with a dot at (24, 28.5), gradient stroke.
 * Shared by the Login and Home screens (logo block + headers).
 */
@Composable
fun MLogo(
    logoSize: Dp,
    color: Color = MaterialTheme.colorScheme.primaryContainer,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(logoSize)) {
        val s = size.width / 48f
        val path = Path().apply {
            moveTo(11f * s, 39f * s)
            lineTo(11f * s, 13f * s)
            lineTo(24f * s, 27f * s)
            lineTo(37f * s, 13f * s)
            lineTo(37f * s, 39f * s)
        }
        drawPath(
            path = path,
            brush = Brush.linearGradient(
                colors = listOf(color, color.copy(alpha = 0.55f)),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            ),
            style = Stroke(width = 6.5f * s, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawCircle(
            color = color,
            radius = 2.6f * s,
            center = Offset(24f * s, 28.5f * s),
        )
    }
}
