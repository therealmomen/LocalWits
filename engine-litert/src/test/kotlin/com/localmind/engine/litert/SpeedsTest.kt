package com.localmind.engine.litert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeedsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `measured on a Redmi Note 15 Pro 5G`() {
        // Gemma 4 E2B, the usual file and one that somebody has changed.
        assertFalse(Speeds(Speed(315.0, 7.5), Speed(91.0, 7.9)).cpuIsBetter)
        assertFalse(Speeds(Speed(39.0, 1.9), Speed(6.0, 0.8)).cpuIsBetter)
        assertTrue(Speed(315.0, 7.5).isGood)
        assertFalse(Speed(39.0, 1.9).isGood)
    }

    @Test
    fun `the CPU has to be clearly faster`() {
        assertTrue(Speeds(Speed(20.0, 2.0), Speed(60.0, 6.0)).cpuIsBetter)
        assertFalse(Speeds(Speed(50.0, 4.0), Speed(50.0, 4.4)).cpuIsBetter)
        assertFalse(Speeds(Speed(20.0, 2.0), null).cpuIsBetter)
    }

    @Test
    fun `is kept for the same file only`() {
        val file = folder.newFile()
        for (speeds in listOf(Speeds(Speed(39.5, 1.9), null), Speeds(Speed(39.5, 1.9), Speed(6.0, 0.8)))) {
            speeds.write(file, 2_550_000_000)
            assertEquals(speeds, Speeds.read(file, 2_550_000_000))
            assertNull(Speeds.read(file, 2_550_000_001))
        }
        file.writeText("nonsense")
        assertNull(Speeds.read(file, 1))
        file.writeText("")
        assertNull(Speeds.read(file, 1))
        file.delete()
        assertNull(Speeds.read(file, 1))
    }
}
