package com.localmind.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookupTest {
    @Test
    fun `facts are looked up`() {
        for (text in listOf(
            "How many people live in Paris?", "What is the newest iPhone?", "Who is the president of France right now?", "Who won the last World Cup?", "Hey, can you tell me how tall is Mount Everest?",
            "How much does a Redmi Note 15 Pro cost?", "What happened in the news today?", "Tell me the latest news", "When was the Eiffel Tower built?", "كم عدد سكان القاهرة؟", "ما هو أحدث ايفون؟", "من فاز بكأس العالم؟",
        )) assertTrue(text, asksForFact(text))
    }

    @Test
    fun `what is about the user, the phone or the conversation is left to the model`() {
        for (text in listOf(
            "And how many people live there?", "What is my name?", "What time is it?", "What is the date?", "What is 12 plus 30?", "How old are you?", "What is on my calendar today?", "Which alarms are set?",
            "How much is it?", "Write an email to Sara", "Set a timer for 5 minutes", "What do you think, tea or coffee?", "كيف حالك؟", "كم الساعة؟", "What did he say?",
        )) assertFalse(text, asksForFact(text))
    }

    @Test
    fun `small talk is not searched for`() {
        for (text in listOf("Hi, how are you?", "Tell me a joke.", "Tell me a very short story about a cat.", "I'm a bit tired today.", "Thanks, that was nice!", "What do you think, tea or coffee?", "Hello!", "كيف حالك؟", "احكي لي نكتة"))
            assertTrue(text, needsNoSearch(text))
        for (text in listOf("Search for a story about a cat", "How many people live in Paris?", "What about London?", "Is it going to rain?", "Tell me the latest news story", "Look up a joke")) assertFalse(text, needsNoSearch(text))
    }

    @Test
    fun `the search has the question without its politeness`() {
        assertEquals("{\"query\":\"How tall is Mount Everest\",\"count\":3}", searchFor("Hey, How tall is Mount Everest?", 3).arguments)
    }

    @Test
    fun `a talk reads only the beginning of what was found`() {
        val found = "Paris\nhttps://insee.fr\n2,048,472 people\n\nIf the answer is not here, read the page that fits best, or search once more with other words.\n\n[Searched with X, 3.0 KB of internet]"
        assertEquals("Paris\nhttps://insee.fr\n2,048,472 people\n\nAnswer now from this, in your own spoken words.", briefResult(found, 1_200))
        assertTrue(briefResult("a".repeat(5_000), 1_200).length < 1_300)
    }
}
