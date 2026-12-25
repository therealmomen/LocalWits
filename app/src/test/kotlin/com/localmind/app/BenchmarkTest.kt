package com.localmind.app

import com.localmind.app.lab.Compare
import com.localmind.app.lab.benchmarkPrompt
import com.localmind.app.lab.setups
import com.localmind.engine.LoadConfig
import com.localmind.engine.Processor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkTest {
    @Test
    fun `measures the numbers of cores this phone has`() {
        val normal = LoadConfig(contextSize = 2048)
        assertEquals(listOf(normal), setups(normal, Compare.NOTHING, 8))
        assertEquals(listOf(2, 4, 6, 8), setups(normal, Compare.CORES, 8).map { it.threads })
        assertEquals(listOf(2, 4), setups(normal, Compare.CORES, 4).map { it.batchThreads })
        assertEquals(listOf(Processor.GPU, Processor.CPU), setups(normal, Compare.PROCESSOR, 8).map { it.processor })
        assertTrue(setups(normal, Compare.CORES, 8).all { it.contextSize == 2048 })
    }

    @Test
    fun `prompts grow with their length and differ from the first words on`() {
        val words = { text: String -> text.split(' ', '\n').size }
        assertTrue(words(benchmarkPrompt("a", 2048)) > 3 * words(benchmarkPrompt("a", 512)))
        assertNotEquals(benchmarkPrompt("a", 128).take(9), benchmarkPrompt("b", 128).take(9))
    }
}
