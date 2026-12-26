package com.localmind.app.agent

import com.localmind.data.chat.ToolRecord
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageTest {
    @Test
    fun `counts calls and reads credits`() {
        val call = ToolRecord("1", "web_search", "Web search", result = "x\n\n[Searched with Tavily, 3 KB of internet]")
        assertEquals("In this chat\nWeb search (Tavily): 2", chatUsage(listOf(call, call)))
        assertEquals("Tavily\nPlan: 5 of 1000 credits used", tavilyCredits(Json.parseToJsonElement("""{"account":{"plan_usage":5,"plan_limit":1000}}""")))
    }
}
