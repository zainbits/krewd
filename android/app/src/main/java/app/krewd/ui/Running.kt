package app.krewd.ui

import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/*
 * What a running step looks like: its icon breathes in the theme's colour, its line has a band of light sweeping
 * across it, and a timer counts how long it has run. Everything moves in the draw phase only (the animated values are
 * read inside draw lambdas), so a frame redraws a few pixels and recomposes nothing; only the timer's text changes,
 * once a second. With the phone's "Remove animations" on, the icon holds its glow and the line stays still.
 */

/** The phone's "Remove animations" (animator duration scale 0), read once per screen. */
@Composable
internal fun animationsOff(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

private val STILL = object : State<Float> { override val value = 0.6f }

/** 0 to 1 and back, 1.8 s a breath. */
@Composable
private fun breath(): State<Float> {
    if (animationsOff()) return STILL
    return rememberInfiniteTransition(label = "breath")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
}

private val TILE = RoundedCornerShape(9.dp)

/** The 28 dp tile at the head of a work row or edit card; while [running], it breathes in the theme's colour. */
@Composable
internal fun GlyphTile(running: Boolean, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    if (!running) {
        Box(Modifier.size(28.dp).clip(TILE).background(scheme.surfaceContainerHighest), contentAlignment = Alignment.Center) { content() }
        return
    }
    val base = scheme.surfaceContainerHighest
    val full = scheme.primary.copy(alpha = 0.26f).compositeOver(base)
    val ring = scheme.primary
    val t = breath()
    Box(
        Modifier.size(28.dp).drawBehind {
            val k = t.value
            val radius = 9.dp.toPx()
            val spread = 3.dp.toPx()
            drawRoundRect(
                ring.copy(alpha = 0.14f * k),
                topLeft = Offset(-spread, -spread),
                size = Size(size.width + 2 * spread, size.height + 2 * spread),
                cornerRadius = CornerRadius(radius + spread),
            )
            drawRoundRect(lerp(base, full, k), cornerRadius = CornerRadius(radius))
        },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** A small icon's alpha while its step runs (the steps list): breathes with the tiles. */
@Composable
internal fun Modifier.breathingAlpha(on: Boolean): Modifier {
    if (!on) return this
    val t = breath()
    return graphicsLayer { alpha = 1f - 0.6f * t.value }
}

/**
 * A band of light sweeps across the content (a running step's line) every 2 s. The band is drawn over the text
 * only (SrcAtop in its own layer), lighter in both themes; its brush is made once per size.
 */
@Composable
internal fun Modifier.shimmer(on: Boolean): Modifier {
    if (!on || animationsOff()) return this
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val shine = Color.White.copy(alpha = if (dark) 0.85f else 0.7f)
    val sweep = rememberInfiniteTransition(label = "shimmer")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(2000, easing = LinearEasing)), label = "sweep")
    return graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithCache {
        val half = size.width * 0.25f
        val brush = Brush.horizontalGradient(0f to Color.Transparent, 0.5f to shine, 1f to Color.Transparent, startX = -half, endX = half)
        val band = Size(2 * half, size.height)
        onDrawWithContent {
            drawContent()
            // The band's middle goes from a quarter width before the start to a quarter width past the end.
            translate(left = -half + sweep.value * (size.width + 2 * half)) {
                drawRect(brush, topLeft = Offset(-half, 0f), size = band, blendMode = BlendMode.SrcAtop)
            }
        }
    }
}

/** How long a running step has taken, from [started] (the server's clock, epoch ms), counted once a second. */
@Composable
internal fun LiveTimer(started: Long?, modifier: Modifier = Modifier) {
    if (started == null) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(started) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000 - (now - started).mod(1000L))
        }
    }
    Text(
        elapsedText(now - started),
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/** 0s .. 59s, 1m 05s, 1h 02m. A clock behind the server's reads as 0s. */
internal fun elapsedText(ms: Long): String {
    val s = maxOf(0L, ms) / 1000
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m %02ds".format(s % 60)
        else -> "${s / 3600}h %02dm".format(s / 60 % 60)
    }
}
