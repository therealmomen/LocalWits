package com.localmind.app.privacy

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.ByteArrayOutputStream
import java.io.File

/** Marks of Exif, XMP and IPTC, the places where cameras and programs write the location. */
private val MARKS = listOf("Exif\u0000", "eXIf", "http://ns.adobe.com/", "XML:com.adobe.xmp", "Photoshop 3.0", "EXIF", "XMP ").map { it.toByteArray(Charsets.ISO_8859_1) }

/** The picture without the data beside it. A picture that has none stays as it is. Throws an IOException when it cannot be read. */
internal fun withoutMetadata(file: File): ByteArray {
    val bytes = file.readBytes()
    if (MARKS.none { bytes.has(it) }) return bytes
    // The decoder also turns the picture the right way up, which only the lost data would have told.
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ -> decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
    val format = when (file.extension.lowercase()) {
        "png" -> Bitmap.CompressFormat.PNG
        "webp" -> Bitmap.CompressFormat.WEBP_LOSSY
        else -> Bitmap.CompressFormat.JPEG
    }
    return ByteArrayOutputStream().also { bitmap.compress(format, 92, it) }.toByteArray()
}

private fun ByteArray.has(mark: ByteArray): Boolean =
    (0..size - mark.size).any { start -> this[start] == mark[0] && mark.indices.all { this[start + it] == mark[it] } }
