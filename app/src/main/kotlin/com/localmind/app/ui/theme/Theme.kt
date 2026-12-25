package com.localmind.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun LocalMindTheme(
    dark: Boolean,
    amoled: Boolean,
    dynamicColor: Boolean,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val chosen = when {
        dynamicColor && dark -> dynamicDarkColorScheme(context)
        dynamicColor -> dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    MaterialExpressiveTheme(
        colorScheme = if (dark && amoled) chosen.onBlack() else chosen,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}

private fun hueOf(color: Color): Float = color.convert(ColorSpaces.Oklab).let { Math.toDegrees(atan2(it.blue, it.green).toDouble()).toFloat() }

/** The shorter way from one hue to the other, in degrees. */
private fun turn(from: Float, to: Float): Float = ((to - from) % 360 + 540) % 360 - 180

private fun Color.turnedBy(degrees: Float): Color {
    val (lightness, a, b) = convert(ColorSpaces.Oklab)
    val angle = Math.toRadians(degrees.toDouble())
    val (cos, sin) = cos(angle).toFloat() to sin(angle).toFloat()
    return Color(lightness, a * cos - b * sin, a * sin + b * cos, alpha, ColorSpaces.Oklab).convert(ColorSpaces.Srgb)
}

/** Black behind everything; containers are darkened a little and still stand out from it. */
private fun ColorScheme.onBlack() = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = lerp(surfaceContainerLow, Color.Black, 0.25f),
    surfaceContainer = lerp(surfaceContainer, Color.Black, 0.25f),
    surfaceContainerHigh = lerp(surfaceContainerHigh, Color.Black, 0.25f),
    surfaceContainerHighest = lerp(surfaceContainerHighest, Color.Black, 0.25f),
)
