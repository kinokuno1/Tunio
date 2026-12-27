package ch.tunio.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.sin

// "Phantom" layouts: grey shapes in the layout of what's coming, with a light sweeping across them, instead of a spinner.

/** The light sweeping across a placeholder (put it after clip, so it stays inside the shape). */
fun Modifier.shimmer(): Modifier = composed {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-0.6f, 1.6f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "x")
    drawWithContent {
        drawContent()
        val w = max(size.width, 120f)
        drawRect(
            Brush.linearGradient(
                listOf(Color.Transparent, Color.White.copy(alpha = 0.14f), Color.Transparent),
                start = Offset(x * w - w * 0.35f, 0f), end = Offset(x * w + w * 0.35f, 0f),
            ),
        )
    }
}

/** Gently fades in and out: for a button whose action is on its way (instead of a spinner inside it). */
fun Modifier.pulse(): Modifier = composed {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
    graphicsLayer { alpha = a }
}

/** One grey shape. */
@Composable
fun SkeletonBar(modifier: Modifier = Modifier, height: Dp = 12.dp, corner: Dp = 6.dp) {
    Box(modifier.height(height).clip(RoundedCornerShape(corner)).background(Color.White.copy(alpha = 0.08f)).shimmer())
}

private val titleWidths = listOf(170, 120, 205, 145, 185, 110, 160)
private val subWidths = listOf(90, 120, 70, 105, 80, 115, 95)

/** The shape of a song row: cover, title, artist. */
@Composable
fun SkeletonTrackRow(seed: Int = 0, cover: Dp = 48.dp, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).graphicsLayer { alpha = 1f - seed * 0.08f },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SkeletonBar(Modifier.size(cover), height = cover, corner = 6.dp)
        Spacer(Modifier.width(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SkeletonBar(Modifier.width(titleWidths[seed % 7].dp), height = 13.dp)
            SkeletonBar(Modifier.width(subWidths[seed % 7].dp), height = 10.dp)
        }
    }
}

/** The shape of lyrics: lines of different lengths. */
@Composable
fun LyricsSkeleton(lineHeight: Dp = 22.dp) {
    val widths = listOf(0.82f, 0.62f, 0.9f, 0.55f, 0.76f, 0.6f, 0.86f, 0.48f)
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(lineHeight * 0.85f)) {
        widths.forEachIndexed { i, w ->
            SkeletonBar(Modifier.fillMaxWidth(w).graphicsLayer { alpha = if (i == 0) 1f else 0.9f - i * 0.08f }, height = lineHeight, corner = lineHeight / 3)
        }
    }
}

/** Three dots bouncing in turn: for short waits, instead of a spinner. */
@Composable
fun LoadingDots(size: Dp = 7.dp, color: Color = Color.White) {
    val t = rememberInfiniteTransition(label = "dots")
    val phase by t.animateFloat(0f, (2 * Math.PI).toFloat(), infiniteRepeatable(tween(1050, easing = LinearEasing)), label = "p")
    Row(Modifier.height(size * 2.2f), horizontalArrangement = Arrangement.spacedBy(size * 0.7f), verticalAlignment = Alignment.Bottom) {
        for (i in 0 until 3) {
            Box(
                Modifier
                    .graphicsLayer {
                        val s = max(0f, sin(phase - i * 0.9f))
                        translationY = -s * size.toPx() * 0.9f
                        alpha = 0.45f + 0.55f * s
                    }
                    .size(size).clip(CircleShape).background(color),
            )
        }
    }
}

/** Light messages that change every few seconds while a song gets ready. */
val songWaitingLines = listOf("Finding the song…", "Tuning the strings…", "Warming up the speakers…", "Dusting off the vinyl…", "Almost there…")
