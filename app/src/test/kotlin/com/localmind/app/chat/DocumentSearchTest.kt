package com.localmind.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentSearchTest {
    private val filler = List(60) { "Paragraph $it talks about the weather, the garden and what was for lunch on that day. ".repeat(6) }
    private val text = (filler.take(40) + "The warranty of the washing machines ends after 27 months." + filler.drop(40) + "رقم الضمان مكتوب على ظهر الجهاز").joinToString("\n\n")
    private val search = DocumentSearch(text)

    @Test
    fun `nothing is lost when a document is cut`() = assertEquals(text, search.parts.joinToString("") { it.text })

    @Test
    fun `the right part is found`() {
        assertTrue("27 months" in search.find("How long is the warranty of my washing machine?").first().text)
        assertTrue("ظهر" in search.find("أين الضمان؟").first().text)
        assertTrue(search.find("xylophone").isEmpty())
    }

    @Test
    fun `an excerpt has the beginning and the answer, and keeps to its size`() {
        val excerpt = search.excerpt("warranty washing machine", 4_000)
        assertTrue(excerpt.startsWith("Paragraph 0"))
        assertTrue("27 months" in excerpt)
        assertTrue("${excerpt.length}", excerpt.length < 4_100)
        assertTrue("[…]" in excerpt)
    }
}
