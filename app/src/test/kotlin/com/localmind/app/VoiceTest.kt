package com.localmind.app

import com.localmind.app.voice.spokenParts
import com.localmind.app.voice.spokenText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    @Test
    fun `signs of Markdown are not read`() = assertEquals(
        "Title\nThis is bold and code, see the site.\nfirst\nsecond",
        spokenText("# Title\n\nThis is **bold** and `code`, see [the site](https://x.y).\n\n- first\n- second\n\n```kotlin\nval x = 1\n```"),
    )

    @Test
    fun `long texts are cut at sentences`() {
        val text = "This is a sentence. ".repeat(30).trim()
        val parts = spokenParts(text, 100)
        assertEquals(text, parts.joinToString(""))
        assertTrue(parts.all { it.length <= 100 && it.endsWith(".") })
        assertEquals(3, spokenParts("a".repeat(250), 100).size)
    }
}
