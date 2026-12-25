package com.localmind.app.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class WebSourcesTest {
    private fun WebSource.reads(json: String) = read(Json.parseToJsonElement(json), "en")

    @Test
    fun `reads the answers of all sources`() {
        assertEquals(listOf(WebHit("NASA", "https://nasa.gov/a", "Holes")), WebSource.MWMBL.reads("""{"results":[{"url":"https://nasa.gov/a","title":"NASA","content":"Holes"}]}"""))
        assertEquals(
            listOf(WebHit("Black hole", "https://en.wikipedia.org/wiki/Black_hole", "A black hole is"), WebHit("Hole", "https://en.wikipedia.org/wiki/Hole", "")),
            WebSource.WIKIPEDIA.reads("""{"query":{"pages":{"7":{"title":"Hole","index":2},"9":{"title":"Black hole","index":1,"extract":"A black hole is"}}}}"""),
        )
        assertEquals(listOf(WebHit("a/b", "https://github.com/a/b", "")), WebSource.GITHUB.reads("""{"items":[{"full_name":"a/b","html_url":"https://github.com/a/b","description":null}]}"""))
        for (source in WebSource.entries) assertEquals(emptyList<WebHit>(), source.reads("""{"error":"x"}"""))
    }

    @Test
    fun `joins the same page, puts the best first and leaves out what does not fit`() {
        val found = mapOf(
            WebSource.MWMBL to listOf(WebHit("Something else", "https://x.org", "about cooking"), WebHit("Black holes", "http://www.nasa.gov/holes/", "short"), WebHit("Black hole", "https://b.org", "")),
            WebSource.WIKIPEDIA to listOf(WebHit("Black holes", "https://nasa.gov/holes?utm_source=a", "a longer text")),
            WebSource.GITHUB to listOf(WebHit("Black paint", "https://doi.org/1", "")),
        )
        val hits = merged("What is a black hole?", found, 5)
        assertEquals(listOf("https://nasa.gov/holes?utm_source=a", "https://b.org"), hits.map { it.url })
        assertEquals("a longer text", hits.first().text)
        assertEquals(1, merged("black hole", found, 1).size)
        assertTrue(merged("black hole", mapOf(WebSource.MWMBL to listOf(WebHit("black hole", "javascript:alert(1)", ""))), 5).isEmpty())
    }

    @Test
    fun `knows a page about the question by its title and address`() {
        assertTrue(WebHit("Leaving the editor", "https://x.org/how-to-exit-vim", "").isAbout("how to exit vim"))
        assertTrue(WebHit("من هو مؤسس شركة أبل", "https://x.org/1", "").isAbout("من هو مؤسس شركة ابل"))
        assertTrue(WebHit("", "https://x.org/%D8%B9%D8%A7%D8%B5%D9%85%D8%A9", "").isAbout("عاصمة"))
        assertFalse(WebHit("Read a file", "https://x.org/python", "json").isAbout("python read json file"))
        assertFalse(WebHit("100% wrong", "https://x.org/%zz", "").isAbout("vim"))
    }

    @Test
    fun `finds the passage that answers`() {
        val filler = List(40) { "Vim is an editor that many people like, and this is line $it of a long page about it." }
        val page = (filler + "Exit" + "To exit vim, press Esc and type :q! and Enter. To save before you exit vim, type :wq and Enter." + filler).joinToString("\n")
        val found = passage("how to exit vim", page, 600)
        assertTrue(found, ":q!" in found && found.length <= 600)
        assertEquals("", passage("black holes", "Nothing here\nabout that", 600))
        assertEquals("", passage("black holes", "", 600))
        assertTrue(passage("needle", "x ".repeat(5_000) + "needle", 600).endsWith("needle"))
    }

    @Test
    fun `reads You com, and sees when it refuses`() {
        fun answer(text: String, error: Boolean = false) = Json.parseToJsonElement("""{"result":{"content":[{"type":"text","text":${JsonPrimitive(text)}}],"isError":$error}}""")
        val hits = youHits(answer("""{"results":{"web":[{"title":"Vim","url":"https://v.org","description":"d","snippets":["Type :q to exit"]},{"title":"B","url":"https://b.org","description":"only this"}]}}"""), "exit vim", 600)
        assertEquals(listOf(WebHit("Vim", "https://v.org", "Type :q to exit"), WebHit("B", "https://b.org", "only this")), hits)
        assertEquals(null, youHits(answer("Error: Rate limited", error = true), "exit vim", 600))
    }

    @Test
    fun `asks the Wikipedia of the language of the question`() {
        assertEquals("ar", wikipediaLanguage("كأس العالم 2026", Locale.ENGLISH))
        assertEquals("en", wikipediaLanguage("black hole", Locale.forLanguageTag("ar-EG")))
        assertEquals("de", wikipediaLanguage("schwarzes Loch", Locale.GERMANY))
        assertEquals("ja", wikipediaLanguage("ブラックホール", Locale.ENGLISH))
        assertEquals("en", wikipediaLanguage("42", Locale.GERMANY))
    }

    @Test
    fun `answers of search servers are read`() {
        assertEquals(listOf("https://a.example"), hitsIn("""{"query":"x","results":[{"title":"A","url":"https://a.example","content":"Text"}]}""").map { it.url })
        val hits = hitsIn("Detailed Results:\n\nTitle: One\nURL: https://1.example\nContent: First\nmore\n\nTitle: Two\nURL: https://2.example\nContent: Second")
        assertEquals(listOf("One", "Two"), hits.map { it.title })
        assertEquals("First\nmore", hits[0].text)
        assertTrue(hitsIn("""{"results":[]}""").isEmpty())
        assertEquals("Just words", hitsIn("Just words").single().text)
    }
}
