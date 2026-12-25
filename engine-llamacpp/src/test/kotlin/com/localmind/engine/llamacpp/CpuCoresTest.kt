package com.localmind.engine.llamacpp

import org.junit.Assert.assertEquals
import org.junit.Test

class CpuCoresTest {
    @Test
    fun `only the fast cores get a thread`() {
        assertEquals(4, defaultThreads(List(4) { 2_000_000L } + List(4) { 2_600_000L }))
        assertEquals(5, defaultThreads(List(3) { 2_000_000L } + List(4) { 2_800_000L } + 3_200_000L))
    }

    @Test
    fun `equal or unknown cores still give a sensible number`() {
        assertEquals(4, defaultThreads(List(8) { 2_000_000L }))
        assertEquals(4, defaultThreads(emptyList()))
        assertEquals(2, defaultThreads(listOf(1L, 2L)))
    }
}
