package com.localmind.app

import com.localmind.app.remote.Provider
import com.localmind.app.remote.RemoteModel
import com.localmind.app.ui.models.groupsOf
import com.localmind.app.ui.models.matching
import com.localmind.data.model.InstalledModel
import com.localmind.app.ui.models.PHONE
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelFilterTest {
    private fun model(id: Long, name: String) = InstalledModel(
        id = id, name = name, fileName = "$id.remote", sizeBytes = 1, architecture = "remote", quantization = "", parameters = 0, contextLength = 0, contextBytesPerToken = 0,
        hasChatTemplate = true, supportsTools = true, thinkingLevels = emptyList(), addedAt = 0,
    )

    private val models = listOf(model(1, "qwen3-coder"), model(2, "llama-4"), model(3, "qwen3-32b"), model(4, "a"), model(5, "b"))
    private val remotes = mapOf(
        1L to RemoteModel("1", Provider.GROQ.url, "qwen/qwen3-coder"), 2L to RemoteModel("2", Provider.OPENROUTER.url, "meta/llama-4"),
        3L to RemoteModel("3", Provider.OPENROUTER.url, "qwen/qwen3-32b"), 4L to RemoteModel("4", "http://10.0.0.2:1/v1", "a"), 5L to RemoteModel("5", "http://10.0.0.2:2/v1", "b"),
    )
    private val groups = groupsOf(models, remotes)

    private fun found(search: String, url: String = "") = groups.matching(search, url, remotes).associate { group -> group.label to group.models.map { it.id } }

    @Test
    fun `models stand below their service, and servers on one computer are told apart`() =
        assertEquals(listOf("OpenRouter", "Groq", "10.0.0.2:1", "10.0.0.2:2"), groups.map { it.label })

    @Test
    fun `the search knows models, makers and services, and works together with the chosen service`() {
        assertEquals(mapOf("OpenRouter" to listOf(3L), "Groq" to listOf(1L)), found("qwen"))
        assertEquals(mapOf("OpenRouter" to listOf(2L)), found("Meta"))
        assertEquals(mapOf("Groq" to listOf(1L)), found("groq qwen"))
        assertEquals(mapOf("OpenRouter" to listOf(3L)), found("qwen", Provider.OPENROUTER.url))
        assertEquals(emptyMap<String, List<Long>>(), found("llama", Provider.GROQ.url))
    }

    @Test
    fun `those on the phone come first and can be searched too`() {
        val both = groupsOf(models + model(6, "Gemma 4").copy(fileName = "gemma.litertlm"), remotes)
        assertEquals(listOf(6L), both.first().models.map { it.id })
        assertEquals(PHONE, both.first().url)
        assertEquals(listOf(6L), both.matching("gemma", "", remotes).flatMap { it.models }.map { it.id })
        assertEquals(listOf(6L), both.matching("", PHONE, remotes).flatMap { it.models }.map { it.id })
    }
}
