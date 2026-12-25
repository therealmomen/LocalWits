package com.localmind.app.chat

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.scale
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.IOException

/** What was read in a picture, and how sure of it the recognition is, from 0 to 100. */
internal data class ReadText(val text: String, val sure: Int)

/** Reads printed English and Arabic in pictures with Tesseract, on the phone. Close it after use, as it holds some 50 MB. */
internal class TextRecognition(context: Context, languages: String = "eng+ara", mode: Int = TessBaseAPI.PageSegMode.PSM_AUTO) : AutoCloseable {
    private val tesseract = TessBaseAPI()

    init {
        val folder = File(context.noBackupFilesDir, "tesseract")
        // It wants files in a folder with this name.
        val data = File(folder, "tessdata").apply { mkdirs() }
        for (language in languages.split('+')) {
            val target = File(data, "$language.traineddata")
            if (target.exists()) continue
            // So that a copy that was broken off is not taken for a whole one.
            val part = File(data, "$language.part")
            context.assets.open("tessdata/$language.traineddata").use { from -> part.outputStream().use { from.copyTo(it) } }
            if (!part.renameTo(target)) throw IOException(target.path)
        }
        if (!tesseract.init(folder.path, languages)) {
            tesseract.recycle()
            throw IOException("The text recognition does not start")
        }
        // By itself it takes the page for one block of text, and leaves out lines that do not fit into it.
        tesseract.pageSegMode = mode
    }

    /**
     * Tesseract silently leaves out some lines of Arabic. Which ones depends on the size of the letters, so an Arabic page
     * is read a second time in a smaller size, and the reading with more text is kept.
     */
    fun read(picture: Bitmap): ReadText {
        val first = readOnce(picture)
        val largest = maxOf(picture.width, picture.height)
        if (!isArabic(first.text) || largest <= SMALLER * 1.2f) return first
        val smaller = picture.scale(maxOf(1, picture.width * SMALLER / largest), maxOf(1, picture.height * SMALLER / largest))
        val second = readOnce(smaller)
        smaller.recycle()
        return if (second.sure >= SURE && second.text.length > first.text.length) second else first
    }

    private fun readOnce(picture: Bitmap): ReadText {
        val fitting = if (picture.config == Bitmap.Config.ARGB_8888) picture else picture.copy(Bitmap.Config.ARGB_8888, false)
        tesseract.setImage(fitting)
        val text = withoutArabicNumbers(tidy(tesseract.utF8Text.orEmpty()))
        val sure = if (text.isEmpty()) 0 else tesseract.meanConfidence()
        tesseract.clear()
        if (fitting !== picture) fitting.recycle()
        return ReadText(text, sure)
    }

    override fun close() = tesseract.recycle()

    companion object {
        /** Below this, it saw letters in something that is no text. */
        const val SURE = 45

        /** Pixels on the longer side; about 175 dots per inch for a page of A4. */
        private const val SMALLER = 2_040
    }
}

/** More than the few letters that it sometimes sees in other things. */
internal fun isArabic(text: String): Boolean = text.count { it in '\u0621'..'\u064A' } >= 10

/** What a model has to know about recognized text. */
internal fun recognitionNote(text: String): String =
    "The text was recognized in a picture, so single letters may be wrong." + if (isArabic(text)) " $ARABIC_NOTE" else ""

private const val NO_NUMBER = "[unreadable number]"

internal const val ARABIC_NOTE = "Lines of Arabic may be missing, and numbers in Arabic digits cannot be read: " +
    "where it says $NO_NUMBER, tell the user to look at the original."

/**
 * In tests, not one number in Arabic digits was read correctly, and the results looked like real amounts, which models then repeated.
 * No number is better than a wrong one.
 */
internal fun withoutArabicNumbers(text: String): String = ARABIC_NUMBER.replace(text, NO_NUMBER)

private val ARABIC_NUMBER = Regex("[0-9.,/+-]*[\u0660-\u0669][0-9\u0660-\u0669.,/+-]*")

/** Without the marks for the direction of the text, spaces at the ends of lines, and more than one empty line. */
internal fun tidy(text: String): String =
    text.replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\u000C]"), "").lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
