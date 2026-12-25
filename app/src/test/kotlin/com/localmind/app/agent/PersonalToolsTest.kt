package com.localmind.app.agent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class PersonalToolsTest {
    @Test
    fun `what is switched off says where to switch it on, and asks for nothing`() {
        val off = SwitchedOff(BuiltInTool("call", "Call", "Call a number", alwaysAsk = true) { "called" }, "Calls", "Agents")
        assertFalse(off.alwaysAsk)
        val error = assertThrows(ToolException::class.java) { runBlocking { off.run(JsonObject(emptyMap())) } }
        assertTrue(error.message, "\"Calls\" in LocalWits, under Agents" in error.message!!)
    }

    private val now = LocalDateTime.of(2027, 1, 14, 10, 5) // a Thursday

    private fun time(text: String) = timeIn(text, now).toString()

    @Test
    fun `understands times`() {
        assertEquals("2027-01-14T18:30", time("18:30"))
        assertEquals("the next time that it is so late", "2027-01-15T09:00", time("9:00"))
        assertEquals("2027-01-15T09:00", time("tomorrow 9:00"))
        assertEquals("2027-01-15T09:00", time("tomorrow at 9:00"))
        assertEquals("2027-01-20T18:30", time("2027-01-20 18:30"))
        assertEquals("2027-01-20T18:30", time("2027-01-20T18:30:00"))
        assertEquals("2027-01-18T19:00", time("Monday 7 pm"))
        assertEquals("2027-01-15T00:15", time("12:15 am"))
        for (wrong in listOf("", "soon", "25:00", "yesterday 9:00")) assertThrows(wrong, ToolException::class.java) { time(wrong) }
    }

    @Test
    fun `understands days`() {
        assertEquals(LocalDate.of(2027, 1, 21), dayIn("next Thursday", now.toLocalDate()))
        assertEquals(LocalDate.of(2027, 1, 14), dayIn("", now.toLocalDate()))
    }

    @Test
    fun `only phone numbers are called`() {
        assertEquals("+201001234567", phoneNumber("+20 100 123-4567"))
        for (wrong in listOf("*21*0100#", "Mona", "", "12")) assertThrows(ToolException::class.java) { phoneNumber(wrong) }
    }
}
