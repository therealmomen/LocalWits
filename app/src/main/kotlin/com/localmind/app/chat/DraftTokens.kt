package com.localmind.app.chat

import android.graphics.BitmapFactory
import com.localmind.data.chat.Attachment
import com.localmind.data.chat.Message
import com.localmind.data.settings.ModelSettings
import com.localmind.engine.Engine
import com.localmind.engine.LoadConfig
import com.localmind.engine.RopeScaling
import com.localmind.engine.Senses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.ceil
import kotlin.math.min

/** A number of tokens, and whether the model itself has counted them. */
data class TokenCount(val tokens: Int, val exact: Boolean) {
    operator fun plus(other: TokenCount) = TokenCount(tokens + other.tokens, exact && other.exact)
}

/** What one file adds to the next message. */
data class FileTokens(
    /** Null when nobody can say. */
    val count: TokenCount?,
    /** How much of a long document will be sent, from 0 to 1. */
    val part: Float = 1f,
    /** Whether the model can do something with this kind of file. */
    val usable: Boolean = true,
)

/** What the files of the next message take of the model's context. */
data class DraftTokens(
    val files: Map<Attachment, FileTokens>,
    val contextSize: Int,
    /** What the context holds already: instructions, tools and the chat. */
    val before: Int,
    /** Of this, what stays when the oldest messages are left out. */
    val fixed: Int,
    /** In US dollars for one token, when it is known. */
    val price: Double?,
    /** Whether a service gets the message. Unlike the phone, it does not leave out old messages by itself. */
    val cloud: Boolean,
) {
    val total: TokenCount? = files.values.mapNotNull { it.count }.reduceOrNull(TokenCount::plus)

    /** Whether there are files whose size nobody can say. */
    val incomplete: Boolean = files.values.any { it.count == null && it.usable }

    fun share(count: TokenCount): Float = count.tokens.toFloat() / contextSize

    fun cost(count: TokenCount): Double? = price?.let { it * count.tokens }

    /** The chat, the files and a short reply. */
    val needed: Int = before + (total?.tokens ?: 0) + min(REPLY_ROOM, contextSize / 4)

    val fit: Fit = when {
        needed <= contextSize -> Fit.FITS
        needed - before + fixed > contextSize -> Fit.TOO_LARGE
        else -> Fit.LOSES_OLD_MESSAGES
    }

    enum class Fit { FITS, LOSES_OLD_MESSAGES, TOO_LARGE }

    private companion object {
        /** As in the engines. */
        const val REPLY_ROOM = 512
    }
}

/** The model that would get the next message. */
class Reader(
    val name: String,
    val contextSize: Int,
    val senses: Senses,
    /** Null while the model is not loaded. */
    val engine: Engine?,
    val cloud: Boolean,
    val price: Double? = null,
)

/** The context that a model will have, before it is loaded. */
internal fun contextSizeOf(settings: ModelSettings, trained: Int): Int {
    val wanted = settings.contextSize ?: LoadConfig().contextSize
    return if (trained > 0 && settings.ropeScaling !in listOf(RopeScaling.LINEAR, RopeScaling.YARN)) min(wanted, trained) else wanted
}

/** Characters for documents: about half of the context, with some room for languages that need more tokens. */
internal fun documentRoom(contextSize: Int) = contextSize * 3 / 2

/** A document as the model gets it. */
internal class ShownDocument(val text: String, val part: Float)

/** Each message is built again for every round of a reply, and searching a large document takes a second. */
private val excerpts: MutableMap<Triple<String, String, Int>, String> = java.util.Collections.synchronizedMap(
    object : LinkedHashMap<Triple<String, String, Int>, String>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<String, String, Int>, String>?) = size > 6
    },
)

/** Of documents that are too long, only the parts that fit the [question]. */
internal fun showDocument(name: String, whole: String, question: String, room: Int): ShownDocument {
    val fits = whole.length <= room
    val shown = if (fits) whole else excerpts.getOrPut(Triple(whole, question, room)) { DocumentSearch(whole).excerpt(question, room) }
    val note = if (fits) "" else " note=\"Only the parts that fit the question. […] marks what is missing.\""
    val places = if (PLACE.containsMatchIn(shown)) " places=\"When you use it, tell the page, sheet and row, slide or section.\"" else ""
    return ShownDocument("<document name=\"$name\"$note$places>\n$shown\n</document>\n\n", if (fits) 1f else (shown.length.toFloat() / whole.length).coerceAtMost(0.99f))
}

