package com.localmind.app.model

import com.localmind.data.model.InstalledModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdviceTest {
    private fun model(id: Long, gb: Int, billions: Int) = InstalledModel(id, "m$id", "m$id.gguf", gb * 1_000_000_000L, "gemma", "Q4", billions * 1_000_000_000L, 131_072, 20_000, true, true, 0)

    private val small = model(1, 1, 1)
    private val middle = model(2, 3, 4)
    private val large = model(3, 5, 8)
    private val huge = model(4, 20, 30)
    private val all = listOf(huge, middle, small, large)

    @Test
    fun `a stronger model has to fit the phone`() {
        assertEquals(middle, strongerModel(small, all, 7_000_000_000, online = true))
        assertEquals(large, strongerModel(middle, all, 7_000_000_000, online = true))
        assertNull(strongerModel(large, all, 7_000_000_000, online = true))
        assertNull(strongerModel(null, all, 7_000_000_000, online = true))
    }

    @Test
    fun `the advice names what fits, with a context that has room`() {
        val advice = adviceFor(all, 6_900_000_000, 12_000_000_000)
        assertEquals(small, advice.quick)
        assertEquals(large, advice.strong)
        assertEquals(32_768, advice.contextSize)
        assertEquals(8_192, adviceFor(listOf(large), 5_500_000_000, 9_000_000_000).contextSize)
    }
}
