package com.localmind.app.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.net.Uri
import android.os.Build
import android.os.ext.SdkExtensions
import androidx.core.graphics.createBitmap
import com.localmind.app.R
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** More than any model on a phone can read. */
private const val MAX_BYTES = 10_000_000

/** The pages of a file are pictures. */
internal class ScannedException(message: String) : AttachmentException(message)

/** The text of a PDF, an office document or any kind of text file, with marks such as "[Page 3]" that tell where something is. */
internal fun readDocument(context: Context, uri: Uri, name: String): String {
    val head = open(context, uri).use { it.readUpTo(4) }
    val isPdf = head.decodeToString() == "%PDF"
    val text = try {
        when {
            isPdf -> readPdf(context, uri)
            head.contentEquals(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4)) -> open(context, uri).use(::readOffice)
            else -> {
                val bytes = open(context, uri).use { it.readUpTo(MAX_BYTES + 1) }
                if (bytes.size > MAX_BYTES) throw TooLongException()
                decodeText(bytes)
            }
        }
    } catch (_: TooLongException) {
        throw AttachmentException(context.getString(R.string.document_too_long, name))
    } ?: throw AttachmentException(context.getString(R.string.document_unsupported, name))
    if (isPdf && text.replace(PLACE, "").isBlank()) return readScan(context, uri) ?: throw ScannedException(context.getString(R.string.document_empty, name))
    if (text.replace(PLACE, "").isBlank()) context.getString(R.string.document_empty, name).let { throw AttachmentException(it) }
    return text.trim()
}

private fun open(context: Context, uri: Uri): InputStream =
    context.contentResolver.openInputStream(uri) ?: throw IOException(uri.toString())

private fun readPdf(context: Context, uri: Uri): String {
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException(uri.toString())
    val pages = descriptor.use {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> PdfRenderer(it).use { pdf ->
                List(pdf.pageCount) { index -> pdf.openPage(index).use { page -> page.textContents.joinToString("\n") { content -> content.text } } }
            }
            // Android 12 to 14 can do it too, when their system updates from Google Play are recent.
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 -> PdfRendererPreV(it).use { pdf ->
                List(pdf.pageCount) { index -> pdf.openPage(index).use { page -> page.textContents.joinToString("\n") { content -> content.text } } }
            }
            else -> throw AttachmentException(context.getString(R.string.pdf_needs_update))
        }
    }
    return pages.withIndex().joinToString("\n\n") { (index, text) -> "[Page ${index + 1}]\n$text" }
}

/** Null when there is hardly a word that can be read. */
private fun readScan(context: Context, uri: Uri): String? = TextRecognition(context).use { recognition ->
    val pages = mutableListOf<ReadText>()
    val all = pdfPictures(context, uri, MOST_READ, READ_SIZE) {
        if (Thread.interrupted()) throw InterruptedException() // nobody waits for it any more
        pages += recognition.read(it)
    }
    val good = pages.count { it.sure >= TextRecognition.SURE }
    if (good == 0) return null
    "[${recognitionNote(pages.joinToString("") { it.text })}${if (all > pages.size) " Only the first ${pages.size} of $all pages were read." else ""}]\n\n" +
        pages.withIndex().joinToString("\n\n") { (index, page) -> "[Page ${index + 1}]\n${if (page.sure >= TextRecognition.SURE) page.text else ""}" }
}

private const val MOST_READ = 40

/** About 300 dots per inch for a page of A4, which is what Tesseract is made for. */
private const val READ_SIZE = 3400f

/** The first pages as pictures, for a scanned PDF. Returns how many pages there are. */
internal fun pdfPictures(context: Context, uri: Uri, most: Int, size: Float = PICTURE_SIZE, save: (Bitmap) -> Unit): Int {
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException(uri.toString())
    return descriptor.use {
        PdfRenderer(it).use { pdf ->
            for (index in 0 until minOf(pdf.pageCount, most)) pdf.openPage(index).use { page ->
                val scale = size / maxOf(page.width, page.height)
                val bitmap = createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1))
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                save(bitmap)
                bitmap.recycle()
            }
            pdf.pageCount
        }
    }
}

private const val PICTURE_SIZE = 1536f

/** Like readNBytes(), which Android has only since version 13. */
internal fun InputStream.readUpTo(limit: Int): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(minOf(limit, 1 shl 16))
    while (bytes.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - bytes.size()))
        if (count < 0) break
        bytes.write(buffer, 0, count)
    }
    return bytes.toByteArray()
}

/** Null when the bytes are not text. */
internal fun decodeText(bytes: ByteArray): String? {
    fun startsWith(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
    val charset = when {
        startsWith(0xFF, 0xFE) -> Charsets.UTF_16LE
        startsWith(0xFE, 0xFF) -> Charsets.UTF_16BE
        bytes.any { it == 0.toByte() } -> return null
        else -> Charsets.UTF_8
    }
    return (strictly(charset, bytes) ?: strictly(Charset.forName("windows-1252"), bytes))?.removePrefix("\uFEFF")
}

private fun strictly(charset: Charset, bytes: ByteArray): String? = try {
    charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) {
    null
}
