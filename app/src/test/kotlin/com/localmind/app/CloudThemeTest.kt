package com.localmind.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.localmind.app.ui.theme.DarkColors
import com.localmind.app.ui.theme.LightColors
import com.localmind.app.ui.theme.forCloud
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudThemeTest {
    private fun contrast(a: Color, b: Color): Float = listOf(a.luminance(), b.luminance()).sorted().let { (dark, light) -> (light + 0.05f) / (dark + 0.05f) }

    @Test
    fun `the colours of the cloud are others and stay readable`() {
        for (colors in listOf(LightColors, DarkColors)) {
            val cloud = colors.forCloud()
            assertNotEquals(colors.primary, cloud.primary)
            for ((text, ground) in listOf(cloud.onPrimary to cloud.primary, cloud.onSurface to cloud.surface, cloud.onSurfaceVariant to cloud.surface, cloud.onPrimaryContainer to cloud.primaryContainer, cloud.primary to cloud.surface)) {
                assertTrue("${contrast(text, ground)}", contrast(text, ground) >= 4.4f)
            }
            assertTrue(cloud.primary.blue > cloud.primary.green)
        }
    }
}
