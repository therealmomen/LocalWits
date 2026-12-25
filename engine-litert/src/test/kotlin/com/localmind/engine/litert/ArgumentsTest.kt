package com.localmind.engine.litert

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

class ArgumentsTest {
    private fun number(text: String): Number = JsonParser.parseString(text).asNumber

    @Test
    fun `thoughts in a talk are shorter than in a chat`() {
        val medium = com.localmind.engine.ThinkingLevel.MEDIUM
        assertEquals(1000, budget(medium, 8_192))
        assertEquals(150, budget(medium, 8_192, most = 150))
        assertEquals(150, budget(com.localmind.engine.ThinkingLevel.MAX, 8_192, most = 150))
        assertEquals(-1, budget(com.localmind.engine.ThinkingLevel.MAX, 8_192))
        assertEquals(0, budget(com.localmind.engine.ThinkingLevel.OFF, 8_192, most = 150))
    }

    @Test
    fun `the call is found in the error about it`() {
        val call = "<|tool_call>call:set_timer{hours:0,minutes:10,label:tea}<tool_call|>"
        val error = "INVALID_ARGUMENT: Failed to parse tool calls from code block: call:set_timer{hours:0,minutes:10,label:tea}"
        assertEquals(call, callInError("$error\nfull response: $call\nerror: Failed to parse FC tool calls"))
        assertEquals(call, callInError(error))
        assertEquals(null, callInError("Status Code: 8. The input exceeds the context"))
    }

    @Test
    fun `numbers of the engine become normal ones, also inside of lists and objects`() {
        val arguments = mapOf(
            "seconds" to number("600"), "exact" to number("600.0"), "big" to number("86400000000"), "half" to number("0.5"), "label" to "Tea", "on" to true,
            "none" to null, "points" to listOf(number("1"), mapOf("x" to number("-2"))),
        )
        assertEquals(
            mapOf(
                "seconds" to 600L, "exact" to 600.0, "big" to 86_400_000_000L, "half" to 0.5, "label" to "Tea", "on" to true,
                "none" to null, "points" to listOf(1L, mapOf("x" to -2L)),
            ),
            readable(arguments),
        )
    }
}
