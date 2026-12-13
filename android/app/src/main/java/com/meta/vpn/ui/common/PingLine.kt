package com.meta.vpn.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meta.vpn.ui.home.formatPingLine
import com.meta.vpn.ui.home.pingBars

/**
 * Measured-ping line under a server name (Arshia's reference,
 * 2026-12-13): signal bars + `160ms` in the accent colour, Latin
 * digits, no «پینگ» word and no chip/pill background. Bars reflect
 * the measured value (see [pingBars]); callers only render this when
 * a real measurement exists — never a fake number.
 */
@Composable
fun PingLine(
    pingMs: Long,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 13.sp,
) {
    val color = MaterialTheme.colorScheme.primary
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SignalBars(filled = pingBars(pingMs))
        Spacer(Modifier.width(5.dp))
        Text(
            text = formatPingLine(pingMs),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = fontSize,
                fontWeight = FontWeight.SemiBold,
            ),
            color = color,
        )
    }
}

/** Four ascending bars; [filled] of them in accent, the rest faded. */
@Composable
private fun SignalBars(filled: Int) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier = Modifier.size(width = 18.dp, height = 12.dp)) {
        val barWidth = 3.dp.toPx()
        val gap = 2.dp.toPx()
        val heights = listOf(0.35f, 0.55f, 0.78f, 1f)
        heights.forEachIndexed { index, fraction ->
            val barHeight = size.height * fraction
            drawRoundRect(
                color = if (index < filled) color else color.copy(alpha = 0.25f),
                topLeft = Offset(
                    x = index * (barWidth + gap),
                    y = size.height - barHeight,
                ),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
            )
        }
    }
}
