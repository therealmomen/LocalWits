package com.localmind.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TalkTest {
    @Test
    fun `only a clear yes allows a tool`() {
        for (text in listOf("Yes", "yes please", "Yeah, sure", "OK", "نعم", "أيوه تمام")) assertEquals(text, true, isYes(text))
        for (text in listOf("No", "no, don't", "Stop", "لا", "yes no", "yes, no, wait, I do not want that at all")) assertEquals(text, false, isYes(text))
        for (text in listOf("", "What is the weather", "yes I was telling him about it yesterday evening")) assertEquals(text, null, isYes(text))
    }

    /** Lets a text grow by a few letters each time, as a model writes it. */
    private fun spoken(text: String): List<String> {
        val sentences = Sentences()
        return (1..text.length step 3).flatMap { sentences.next(text.take(it), complete = false) } + sentences.next(text, complete = true)
    }

    @Test
    fun `sentences are spoken as soon as they are complete, and only once`() {
        val sentences = Sentences()
        assertEquals(emptyList<String>(), sentences.next("It is sunny", complete = false))
        assertEquals(emptyList<String>(), sentences.next("It is sunny.", complete = false))
        assertEquals(listOf("It is sunny."), sentences.next("It is sunny. Take", complete = false))
        assertEquals(listOf("Take a hat!"), sentences.next("It is sunny. Take a hat!", complete = true))
        assertEquals(emptyList<String>(), sentences.next("It is sunny. Take a hat!", complete = true))
    }

    @Test
    fun `numbers and short forms do not end a sentence`() {
        assertEquals(listOf("It costs 3.50 euros at Dr. Samir."), spoken("It costs 3.50 euros at Dr. Samir."))
        assertEquals(listOf("هل تريد المزيد؟", "نعم."), spoken("هل تريد المزيد؟ نعم."))
    }

    @Test
    fun `code and marks are not spoken`() {
        assertEquals(listOf("Do this:", "Then it works."), spoken("Do **this**:\n```\nrm x. y\nls. z\n```\nThen it works."))
    }

    @Test
    fun `after a tool the text begins anew`() {
        val sentences = Sentences()
        assertEquals(listOf("Let me look."), sentences.next("Let me look. ", complete = false))
        assertEquals(emptyList<String>(), sentences.next("", complete = false))
        assertEquals(listOf("It is 19 degrees."), sentences.next("It is 19 degrees.", complete = true))
    }

    @Test
    fun `the phone does not take its own voice for the user`() {
        val spoken = "The weather in Cairo is sunny today, with nineteen degrees."
        assertTrue(isEcho("weather in cairo is", spoken))
        assertTrue("one word is too little to know", isEcho("hello", spoken))
        assertFalse(isEcho("stop", spoken))
        assertFalse(isEcho("no I meant Alexandria", spoken))
    }

    @Test
    fun `the user sees what keeps the model busy`() {
        fun reply(content: String, thinking: String, vararg calls: com.localmind.data.chat.ToolRecord) = com.localmind.app.chat.ActiveReply(
            1, 2, 4096, com.localmind.engine.GenerationUpdate(content, thinking, com.localmind.engine.GenerationStats()),
            if (calls.isEmpty()) emptyList() else listOf(com.localmind.data.chat.AgentStep("", "", calls.toList())),
        )
        fun call(name: String, arguments: String, state: com.localmind.data.chat.ToolRecord.State) = com.localmind.data.chat.ToolRecord("1", name, "Title", arguments, state)
        val running = com.localmind.data.chat.ToolRecord.State.RUNNING
        val done = com.localmind.data.chat.ToolRecord.State.DONE
        assertEquals(Doing.READING to "", doing(reply("", "")))
        assertEquals(Doing.THINKING to "", doing(reply("", "Hm")))
        assertEquals(Doing.WRITING to "", doing(reply("Paris", "Hm")))
        assertEquals(Doing.SEARCHING to "people in Paris", doing(reply("", "", call("web_search", "{\"query\":\"people in Paris\"}", running))))
        assertEquals(Doing.READING_PAGE to "insee.fr", doing(reply("", "", call("read_web_page", "{\"url\":\"https://insee.fr/a\"}", running))))
        assertEquals(Doing.USING_TOOL to "Title", doing(reply("", "", call("get_time", "broken", running))))
        assertEquals(Doing.READING_RESULT to "", doing(reply("", "", call("web_search", "{}", done))))
    }
}
