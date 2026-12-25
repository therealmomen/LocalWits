package com.localmind.engine.litert

import com.localmind.engine.RecommendedSampling
import com.localmind.engine.Senses
import com.localmind.engine.ThinkingLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Reads the first kilobytes of real models. */
class ModelHeaderTest {
    private fun header(name: String) = ModelHeader.read(File(checkNotNull(javaClass.getResource("/$name.head")).toURI()))

    @Test
    fun `Gemma 4 sees, hears, thinks and has speculative decoding`() {
        val header = header("gemma-4-e2b")
        assertTrue(header.writesText && header.hasDrafter && header.supportsTools)
        assertFalse(header.needsAiChip)
        assertEquals(Senses(vision = true, audio = true), header.senses)
        assertEquals(ThinkingLevel.entries, header.thinkingLevels)
        assertEquals(null, header.undeclaredThoughts)
        assertEquals("0.20.0", header.minRuntime)
        assertEquals(64, header.recommended.topK)
    }

    @Test
    fun `Qwen 3 thinks although the file does not say so`() {
        val header = header("qwen3-0.6b")
        assertEquals(ThinkingLevel.entries, header.thinkingLevels)
        assertEquals(4096, header.contextLength)
        assertEquals(Senses(), header.senses)
        assertEquals(RecommendedSampling(temperature = 0.6f, topK = 20, topP = 0.95f), header.recommended)
    }

    @Test
    fun `thoughts that are not declared are found`() {
        val header = header("gemma-4-uncensored")
        assertEquals("<|channel>thought\n" to "<channel|>", header.undeclaredThoughts)
        assertEquals(ThinkingLevel.entries, header.thinkingLevels)
    }

    @Test
    fun `a template that skips the thoughts does not think`() {
        assertEquals(emptyList<ThinkingLevel>(), header("qwen3.5-2b-abliterated").thinkingLevels)
    }

    @Test
    fun `files that cannot chat here are recognised`() {
        assertTrue(header("qwen3-mediatek").needsAiChip)
        assertFalse(header("embeddinggemma").writesText)
    }

    @Test
    fun `tells the family and the chat template`() {
        assertEquals(listOf("Gemma 4", "Qwen 3", null), listOf("gemma-4-e2b", "qwen3-0.6b", "qwen3.5-2b-abliterated").map { header(it).architecture })
        assertTrue("<|im_start|>" in header("qwen3-0.6b").template)
    }

    @Test
    fun `damaged files are refused`() {
        val good = checkNotNull(javaClass.getResource("/qwen3-0.6b.head")).readBytes()
        for (bad in listOf(ByteArray(0), ByteArray(5000), good.copyOf(300), good.copyOf(17000), good.copyOf(32) + ByteArray(40000) { -1 })) {
            assertThrows(NotAModel::class.java) {
                ModelHeader.parse("model") { size -> if (size > bad.size) throw java.io.EOFException() else bad.copyOf(size) }
            }
        }
    }
}
