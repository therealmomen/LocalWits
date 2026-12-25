package com.localmind.app.server

import com.localmind.engine.GenerationRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HttpServerTest {
    private fun read(text: String) = readRequest(text.byteInputStream())

    @Test
    fun `requests are read`() {
        val request = read("POST /v1/x?y=1 HTTP/1.1\r\nHost: a\r\nCONTENT-LENGTH: 5\r\nAuthorization: Bearer k:1\r\n\r\nhello")!!
        assertEquals("/v1/x", request.path)
        assertEquals("hello", request.body.decodeToString())
        assertEquals("Bearer k:1", request.headers["authorization"])
        assertNull(read(""))
    }

    @Test
    fun `strange requests are refused`() {
        for ((text, status) in listOf(
            "hello\r\n\r\n" to 400, "GET / HTTP/1.1\r\nHost: a" to 400, "POST / HTTP/1.1\r\nContent-Length: 9\r\n\r\nabc" to 400,
            "POST / HTTP/1.1\r\nContent-Length: 99999999999\r\n\r\n" to 413, "POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n" to 413,
            "POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n" to 411, "GET /${"a".repeat(20_000)} HTTP/1.1\r\n\r\n" to 400,
        )) {
            assertEquals(text.take(60), status, assertThrows(BadRequest::class.java) { read(text) }.status)
        }
    }

    @Test
    fun `mistakes in a chat are explained`() {
        for ((text, hint) in listOf(
            """{}""" to "no message", """{"messages":[{"role":"robot","content":"x"}]}""" to "robot",
            """{"messages":[{"role":"tool","tool_call_id":"1","content":"x"}]}""" to "tool_call_id",
            """{"messages":[{"role":"user","content":[{"type":"image_url","image_url":{"url":"https://x.y/z.png"}}]}]}""" to "data URL",
        )) {
            val error = assertThrows(BadRequest::class.java) { readChat(Json.parseToJsonElement(text).jsonObject, GenerationRequest(emptyList())) { File("x") } }
            assertTrue(error.message, hint in error.message.orEmpty())
        }
    }
}
