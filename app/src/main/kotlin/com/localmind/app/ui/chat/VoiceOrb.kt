package com.localmind.app.ui.chat

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.app.voice.TalkState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.flow.StateFlow

private const val BARS = 56

/** What moves the bars. It is changed with each frame and read while drawing only. */
private class Motion {
    val bars = FloatArray(BARS)
    var level = 0f
    var turn = 0f
    var word = 0f
    var lastWord = 0
}

/**
 * Shows what a spoken conversation is doing: the bars follow the voice of the user while it listens, jump with each word that the
 * phone speaks, and a light goes around while the model thinks.
 */
@Composable
internal fun VoiceOrb(state: TalkState, level: StateFlow<Float>, words: StateFlow<Int>) {
    val colors = MaterialTheme.colorScheme
    val now by rememberUpdatedState(state)
    val motion = remember { Motion() }
    val frame = remember { mutableStateOf(0L) }
    val context = LocalContext.current
    // Whoever has switched off animations in Android gets a still picture that only changes its color.
    val still = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    if (!still && state !is TalkState.Paused) LaunchedEffect(Unit) {
        motion.lastWord = words.value
        var before = 0L
        while (true) withFrameNanos { time ->
            val seconds = if (before == 0L) 0f else ((time - before) / 1e9f).coerceAtMost(0.1f)
            before = time
            motion.move(now, level.value, words.value, seconds)
            frame.value = time
        }
    }
    val main by animateColorAsState(
        when (state) {
            is TalkState.Listening -> colors.primary
            is TalkState.Speaking -> colors.tertiary
            is TalkState.Asking -> colors.error
            else -> colors.outline
        }, tween(400), label = "color",
    )
    val on = when (state) {
        is TalkState.Listening -> colors.onPrimary
        is TalkState.Speaking -> colors.onTertiary
        is TalkState.Asking -> colors.onError
        else -> colors.surface
    }
    Box(Modifier.size(280.dp), Alignment.Center) {
        Canvas(Modifier.size(280.dp)) {
            frame.value // draws again with each frame, without composing anything
            val paused = state is TalkState.Paused
            val radius = size.minDimension * 0.25f * (1f + motion.level * 0.12f)
            drawCircle(Brush.radialGradient(listOf(main.copy(alpha = 0.32f + motion.level * 0.3f), main.copy(alpha = 0f)), center, radius * 1.9f), radius * 1.9f)
            if (!paused) for (i in 0 until BARS) {
                val angle = (i.toFloat() / BARS * 2 * PI - PI / 2).toFloat()
                val length = 3.dp.toPx() + motion.bars[i] * size.minDimension * 0.17f
                val from = radius + 9.dp.toPx()
                val direction = Offset(cos(angle), sin(angle))
                drawLine(lerp(main.copy(alpha = 0.45f), main, motion.bars[i].coerceIn(0f, 1f)), center + direction * from, center + direction * (from + length), 3.5.dp.toPx(), StrokeCap.Round)
            }
            drawCircle(main, radius)
        }
        val icon = when (state) {
            is TalkState.Listening, is TalkState.Paused -> R.drawable.ic_mic
            is TalkState.Asking -> R.drawable.ic_lock
            else -> R.drawable.ic_graphic_eq
        }
        Icon(painterResource(icon), null, Modifier.size(48.dp), tint = on)
    }
}

private fun Motion.move(state: TalkState, loud: Float, words: Int, seconds: Float) {
    turn += seconds
    if (words != lastWord) word = 1f
    lastWord = words
    word *= exp(-5f * seconds)
    val wanted = when (state) {
        is TalkState.Listening -> loud
        is TalkState.Speaking -> 0.25f + word * 0.6f
        is TalkState.Asking -> 0.25f + 0.15f * sin(turn * 4f)
        else -> 0f
    }
    level += (wanted - level) * (1f - exp(-14f * seconds))
    for (i in bars.indices) {
        val place = i.toFloat() / bars.size
        val height = if (state is TalkState.Thinking) {
            // A light with a tail that goes around once in 1.6 seconds.
            val behind = ((turn / 1.6f - place) % 1f + 1f) % 1f
            (1f - behind * 2.6f).coerceAtLeast(0f) * 0.55f
        } else {
            val wave = abs(sin(place * 6f * PI.toFloat() + turn * 3.1f) * 0.6f + sin(place * 14f * PI.toFloat() - turn * 4.7f) * 0.4f)
            0.04f + level * (0.25f + 0.75f * wave)
        }
        bars[i] += (height - bars[i]) * (1f - exp(-18f * seconds))
    }
}
