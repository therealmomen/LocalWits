package com.localmind.app.chat

import com.localmind.data.chat.Attachment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MediaTest {
    @Test
    fun `stills are spread over the video`() {
        assertEquals(listOf(500L), stillTimes(1_000))
        assertEquals(listOf(5_000L, 15_000L, 25_000L, 35_000L, 45_000L, 55_000L), stillTimes(60_000))
        assertEquals("1:15", clock(75_000))
        assertEquals("1:00:05", clock(3_605_000))
        val files = listOf("a, b.mp4, 0:05", "a, b.mp4, 0:15", "photo.jpg").map { Attachment(Attachment.Kind.IMAGE, it, "x") }
        assertEquals(mapOf("a, b.mp4" to "0:05, 0:15"), stillsIn(files))
    }

    @Test
    fun `a long recording is cut in the pauses and loses nothing`() = runBlocking {
        val rate = 1_000
        val recording = File.createTempFile("long", ".wav")
        val piece = File.createTempFile("piece", ".wav")
        // Loud, with a pause of half a second at 25, 50 and 75 seconds.
        val sound = ShortArray(90 * rate) { if (it / 500 % 50 == 0 && it > 500) 0 else 9_000 }
        WavWriter(recording, rate).use { it.write(sound) }
        assertEquals(90_000L, lengthOf(recording))
        val starts = mutableListOf<Long>()
        var heard = 0L
        cutRecording(recording, piece) { start ->
            starts += start
            heard += lengthOf(piece)
            assertTrue(lengthOf(piece) <= PIECE_SECONDS * 1_000)
        }
        assertEquals(90_000L, heard)
        assertEquals(4, starts.size)
        starts.drop(1).forEachIndexed { i, start -> assertTrue("$start", start in (i + 1) * 25_000L..(i + 1) * 25_000L + 500) }
        recording.delete()
        piece.delete()
        Unit
    }
}
