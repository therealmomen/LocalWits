package com.localmind.app.download

import com.localmind.data.hub.HubException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/** Against a server on this computer that is slow per connection, like those of large sites. */
class FetcherTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val content = Random(1).nextBytes(18 * MB + 12_345)
    private val sent = AtomicLong()
    private val atOnce = AtomicInteger()
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())

    private var bytesPerSecond = 40L * MB
    private var ranges = true
    private var mostAtOnce = 99

    init {
        thread(isDaemon = true) { while (true) { val client = try { socket.accept() } catch (_: Exception) { break }; thread(isDaemon = true) { client.use(::serve) } } }
    }

    @After
    fun tearDown() = socket.close()

    private fun serve(client: Socket) = try {
        val reader = client.getInputStream().bufferedReader()
        while (true) {
            val lines = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
            if (lines.isEmpty()) break
            val out = client.getOutputStream()
            val (from, to) = lines.first { it.startsWith("Range") }.substringAfter("bytes=").split('-').map { it.toInt() }
            if (atOnce.incrementAndGet() > mostAtOnce) {
                atOnce.decrementAndGet()
                out.write("HTTP/1.1 429 Too many\r\nContent-Length: 0\r\n\r\n".encodeToByteArray())
                continue
            }
            try {
                val start = if (ranges) from else 0
                val end = if (ranges) to + 1 else content.size
                val status = if (ranges) "206 Partial\r\nContent-Range: bytes $from-$to/${content.size}" else "200 OK"
                out.write("HTTP/1.1 $status\r\nContent-Length: ${end - start}\r\n\r\n".encodeToByteArray())
                var at = start
                while (at < end) {
                    val count = minOf(1 shl 16, end - at)
                    out.write(content, at, count)
                    sent.addAndGet(count.toLong())
                    at += count
                    Thread.sleep(count * 1000L / bytesPerSecond)
                }
            } finally {
                atOnce.decrementAndGet()
            }
        }
    } catch (_: java.io.IOException) {
    }

    private fun open(from: Long, to: Long): HttpURLConnection {
        val connection = URL("http://127.0.0.1:${socket.localPort}/").openConnection() as HttpURLConnection
        connection.setRequestProperty("Range", "bytes=$from-$to")
        if (connection.responseCode !in 200..299) throw HubException(connection.responseCode)
        return connection
    }

    private suspend fun fetch(target: File, connections: Int): Fetcher = PartFile.open(target, content.size.toLong()).use { part ->
        Fetcher(part, connections, ::open).also {
            it.run()
            part.finish()
        }
    }

    private fun check(target: File) {
        assertArrayEquals(content, target.readBytes())
        assertEquals("nothing is left over", listOf(target.name), target.parentFile!!.list()!!.toList())
        assertEquals(content.size.toLong(), PartFile.arrived(target))
    }

    @Test
    fun `four connections are faster than one and fetch every byte once`() = runBlocking {
        bytesPerSecond = 10L * MB
        val millis = listOf(1, 4).map { connections ->
            sent.set(0)
            val target = File(folder.newFolder(), "m")
            val started = System.nanoTime()
            assertEquals(connections, fetch(target, connections).used)
            check(target)
            assertEquals(content.size.toLong(), sent.get())
            (System.nanoTime() - started) / 1_000_000
        }
        println("Download of 18 MB with 1 and 4 connections: $millis ms")
        assertTrue("$millis", millis[1] * 2 < millis[0])
    }

    @Test
    fun `goes on after a pause without fetching anything again`() = runBlocking {
        bytesPerSecond = 8L * MB
        val target = File(folder.newFolder(), "m")
        val job = async { fetch(target, 4) }
        delay(350)
        job.cancel()
        try { job.await() } catch (_: CancellationException) { }
        val arrived = PartFile.arrived(target)
        assertTrue("$arrived", arrived in 1 until content.size)
        delay(200)
        sent.set(0)
        fetch(target, 3)
        check(target)
        assertEquals("only the rest", content.size - arrived, sent.get())
    }

    @Test
    fun `goes on with a file of an older version`() = runBlocking {
        val target = File(folder.newFolder(), "m")
        target.writeBytes(content.copyOf(7 * MB + 5))
        fetch(target, 4)
        check(target)
        assertEquals(content.size - 7L * MB - 5, sent.get())
    }

    @Test
    fun `is content with one connection when the server refuses more`() = runBlocking {
        mostAtOnce = 1
        val target = File(folder.newFolder(), "m")
        fetch(target, 4)
        check(target)
        assertEquals(content.size.toLong(), sent.get())
    }

    @Test
    fun `takes the whole file from a server that sends no parts`() {
        ranges = false
        val target = File(folder.newFolder(), "m")
        runBlocking { fetch(target, 4) }
        check(target)
        assertEquals("one download, not four", content.size.toLong(), sent.get())

        val half = File(folder.newFolder(), "m").apply { writeBytes(content.copyOf(5 * MB)) }
        assertThrows(CannotResumeException::class.java) { runBlocking { fetch(half, 4) } }
        assertEquals("what is there stays", 5L * MB, PartFile.arrived(half))
    }

    @Test
    fun `a broken journal is not trusted`() {
        val target = File(folder.newFolder(), "m").apply { writeBytes(ByteArray(100)) }
        File(target.path + ".parts").writeBytes(ByteArray(50) { 7 })
        PartFile.open(target, content.size.toLong()).use { assertEquals(0L, it.bytes) }
    }

    private companion object {
        const val MB = 1 shl 20
    }
}
