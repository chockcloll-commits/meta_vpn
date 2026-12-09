package com.meta.vpn.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meta.vpn.ui.MLogo

/**
 * Branded splash (SPEC §2.1, www #splash): mint gradient, glowing
 * M-logo (white, 96dp, pop-in) with two expanding rings, title
 * `Meta VPN` (28sp bold, white), subtitle
 * `اینترنت آزاد، امن و پرسرعت`, three bouncing dots. Shown by the
 * NavHost splash route while startup runs, then removed entirely.
 *
 * GREEN-BAND NOTE (2026-12-09): the previous placeholder was a flat
 * mint surface with a bare "Meta VPN" text (near-white in dark theme)
 * and a spinner — no M logo at all. It was the only Compose element
 * rendering "Meta VPN" text on mint, i.e. half of what the broken
 * green band on the login screen showed; this version matches the real
 * splash (logo + title + subtitle + dots) so the system-splash →
 * Compose handoff is seamless and nothing text-only on mint survives.
 */
@Composable
fun SplashPlaceholder() {
    val container = MaterialTheme.colorScheme.primaryContainer
    val gradient = Brush.linearGradient(
        colors = listOf(
            container,
            container.mixWithBlack(0.28f),
            container.mixWithBlack(0.45f),
        ),
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(gradient),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // Logo block: soft glow + two expanding rings + white M.
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(220.dp)) {
                Box(
                    modifier = Modifier
                        .size(220.dp)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.22f),
                                    Color.White.copy(alpha = 0f),
                                ),
                            ),
                            CircleShape,
                        ),
                )
                SplashRing(delayMillis = 0)
                SplashRing(delayMillis = 600)
                MLogo(logoSize = 96.dp, color = Color.White)
            }
            Spacer(Modifier.height(22.dp))
            Text(
                text = "Meta VPN",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "اینترنت آزاد، امن و پرسرعت",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.8f),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SplashDot(delayMillis = 0)
                SplashDot(delayMillis = 150)
                SplashDot(delayMillis = 300)
            }
        }
    }
}

/** One expanding ring (132dp → 1.9×, 2 s loop), staggered by [delayMillis]. */
@Composable
private fun SplashRing(delayMillis: Int) {
    val transition = rememberInfiniteTransition(label = "splash-ring-$delayMillis")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(2000, delayMillis = delayMillis, easing = LinearEasing),
            RepeatMode.Restart,
        ),
        label = "splash-ring-progress",
    )
    Box(
        modifier = Modifier
            .size(132.dp)
            .graphicsLayer(scaleX = 0.7f + 1.2f * progress, scaleY = 0.7f + 1.2f * progress)
            .alpha(0.7f * (1f - progress))
            .border(2.dp, Color.White.copy(alpha = 0.5f), CircleShape),
    )
}

/** One bouncing dot (1.2 s loop, -5dp lift at 40%), staggered by [delayMillis]. */
@Composable
private fun SplashDot(delayMillis: Int) {
    val transition = rememberInfiniteTransition(label = "splash-dot-$delayMillis")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(1200, delayMillis = delayMillis, easing = LinearEasing),
            RepeatMode.Restart,
        ),
        label = "splash-dot-progress",
    )
    // www keyframes: 0/80/100% at rest (opacity .45), 40% lifted (opacity 1).
    val lifted = progress in 0.3f..0.5f
    val alpha = if (lifted) 1f else 0.45f
    val offsetY = if (lifted) -5f else 0f
    Box(
        modifier = Modifier
            .size(8.dp)
            .offset(y = offsetY.dp)
            .alpha(alpha)
            .background(Color.White.copy(alpha = 0.9f), CircleShape),
    )
}

/** Mix this colour toward black by [fraction] (CSS color-mix with #000). */
private fun Color.mixWithBlack(fraction: Float): Color {
    val t = fraction.coerceIn(0f, 1f)
    return Color(red = red * (1f - t), green = green * (1f - t), blue = blue * (1f - t), alpha = alpha)
}
