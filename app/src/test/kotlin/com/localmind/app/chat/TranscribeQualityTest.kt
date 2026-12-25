package com.localmind.app.chat

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64

/** Writes down a recording of over 30 seconds with a real model that hears. Needs CHAT_URL, SPEECH (16-bit mono WAV) and SPEECH_TEXT. */
class TranscribeQualityTest {
    private fun hear(url: String, file: File): String {
        val body = buildJsonObject {
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject { put("type", "input_audio"); putJsonObject("input_audio") { put("data", Base64.getEncoder().encodeToString(file.readBytes())); put("format", "wav") } }
                        addJsonObject { put("type", "text"); put("text", TRANSCRIBE_TASK) }
                    }
                }
            }
            put("temperature", 0)
            put("max_tokens", 400)
        }.toString()
        val connection = (URI("$url/chat/completions").toURL().openConnection() as HttpURLConnection).apply { doOutput = true; setRequestProperty("Content-Type", "application/json") }
        connection.outputStream.use { it.write(body.encodeToByteArray()) }
        val answer = Json.parseToJsonElement(connection.inputStream.use { it.readBytes().decodeToString() }) as JsonObject
        return (((((answer["choices"] as JsonArray)[0] as JsonObject)["message"] as JsonObject)["content"]) as JsonPrimitive).contentOrNull.orEmpty()
    }

    private fun words(text: String) = text.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }

    /** How many words are wrong, missing or too many. */
    private fun mistakes(said: List<String>, heard: List<String>): Int {
        var row = IntArray(heard.size + 1) { it }
        for (i in said.indices) {
            val next = IntArray(heard.size + 1).also { it[0] = i + 1 }
            for (j in heard.indices) next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (said[i] == heard[j]) 0 else 1)
            row = next
        }
        return row.last()
    }

    @Test
    fun `a long recording is written down`() = runBlocking {
        val url = System.getenv("CHAT_URL")
        val speech = System.getenv("SPEECH")?.let(::File)
        assumeTrue("no CHAT_URL or SPEECH", url != null && speech != null)
        val said = words(File(System.getenv("SPEECH_TEXT")).readText())
        val piece = File.createTempFile("piece", ".wav")
        val heard = StringBuilder()
        cutRecording(speech!!, piece) { start ->
            val text = hear(url!!, piece)
            println("[${clock(start)}] $text")
            heard.append(' ').append(text)
        }
        val whole = hear(url!!, speech)
        println("TRANSCRIBE: in pieces ${mistakes(said, words(heard.toString()))} of ${said.size} words wrong; whole at once ${mistakes(said, words(whole))}")
        piece.delete()
        Unit
    }
}
