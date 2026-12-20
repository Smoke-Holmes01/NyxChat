package io.nyxchat.android

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.random.Random

private data class Star(val y: Float, val brightness: Float, val speed: Float)

// Distribute starting phases even when only the first few particles are visible.
private val stars = Random(17).let { random ->
    List(22) { Star(.12f + .76f * random.nextFloat(), .58f + .42f * random.nextFloat(), .92f + .16f * random.nextFloat()) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NyxSlider(
    value: Float, onValueChange: (Float) -> Unit, valueRange: ClosedFloatingPointRange<Float>,
    steps: Int, enabled: Boolean = true, onValueChangeFinished: (() -> Unit)? = null,
) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = .11f)
    val slider = remember(steps, valueRange) { SliderState(value, steps, valueRange) }
    slider.value = value
    val interactions = remember { MutableInteractionSource() }
    val dragging by interactions.collectIsDraggedAsState()
    val pressing by interactions.collectIsPressedAsState()
    val energy = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
    val glow by animateFloatAsState(if (dragging || pressing) 1f else 0f, tween(170), label = "滑块光晕")
    // Read the clock only during drawing. One period contains ten sweeps and a
    // whole number of trips per particle, so neither layer jumps on wraparound.
    val clock = if (enabled) rememberInfiniteTransition(label = "星尘").animateFloat(
        0f, 1f, infiniteRepeatable(tween(24000, easing = LinearEasing)), label = "光带"
    ) else null
    Slider(
        interactionSource = interactions, state = slider, onValueChange = onValueChange,
        enabled = enabled, onValueChangeFinished = onValueChangeFinished,
        modifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else .45f),
        thumb = {
            Box(Modifier.size(26.dp).graphicsLayer {
                scaleX = 1f + .12f * glow
                scaleY = scaleX
            }.shadow(4.dp, CircleShape).background(Color.White, CircleShape))
        },
        track = {
            Spacer(Modifier.fillMaxWidth().height(24.dp).drawWithCache {
                val r = size.height / 2
                val end = size.width * energy
                val corner = CornerRadius(r)
                val full = Size(size.width + 2*r, size.height)
                val origin = Offset(-r, 0f)
                val path = Path().apply { addRoundRect(RoundRect(Rect(origin, full), corner)) }
                val gradient = Brush.horizontalGradient(
                    0f to Color(0xFF4338AC), .32f to Color(0xFF712DE0),
                    .66f to Color(0xFF983CEB), 1f to Color(0xFFC084FC),
                    startX = -r, endX = end
                )
                val width = (end + r).coerceAtLeast(size.width * .25f)
                val sweep = Brush.linearGradient(listOf(Color.Transparent, Color.White, Color.Transparent),
                    Offset(-width * .38f, 0f), Offset(width * .38f, r))
                val count = (energy * stars.size).roundToInt()
                val speed = energy.coerceAtLeast(.175f) * 16f
                val violet = Color(0xFFAD5AFB)
                val dot = 1.6.dp.toPx()
                val halo = 5.dp.toPx()
                val dust = Brush.radialGradient(listOf(Color(0xFFF8E4FF), Color.Transparent), Offset.Zero, halo)
                val rtl = layoutDirection == LayoutDirection.Rtl
                onDrawBehind {
                    val time = clock?.value ?: 0f
                    scale(if (rtl) -1f else 1f, 1f) {
                        for (i in 1..5) {
                            val pad = i * 1.4.dp.toPx()
                            drawRoundRect(violet, origin - Offset(pad, pad),
                                Size(full.width + 2*pad, full.height + 2*pad), CornerRadius(r + pad),
                                alpha = (.065f * energy + .035f * glow) * (6-i) / 5)
                        }
                        drawRoundRect(track, origin, full, corner)
                        clipPath(path) {
                            // A faint glint remains visible in the unfilled default position.
                            val x = (if (energy == 0f) size.width else end)
                            val center = x + width * .42f - (x + width * .84f) * ((time * 10f) % 1f)
                            clipRect(-r, 0f, x, size.height) {
                                if (energy > 0f) drawRect(gradient, origin, full)
                                translate(center) {
                                    drawRect(sweep, Offset(-width/2, 0f), Size(width, size.height),
                                        alpha = .22f + .19f * energy)
                                }
                                repeat(count) { i ->
                                    val star = stars[i]
                                    val phase = (time * (speed * star.speed).roundToInt() + (i + 1) * .618034f) % 1f
                                    val alpha = star.brightness * (.65f + .35f * energy) *
                                        (minOf(phase, 1f - phase) / .06f).coerceAtMost(1f)
                                    translate(end * (1f - phase), size.height * star.y) {
                                        drawCircle(dust, halo, Offset.Zero, alpha * .65f)
                                        drawCircle(Color.White, dot * star.brightness, Offset.Zero, alpha)
                                    }
                                }
                            }
                            if (steps in 1..5) for (i in 1..steps) {
                                drawCircle(Color.White, dot, Offset(size.width * i / (steps + 1), r), alpha = .55f)
                            }
                        }
                    }
                }
            })
        }
    )
}
