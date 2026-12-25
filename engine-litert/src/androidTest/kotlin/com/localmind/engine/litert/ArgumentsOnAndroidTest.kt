package com.localmind.engine.litert

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The tests on the computer have no JSONObject. */
@RunWith(AndroidJUnit4::class)
class ArgumentsOnAndroidTest {
    @Test
    fun numbersOfToolCallsArrive() {
        val arguments = mapOf("seconds" to JsonParser.parseString("600").asNumber)
        assertEquals("this is why they have to be changed", """{"seconds":null}""", JSONObject(arguments).toString())
        assertEquals("""{"seconds":600}""", JSONObject(readable(arguments)).toString())
    }
}
