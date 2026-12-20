package com.videocompressor.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class Mood { Idle, Working, Happy, Sad }

private val Brown = Color(0xFF8B5A2B)
private val EarInner = Color(0xFFE8A9A0)
private val Muzzle = Color(0xFFF3D9B8)
private val Dark = Color(0xFF2A1A0F)
private val Cheek = Color(0xFFF4A6A0)

/**
 * The bear. Same artwork as the launcher icon, drawn in code so it can blink,
 * bounce while working, squint when happy and droop when something went wrong.
 */
@Composable
fun BearMascot(mood: Mood, modifier: Modifier = Modifier, size: Dp = 140.dp) {
    val t = rememberInfiniteTransition(label = "bear")
    val bounce by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(650, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "bounce",
    )
    val blink by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            keyframes {
                durationMillis = 3600
                0f at 0
                0f at 3300
                1f at 3400
                0f at 3500
            },
        ),
        label = "blink",
    )

    Canvas(modifier.size(size)) {
        // Artwork coordinates are in a 108 unit square; the bear lives in roughly 26..82.
        val k = this.size.minDimension / 56f
        val dy = when (mood) {
            Mood.Working -> -3f * bounce
            Mood.Happy -> -1.5f * bounce
            else -> 0f
        }
        fun px(x: Float) = (x - 26f) * k
        fun py(y: Float) = (y - 26f + dy) * k
        fun disc(cx: Float, cy: Float, r: Float, c: Color) = drawCircle(c, r * k, Offset(px(cx), py(cy)))

        // ears, head, muzzle, cheeks
        disc(38f, 38f, 7.5f, Brown); disc(70f, 38f, 7.5f, Brown)
        disc(38f, 38f, 4f, EarInner); disc(70f, 38f, 4f, EarInner)
        disc(54f, 57f, 22f, Brown)
        disc(54f, 64f, 9.5f, Muzzle)
        disc(40f, 62f, 3.6f, Cheek.copy(alpha = 0.6f)); disc(68f, 62f, 3.6f, Cheek.copy(alpha = 0.6f))

        // eyes
        val open = 1f - (if (mood == Mood.Idle || mood == Mood.Sad) blink else 0f)
        for (cx in listOf(46.5f, 61.5f)) {
            if (mood == Mood.Happy) {
                drawArc(
                    color = Dark, startAngle = 180f, sweepAngle = 180f, useCenter = false,
                    topLeft = Offset(px(cx - 2.4f), py(53f - 0.6f)), size = Size(4.8f * k, 4.8f * k),
                    style = Stroke(width = 1.3f * k, cap = StrokeCap.Round),
                )
            } else {
                drawOval(
                    Dark, Offset(px(cx - 2.4f), py(53f - 2.4f * open)), Size(4.8f * k, 4.8f * k * open),
                )
                if (open > 0.5f) disc(cx + 0.8f, 52.2f, 0.8f, Color.White)
            }
        }
        if (mood == Mood.Sad) {
            for ((cx, dir) in listOf(46.5f to 1f, 61.5f to -1f)) {
                drawLine(
                    Dark, Offset(px(cx - 3f * dir), py(48.2f)), Offset(px(cx + 3f * dir), py(49.6f - 1.4f)),
                    strokeWidth = 1f * k, cap = StrokeCap.Round,
                )
            }
        }

        // nose and mouth
        disc(54f, 60.5f, 3.2f, Dark)
        val line = Stroke(width = 1.1f * k, cap = StrokeCap.Round)
        drawLine(Dark, Offset(px(54f), py(63.5f)), Offset(px(54f), py(66f)), strokeWidth = 1.1f * k, cap = StrokeCap.Round)
        when (mood) {
            Mood.Working -> drawOval(Dark, Offset(px(52.6f), py(66.2f)), Size(2.8f * k, 3.2f * k))
            Mood.Sad -> drawPath(
                Path().apply {
                    moveTo(px(50.8f), py(68.6f))
                    quadraticTo(px(54f), py(65.4f), px(57.2f), py(68.6f))
                },
                Dark, style = line,
            )
            else -> drawPath(
                Path().apply {
                    moveTo(px(50.8f), py(66.5f))
                    quadraticTo(px(54f), py(if (mood == Mood.Happy) 70.6f else 69.8f), px(57.2f), py(66.5f))
                },
                Dark, style = line,
            )
        }
        if (mood == Mood.Working && bounce > 0.5f) {
            disc(73f, 46f, 1.6f, Color(0xFF8EC8F5)) // a little sweat drop: working hard
        }
    }
}