/** Counts what [files] would add to the next message to [reader]. */
internal suspend fun countFiles(files: List<Attachment>, reader: Reader, store: AttachmentStore): Map<Attachment, FileTokens> {
    val room = documentRoom(reader.contextSize) / files.count { it.kind == Attachment.Kind.DOCUMENT }.coerceAtLeast(1)
    return files.associateWith { file ->
        when (file.kind) {
            Attachment.Kind.DOCUMENT -> {
                val shown = withContext(Dispatchers.Default) { showDocument(file.name, store.textOf(file), "", room) }
                FileTokens(countText(shown.text, reader.engine), shown.part)
            }
            Attachment.Kind.IMAGE -> if (!reader.senses.vision) FileTokens(null, usable = false) else {
                val size = withContext(Dispatchers.IO) { sizeOf(store.file(file)) }
                val estimate = size?.let { (width, height) -> imageTokens(reader.name, width, height) }
                FileTokens(countMedia(store.file(file), reader.engine) ?: estimate?.let { TokenCount(it, exact = false) })
            }
            Attachment.Kind.FILE -> FileTokens(null, usable = false)
            Attachment.Kind.AUDIO -> if (!reader.senses.audio) FileTokens(null, usable = false) else FileTokens(countMedia(store.file(file), reader.engine))
        }
    }
}

/** While the model writes, it cannot count. Then an estimate has to do. */
private suspend fun countText(text: String, engine: Engine?): TokenCount =
    engine?.let { withTimeoutOrNull(WAIT_MILLIS) { it.countTokens(text) } }?.let { TokenCount(it, exact = true) } ?: TokenCount(estimateTokens(text), exact = false)

private suspend fun countMedia(file: File, engine: Engine?): TokenCount? =
    engine?.let { withTimeoutOrNull(WAIT_MILLIS) { it.countTokens(file) } }?.let { TokenCount(it, exact = true) }

private fun sizeOf(image: File): Pair<Int, Int>? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(image.path, options)
    return if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
}

/** English has about four letters per token; other alphabets have two or three, and Chinese, Japanese and Korean about one. */
internal fun estimateTokens(text: String): Int {
    var tokens = 0.0
    for (character in text) {
        tokens += when {
            character == ' ' -> 0.1
            character.isDigit() -> 0.8
            character.code < 0x80 && character.isLetter() -> 0.24
            character.code < 0x80 -> 0.7
            character.code in 0x2E80..0x9FFF || character.code in 0xAC00..0xD7AF -> 1.0
            else -> 0.45
        }
    }
    return ceil(tokens).toInt()
}

/** What the makers of a [model] say about pictures of this size; null for models that say nothing. */
internal fun imageTokens(model: String, width: Int, height: Int): Int? {
    val name = model.lowercase()
    fun patches(side: Int) = ceil(width / side.toDouble()).toInt() * ceil(height / side.toDouble()).toInt()
    return when {
        // Newer models look at more detail. See "Vision" in Anthropic's documentation.
        "claude" in name -> min(patches(28), if (seesInHighResolution(name)) 4_784 else 1_568)
        "gemma" in name -> 256
        "qwen" in name -> patches(28)
        "gpt-4o" in name && "mini" !in name || "gpt-4.1" in name && "mini" !in name && "nano" !in name -> {
            val shrunk = min(1.0, 768.0 / min(width, height))
            85 + 170 * ceil(width * shrunk / 512).toInt() * ceil(height * shrunk / 512).toInt()
        }
        else -> null
    }
}

/** Claude 4.7 and later. The names are like claude-opus-4-8, anthropic/claude-sonnet-5.6 or claude-3-5-haiku. */
private fun seesInHighResolution(name: String): Boolean {
    val version = Regex("claude-(?:[a-z]+-)?(\\d+)(?:[-.](\\d{1,2})(?!\\d))?").find(name) ?: return false
    val major = version.groupValues[1].toInt()
    return major > 4 || major == 4 && (version.groupValues[2].toIntOrNull() ?: 0) >= 7
}

private const val WAIT_MILLIS = 1_500L

/** What the context holds after the last of these messages. */
internal fun contextAfter(messages: List<Message>): Int {
    val last = messages.indexOfLast { (it.stats?.contextUsed ?: 0) > 0 }
    val known = messages.getOrNull(last)?.stats?.contextUsed ?: 0
    return known + messages.drop(last + 1).sumOf { estimateTokens(it.content) }
}
