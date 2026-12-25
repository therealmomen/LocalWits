package com.localmind.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSettingsTest {
    private val server = McpServer("ab", "Search", "https://example.com/mcp", tools = listOf(KnownTool("find")))

    @Test
    fun `only full freedom and chosen tools run without questions`() {
        val key = server.keyOf("find")
        val chosen = AgentSettings(alwaysAllowed = setOf(key))
        assertTrue(chosen.mayRunAtOnce(key))
        assertFalse(chosen.mayRunAtOnce("find"))
        assertFalse(chosen.copy(autonomy = Autonomy.ASK).mayRunAtOnce(key))
        assertTrue(AgentSettings(autonomy = Autonomy.FULL).mayRunAtOnce(key))
    }

    @Test
    fun `settings survive storage, and broken ones are the defaults`() {
        val settings = AgentSettings(Autonomy.ASK, 5, setOf("a"), setOf("b"), listOf(server), shizuku = true)
        assertEquals(settings, AgentSettings.fromJson(settings.toJson()))
        assertEquals(AgentSettings(), AgentSettings.fromJson("{broken"))
        assertEquals(AgentSettings(maxSteps = 3), AgentSettings.fromJson("""{"autonomy":"UNKNOWN","maxSteps":3,"new":1}"""))
    }

    @Test
    fun `a yes to one search from older versions does not count for good`() {
        val old = AgentSettings.fromJson("""{"alwaysAllowed":["web_search","read_web_page","server/find"]}""")
        assertEquals(setOf("server/find"), old.alwaysAllowed)
        val chosen = old.copy(alwaysAllowed = old.alwaysAllowed + "web_search")
        assertEquals(chosen, AgentSettings.fromJson(chosen.toJson()))
    }
}
