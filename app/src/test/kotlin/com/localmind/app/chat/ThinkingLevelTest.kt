package com.localmind.app.chat

import com.localmind.engine.ThinkingLevel.HIGH
import com.localmind.engine.ThinkingLevel.LOW
import com.localmind.engine.ThinkingLevel.MAX
import com.localmind.engine.ThinkingLevel.MEDIUM
import com.localmind.engine.ThinkingLevel.MINIMAL
import com.localmind.engine.ThinkingLevel.OFF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThinkingLevelTest {
    @Test
    fun `a level the model does not have becomes the closest one`() {
        val alwaysThinks = listOf(LOW, MEDIUM, HIGH)
        assertEquals(MEDIUM, MEDIUM.nearestOf(alwaysThinks))
        assertEquals(LOW, OFF.nearestOf(alwaysThinks))
        assertEquals(LOW, MINIMAL.nearestOf(alwaysThinks))
        assertEquals(HIGH, MAX.nearestOf(alwaysThinks))
        assertEquals(MAX, MINIMAL.nearestOf(listOf(OFF, MAX))) // not off
        assertNull(HIGH.nearestOf(emptyList()))
    }
}
