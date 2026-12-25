package com.localmind.app.chat

import com.localmind.app.chat.DraftTokens.Fit
import com.localmind.data.chat.Attachment
import com.localmind.data.settings.ModelSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftTokensTest {
    private fun file(name: String) = Attachment(Attachment.Kind.DOCUMENT, name, name)

    private fun draft(vararg counts: TokenCount?, before: Int = 500, fixed: Int = 500, price: Double? = null) =
        DraftTokens(counts.withIndex().associate { (i, count) -> file("$i") to FileTokens(count) }, 4_096, before, fixed, price, cloud = false)

    @Test
    fun `pictures cost what the documentation of Claude says`() {
        assertEquals(64, imageTokens("claude-opus-5-6", 200, 200))
        assertEquals(1_296, imageTokens("claude-3-5-haiku-20241022", 1000, 1000))
        assertEquals(1_521, imageTokens("anthropic/claude-sonnet-4.5", 1092, 1092))
        assertEquals(1_568, imageTokens("claude-haiku-4-5-20251001", 1536, 1536))
        assertEquals(55 * 55, imageTokens("anthropic/claude-opus-4.7", 1536, 1536))
        assertEquals(1_568, imageTokens("claude-sonnet-4-20250514", 1536, 1536))
        assertNull(imageTokens("someone/else", 1000, 1000))
    }

    @Test
    fun `text is estimated by its letters`() {
        val english = "The quick brown fox jumps over the lazy dog and runs away. ".repeat(20)
        assertTrue(estimateTokens(english) in 220..330) // about 13 tokens a sentence
        assertTrue(estimateTokens("你好世界") in 3..5)
        assertEquals(0, estimateTokens(""))
    }

    @Test
    fun `a sum is only exact when all of it is`() {
        assertEquals(TokenCount(300, exact = false), draft(TokenCount(100, true), TokenCount(200, false)).total)
        assertEquals(TokenCount(300, exact = true), draft(TokenCount(100, true), TokenCount(200, true)).total)
        assertTrue(draft(TokenCount(100, true), null).incomplete)
        assertNull(draft(null).total)
    }

    @Test
    fun `it warns when the chat and the files do not fit`() {
        assertEquals(Fit.FITS, draft(TokenCount(1_000, true)).fit)
        assertEquals(Fit.LOSES_OLD_MESSAGES, draft(TokenCount(1_000, true), before = 3_000).fit)
        assertEquals(Fit.TOO_LARGE, draft(TokenCount(3_500, true)).fit)
    }

    @Test
    fun `the cost follows the price`() {
        val draft = draft(TokenCount(1_000, false), price = 2e-6)
        assertEquals(0.002, draft.cost(draft.total!!)!!, 1e-9)
        assertNull(draft(TokenCount(1_000, false)).cost(TokenCount(1, true)))
    }

    @Test
    fun `long documents say how much of them is sent`() {
        val long = "A sentence about something. ".repeat(1_000)
        val shown = showDocument("a.txt", long, "", 7_000)
        assertEquals(0.25f, shown.part, 0.05f)
        assertTrue("note=" in shown.text)
        val whole = showDocument("a.txt", "short", "", 7_000)
        assertEquals(1f, whole.part)
        assertFalse("note=" in whole.text)
    }

    @Test
    fun `an unloaded model has no more context than it was trained for`() {
        assertEquals(2_048, contextSizeOf(ModelSettings(contextSize = 8_192), 2_048))
        assertEquals(8_192, contextSizeOf(ModelSettings(contextSize = 8_192), 0))
    }
}
