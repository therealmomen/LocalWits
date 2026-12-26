package com.localmind.app.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveDataTest {
    @Test
    fun `reads currencies, feeds and words`() {
        assertEquals("USD" to "EGP", currenciesIn("dollar to egp"))
        assertEquals(null, currenciesIn("how to boil an egg"))
        assertEquals("Cup final", headlines("<rss><item><title><![CDATA[Cup final]]></title><link>x</link></item>", emptyList()).single().title)
        assertEquals("serendipity", definedWord("What does serendipity mean?"))
    }

    @Test
    fun `reads the user's own feed`() {
        assertEquals("https://a.example/s?q=two+words", ownAddress("https://a.example/s?q={q}", "two words"))
        val hits = feedHits("<feed><entry><title>Kotlin news</title><link href=\"https://a.example/1\"/><summary>x</summary></entry></feed>")
        assertEquals("https://a.example/1", hits.single().url)
        assertEquals(emptyList<WebHit>(), aboutQuery(hits, "boil eggs"))
    }

    @Test
    fun `finds what to measure`() {
        assertEquals("Cairo", weatherPlace("what is the weather in Cairo today?"))
        assertEquals(null, weatherPlace("how to boil an egg"))
        assertEquals("bitcoin", coinIn("price of bitcoin"))
        assertEquals(null, coinIn("who invented bitcoin"))
    }
}
