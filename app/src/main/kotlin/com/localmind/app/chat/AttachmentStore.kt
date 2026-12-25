package com.localmind.app.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.localmind.app.R
import com.localmind.app.di.AppScope
import com.localmind.data.chat.Attachment
import com.localmind.data.chat.ChatRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/** The message is meant for the user. */
open class AttachmentException(message: String) : IOException(message)

/** Turns files of the user into something models can read, and keeps the result. */
@Singleton
class AttachmentStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val chats: ChatRepository,
) {
    private val folder = File(context.filesDir, "attachments")
    private val cameraFolder = File(context.cacheDir, "camera")
    private val started = System.currentTimeMillis()

    /** Deletes what belongs to no message any more. */
    fun cleanUp() {
        scope.launch(Dispatchers.IO) {
            val needed = chats.attachmentFiles()
            // Newer files may belong to a message that is still being written.
            folder.listFiles()?.filter { it.name !in needed && it.lastModified() < started }?.forEach(File::delete)
            cameraFolder.listFiles()?.filter { it.lastModified() < started }?.forEach(File::delete)
        }
    }

    /** Runs [work], which deletes messages, and then deletes the files that only these had. */
    suspend fun deletingFiles(work: suspend () -> Unit) = withContext(Dispatchers.IO) {
        val before = chats.attachmentFiles()
        work()
        (before - chats.attachmentFiles()).forEach { File(folder, it).delete() }
    }

    fun file(attachment: Attachment) = File(folder, attachment.file)

    /** Where a camera app should put its photo. */
    fun newPhoto(): Uri {
        cameraFolder.mkdirs()
        return FileProvider.getUriForFile(context, "${context.packageName}.files", File(cameraFolder, "${UUID.randomUUID()}.jpg"))
    }

    suspend fun addImage(uri: Uri): Attachment = store(Attachment.Kind.IMAGE, nameOf(uri), "jpg") { target ->
        // This also turns HEIC and WebP into JPEG.
        target.outputStream().use { pictureOf(uri, MAX_IMAGE_SIZE).compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    /** The text in a picture, for models that cannot see. */
    suspend fun addTextOfImage(uri: Uri): Attachment {
        val name = nameOf(uri)
        return store(Attachment.Kind.DOCUMENT, name, "txt") { target ->
            val read = TextRecognition(context).use { it.read(pictureOf(uri, MAX_READ_SIZE)) }
            if (read.sure < TextRecognition.SURE) throw AttachmentException(context.getString(R.string.picture_without_text, name))
            target.writeText("[${recognitionNote(read.text)}]\n\n${read.text}")
        }
    }

    /** Whether the numbers in it have to be compared with the original. */
    suspend fun isUnsure(attachment: Attachment): Boolean =
        attachment.kind == Attachment.Kind.DOCUMENT && textOf(attachment).take(600).let { it.startsWith("[") && ARABIC_NOTE in it }

    /** The right way up, and not larger than [most] on its longer side. */
    private fun pictureOf(uri: Uri, most: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val largest = max(info.size.width, info.size.height)
            if (largest > most) {
                val scale = most.toFloat() / largest
                decoder.setTargetSize(max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()))
            }
        }

    /** Keeps a picture from a tool, given in base64. */
    suspend fun addPicture(base64: String): Attachment = store(Attachment.Kind.IMAGE, context.getString(R.string.picture), "png") { target ->
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth <= 0) throw IOException("Not a picture")
        target.writeBytes(bytes)
    }

    suspend fun addAudio(uri: Uri): Attachment = store(Attachment.Kind.AUDIO, nameOf(uri), "wav") { decodeAudio(context, uri, it) }

    /** Takes over a finished recording. */
    suspend fun addRecording(recording: File): Attachment =
        store(Attachment.Kind.AUDIO, context.getString(R.string.recording), "wav") { target ->
            if (!recording.renameTo(target)) recording.copyTo(target, overwrite = true)
        }

    suspend fun addDocument(uri: Uri): Attachment {
        val name = nameOf(uri)
        return store(Attachment.Kind.DOCUMENT, name, "txt") { it.writeText(readDocument(context, uri, name)) }
    }

    /** The first pages of a scanned PDF as pictures. */
    suspend fun addScan(uri: Uri): List<Attachment> = withContext(Dispatchers.IO) {
        val name = nameOf(uri)
        val pages = mutableListOf<Attachment>()
        folder.mkdirs()
        try {
            pdfPictures(context, uri, MAX_SCAN_PAGES) { bitmap ->
                val target = File(folder, "${UUID.randomUUID()}.jpg")
                target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                pages += Attachment(Attachment.Kind.IMAGE, "$name, ${pages.size + 1}", target.name)
            }
        } catch (_: IOException) {
            throw AttachmentException(context.getString(R.string.attachment_unreadable, name))
        } catch (_: SecurityException) { // it needs a password
            throw AttachmentException(context.getString(R.string.attachment_unreadable, name))
        }
        pages
    }

    /** A video as stills, and its sound when the model [hears]. */
    suspend fun addVideo(uri: Uri, sees: Boolean, hears: Boolean): List<Attachment> = withContext(Dispatchers.IO) {
        val name = nameOf(uri)
        val parts = mutableListOf<Attachment>()
        folder.mkdirs()
        val sound = try {
            videoStills(context, uri, MAX_STILL_SIZE) { time, bitmap ->
                if (!sees) return@videoStills
                val target = File(folder, "${UUID.randomUUID()}.jpg")
                target.outputStream().use { withTime(bitmap, clock(time)).compress(Bitmap.CompressFormat.JPEG, 88, it) }
                parts += Attachment(Attachment.Kind.IMAGE, "$name, ${clock(time)}", target.name)
            }
        } catch (_: IOException) {
            throw AttachmentException(context.getString(R.string.attachment_unreadable, name))
        }
        try {
            if (sound && hears) parts += addAudio(uri)
        } catch (e: AttachmentException) { // the pictures are still of use
            if (parts.isEmpty()) throw e
        }
        if (parts.isEmpty()) throw AttachmentException(context.getString(R.string.attachment_unreadable, name))
        parts
    }

    suspend fun addText(name: String, text: String): Attachment = store(Attachment.Kind.DOCUMENT, name, "txt") { it.writeText(text) }

    /** The text that a file of a model is made from. */
    suspend fun addCreated(name: String, text: String): Attachment = store(Attachment.Kind.FILE, name, "txt") { it.writeText(text) }

    suspend fun changeText(attachment: Attachment, text: String) = withContext(Dispatchers.IO) { file(attachment).writeText(text) }

    suspend fun textOf(attachment: Attachment): String = withContext(Dispatchers.IO) {
        try {
            file(attachment).readText()
        } catch (_: IOException) {
            ""
        }
    }

    /** A small version for the screen, or null when the file is gone. */
    suspend fun thumbnail(attachment: Attachment, size: Int): Bitmap? = withContext(Dispatchers.IO) {
        val path = file(attachment).path
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        options.inSampleSize = max(1, max(options.outWidth, options.outHeight) / size)
        options.inJustDecodeBounds = false
        BitmapFactory.decodeFile(path, options)
    }

    private suspend fun store(kind: Attachment.Kind, name: String, extension: String, write: (File) -> Unit): Attachment =
        withContext(Dispatchers.IO) {
            folder.mkdirs()
            val target = File(folder, "${UUID.randomUUID()}.$extension")
            try {
                runInterruptible { write(target) }
                Attachment(kind, name, target.name)
            } catch (e: Exception) {
                target.delete()
                when (e) {
                    is AttachmentException -> throw e
                    // What Android's decoders throw for damaged files.
                    is IOException, is IllegalStateException, is IllegalArgumentException, is SecurityException ->
                        throw AttachmentException(context.getString(R.string.attachment_unreadable, name))
                    else -> throw e
                }
            }
        }

    private fun nameOf(uri: Uri): String {
        if (uri.authority == "${context.packageName}.files") return context.getString(R.string.photo)
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0)
        }
        return uri.lastPathSegment.orEmpty().substringAfterLast('/')
    }

    private companion object {
        /** Models look at images in less detail than this. */
        const val MAX_IMAGE_SIZE = 1536

        /** Small letters on a photographed page need more. */
        const val MAX_READ_SIZE = 3_400

        /** Each one takes a few hundred tokens and some seconds. */
        const val MAX_SCAN_PAGES = 4
        const val MAX_STILL_SIZE = 896
    }
}
