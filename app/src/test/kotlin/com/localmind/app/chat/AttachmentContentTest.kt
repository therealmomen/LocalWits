package com.localmind.app.chat

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AttachmentContentTest {

    private fun zip(name: String, content: String) = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use {
            it.putNextEntry(ZipEntry("other.xml"))
            it.putNextEntry(ZipEntry(name))
            it.write(content.encodeToByteArray())
        }
    }.toByteArray().inputStream()

    @Test
    fun `text is read in the usual encodings`() {
        assertEquals("مرحبا 🐪", decodeText("مرحبا 🐪".encodeToByteArray()))
        assertEquals("hi", decodeText("\uFEFFhi".encodeToByteArray()))
        assertEquals("hi", decodeText(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "hi".toByteArray(Charsets.UTF_16LE)))
        assertEquals("café", decodeText("café".toByteArray(Charsets.ISO_8859_1)))
    }

    @Test
    fun `files that are not text are refused`() = assertNull(decodeText(byteArrayOf(1, 0, 2, 0, 3)))

    @Test
    fun `Word documents keep their paragraphs`() {
        val xml = """<w:document xmlns:w="w"><w:body><w:p><w:r><w:t>One</w:t><w:tab/><w:t>two &amp; three</w:t></w:r></w:p>
            <w:p><w:r><w:t>Four</w:t></w:r></w:p></w:body></w:document>"""
        assertEquals("One\ttwo & three\nFour\n", readOffice(zip("word/document.xml", xml)))
        assertNull(readOffice(zip("something/else.xml", "<a/>")))
    }

    @Test
    fun `sound becomes a valid mono WAV file`() {
        val stereo = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        stereo.asShortBuffer().put(shortArrayOf(100, 300, -32768, -32768))
        val mono = toMono(stereo, channels = 2, isFloat = false)
        assertArrayEquals(shortArrayOf(200, -32768), mono)

        val file = File.createTempFile("sound", ".wav")
        WavWriter(file, 16_000).use { it.write(mono) }
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(48, bytes.capacity())
        assertEquals(40, bytes.getInt(4)) // size of what follows
        assertEquals(16_000, bytes.getInt(24))
        assertEquals(4, bytes.getInt(40)) // size of the samples
        assertEquals(200.toShort(), bytes.getShort(44))
        file.delete()
    }

    @Test
    fun `loud float sound does not wrap around`() {
        val loud = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        loud.asFloatBuffer().put(floatArrayOf(1.5f, -1.5f))
        assertArrayEquals(shortArrayOf(32767, -32768), toMono(loud, channels = 1, isFloat = true))
    }
}
