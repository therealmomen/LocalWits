package com.localmind.app.problems

import com.localmind.app.agent.ToolException
import com.localmind.data.settings.AppOptions
import com.localmind.data.settings.ModelSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProblemsTest {
    @Test
    fun `reports contain no secrets`() {
        val text = withoutSecrets(
            "GET https://user:pw@mcp.tavily.com/mcp/?tavilyApiKey=tvly-dev-abc123 failed. Authorization: Bearer eyJabc.def.ghi " +
                """{"access_token":"s3cr3tvalue","api_key": "k-123456"} hf_abcdefgh1234 someone@example.com""",
        )
        for (secret in listOf("pw@", "tvly", "eyJabc", "s3cr3t", "k-123456", "hf_abc", "someone")) assertFalse("$secret in $text", secret in text)
        assertTrue(text, "mcp.tavily.com/mcp/" in text)
        assertEquals("Reply: 12 tokens at 5 t/s", withoutSecrets("Reply: 12 tokens at 5 t/s"))
    }

    @Test
    fun `the same problem is counted instead of repeated`() {
        Problems.clear()
        repeat(3) { Problems.add("Server", "No connection") }
        Problems.add("Model", "Too large", IllegalStateException("x"))
        val all = Problems.all.value
        assertEquals(listOf("Model" to 1, "Server" to 3), all.map { it.area to it.times })
        assertTrue(all[0].asText(), "IllegalStateException" in all[0].details)
    }

    @Test
    fun `every setting a model may change is stored`() {
        for ((name, allowed) in loadSettings + replySettings) {
            val value = if (allowed is Allowed.Word) allowed.words.last() else "1".takeIf { allowed.read(it) != null } ?: "1024"
            val stored = ModelSettings.fromJson(changed("{}", name, value, allowed)).toJson()
            assertTrue("$name is missing in $stored", "\"$name\"" in stored)
            assertEquals("{}", changed(stored, name, "default", allowed))
        }
        assertEquals(30, AppOptions.fromJson(changed("{}", "unloadAfterMinutes", "30", optionSettings.getValue("unloadAfterMinutes"))).unloadAfterMinutes)
        assertThrows(ToolException::class.java) { changed("{}", "contextSize", "9999999", loadSettings.getValue("contextSize")) }
        assertThrows(ToolException::class.java) { changed("{}", "processor", "NPU", loadSettings.getValue("processor")) }
    }

    @Test
    fun `traces show the causes without the framework`() {
        val trace = shortTrace(IllegalStateException("outer", java.io.IOException("inner")))
        assertTrue(trace, "outer" in trace && "Caused by java.io.IOException: inner" in trace && "ProblemsTest.kt" in trace)
        assertTrue("${trace.lines().size} lines", trace.lines().size < 20)
    }
}
