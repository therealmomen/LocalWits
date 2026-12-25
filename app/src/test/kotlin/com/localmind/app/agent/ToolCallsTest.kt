package com.localmind.app.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallsTest {
    private val schema = """{"type":"object","properties":{"city":{"type":"string"},"days":{"type":"integer"},"unit":{"type":"string","enum":["celsius","kelvin"]},
        "exact":{"type":"boolean"},"tags":{"type":"array"},"more":{"type":"object"}},"required":["city"]}"""

    private fun assertArguments(expected: String, written: String) =
        assertEquals(Json.parseToJsonElement(expected).jsonObject, argumentsFor(schema, written))

    @Test
    fun `clear mistakes in arguments are repaired`() {
        assertArguments("""{"city":"Cairo","days":3}""", """{"city": "Cairo", "days": "3",}""")
        assertArguments("""{"city":"Cairo"}""", "```json\n{'city': 'Cairo'}\n```")
        assertArguments("""{"city":"Cairo","tags":["a"]}""", """{"city":"Cairo","tags":["a"""")
        assertArguments("""{"city":"11","exact":true,"unit":"celsius"}""", """{"city":11,"exact":"True","unit":"Celsius","days":null}""")
        assertArguments("""{"city":"a}b","tags":["x"],"more":{"y":1}}""", """{"city":"a}b","tags":"x","more":"{\"y\":1}"} and so on""")
    }

    @Test
    fun `other mistakes go back to the model`() {
        for ((written, hint) in listOf(
            """{"days":3,"unit":"kelvin"}""" to "city",
            """{"city":"Cairo","days":"many"}""" to "integer",
            """{"city":"Cairo","unit":"warm"}""" to "celsius, kelvin",
            "Cairo" to "JSON",
        )) {
            val error = assertThrows(ToolException::class.java) { argumentsFor(schema, written) }
            assertTrue(error.message, hint in error.message.orEmpty())
        }
    }

    @Test
    fun `a value under a wrong name fits when there is only one`() =
        assertEquals("""{"expression":"1+1"}""", argumentsFor(parameters(Triple("expression", "string", "")), """{"input":"1+1"}""").toString())

    @Test
    fun `tools are found by nearly their name, and never invented`() {
        val tools = mapOf("get_time" to 1, "getWeather" to 2, "get_weather" to 3)
        assertEquals(1, findTool("getTime", tools))
        assertEquals(1, findTool("functions.get_time", tools))
        assertEquals(3, findTool("get_weather", tools))
        assertNull("two are possible", findTool("GET_WEATHER", tools))
        assertNull(findTool("get_news", tools))
    }

    @Test
    fun `calls are found as Gemma writes them`() {
        val calls = callsInText("""<|tool_call>call:send_sms{number:<|"|>5551234<|"|>,text:<|"|>I say "hi", {ok}?<|"|>,again:2}<tool_call|><|tool_call>call:get_time{}<tool_call|>""", setOf("send_sms", "get_time"))
        assertEquals(listOf("send_sms", "get_time"), calls.map { it.name })
        assertEquals(Json.parseToJsonElement("""{"number":"5551234","text":"I say \"hi\", {ok}?","again":2}"""), argumentsFor(parameters(Triple("number", "string", ""), Triple("text", "string", ""), Triple("again", "integer", "")), calls[0].arguments))
        fun bare(text: String) = Json.parseToJsonElement(callsInText("<|tool_call>call:get_time{$text}<tool_call|>", setOf("get_time")).single().arguments).toString()
        assertEquals("""{"minutes":10,"label":"tea"}""", bare("minutes:10,label:tea"))
        assertEquals("""{"label":"buy milk, eggs","at":"tomorrow 7:30","on":true}""", bare("label:buy milk, eggs,at:tomorrow 7:30,on:true"))
        assertEquals("""{"tags":["a"],"more":{"x":"y z"}}""", bare("""tags:["a"],more:{x:y z}"""))
        assertTrue("a sentence is no call", callsInText("You can call:get_time{} yourself", setOf("get_time")).isEmpty())
    }

    @Test
    fun `calls are found in plain text`() {
        val calls = callsInText(
            """Let me look. <tool_call>{"name": "get_time", "arguments": {"zone": "UTC"}}</tool_call>
               {"function":{"name":"add","parameters":"{\"a\":1}"}} {"name":"unknown","arguments":{}} {"just":"json"}""",
            setOf("get_time", "add"),
        )
        assertEquals(listOf("get_time" to """{"zone":"UTC"}""", "add" to """{"a":1}"""), calls.map { it.name to it.arguments })
        assertTrue(callsInText("An example is { \"name\": \"Omar\" }.", setOf("get_time")).isEmpty())
    }

    @Test
    fun `calculates`() {
        for ((text, result) in mapOf(
            "2 + 3 * 4" to "14", "(2+3)*4" to "20", "-2^2" to "-4", "2^3^2" to "512", "2^-1" to "0.5", "0.1+0.2" to "0.3", "sqrt(16)/2" to "2",
            "200*15%" to "30", "7 % 3" to "1", "1e3 + 1" to "1001", "10 ÷ 4" to "2.5", "round(2.6)" to "3", "2*pi" to "6.2831853071796",
        )) assertEquals(text, result, plainNumber(calculate(text)))
        for (text in listOf("1/0", "2+", "abc", "(1", "2 3a", "")) assertThrows(text, ToolException::class.java) { calculate(text) }
    }

    @Test
    fun `long results are cut`() {
        assertEquals("abc", shortened("abc", 3))
        assertEquals("ab\n[Cut off here: 3 more characters]", shortened("abcde", 2))
    }

    @Test
    fun `arguments in a wrapper are taken out, and errors show what is expected`() {
        val schema = parameters(Triple("hour", "integer", "0 to 23"), Triple("label?", "string", ""))
        assertEquals("""{"hour":7}""", argumentsFor(schema, """{"parameters":{"hour":7}}""").toString())
        assertEquals("""{"hour":7}""", argumentsFor(schema, """{"arguments":"{\"hour\":7}"}""").toString())
        val error = runCatching { argumentsFor(schema, """{"time":"7"}""") }.exceptionOrNull()?.message.orEmpty()
        assertTrue(error, "hour (integer, 0 to 23)" in error && "label (string, optional)" in error)
    }

    @Test
    fun `percentages are understood`() {
        assertEquals("453.25", calculated("18.5% of 2,450"))
        assertEquals("453.25", calculated("2,450 * 18.5%"))
        assertTrue(calculated("18.5 % 2450"), "453.25" in calculated("18.5 % 2450"))
        assertEquals("453.25", calculated("0.185 * 2450"))
        assertEquals("1234567", calculated("1,234,567"))
    }

    @Test
    fun `a timer takes any unit`() {
        assertEquals(600, timerSeconds(argumentsFor(parameters(Triple("minutes?", "integer", "")), """{"minutes":"10"}""")))
        assertEquals("1 hour and 1 minute and 5 seconds", inWords(3_665))
    }

    @Test
    fun `calculates with times of day`() {
        assertEquals("07:45", calculated("9:00 - 45 minutes - 30 min"))
        assertEquals("07:30 on the next day", calculated("23:30 + 8 hours"))
        assertEquals("23:30 on the day before", calculated("0:15 - 45"))
        assertEquals("15:10", calculated("2:40 pm + 0.5 h"))
        assertEquals(inWords(8 * 3600 + 15 * 60), calculated("17:30 - 9:15"))
        assertEquals("07:45", calculated("9:00 - (45 min + 30 min)"))
        assertThrows(ToolException::class.java) { calculated("9:00 + 10:00") }
        assertThrows(ToolException::class.java) { calculated("9:75 + 1 h") }
    }
}
