package com.localmind.engine.litert

import com.localmind.engine.EngineException
import com.localmind.engine.RecommendedSampling
import com.localmind.engine.Senses
import com.localmind.engine.ThinkingLevel
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * What a .litertlm file states about itself at its beginning. LiteRT-LM can tell some of this too, but only for a
 * complete file, and it misses thinking and tools that show only in the chat template.
 */
data class ModelHeader(
    /** Whether the file writes text; there are also files for embeddings, speech and pictures. */
    val writesText: Boolean,
    /** Whether the file was prepared for the AI chip of one processor, and runs nowhere else. */
    val needsAiChip: Boolean,
    val madeForBrowsers: Boolean,
    val cpuOnly: Boolean,
    val senses: Senses,
    /** Whether there is an MTP drafter, a small second model for speculative decoding, which makes writing faster. */
    val hasDrafter: Boolean,
    /** 0 when the file does not say. */
    val contextLength: Int,
    val supportsTools: Boolean,
    val thinkingLevels: List<ThinkingLevel>,
    /** The marks around thoughts, when the template uses some and the file does not declare them. */
    val undeclaredThoughts: Pair<String, String>?,
    val recommended: RecommendedSampling,
    /** The oldest LiteRT-LM that can run it; empty when the file does not say. */
    val minRuntime: String,
    /** The family the file is made for; null when it does not say or is of no particular one. */
    val architecture: String?,
    /** Empty when the file has none. */
    val template: String,
) {
    companion object {
        /** This many bytes from the beginning are enough for nearly every model. */
        const val USUAL_BYTES = 32 * 1024

        private const val START = 32
        private val THINKER = Regex("think|reason|[-_]r1", RegexOption.IGNORE_CASE)
        private const val MAX_BYTES = 8L shl 20
        private val MAGIC = "LITERTLM".encodeToByteArray()

        fun read(file: File, name: String = file.name): ModelHeader = RandomAccessFile(file, "r").use { source ->
            parse(name) { size ->
                if (size > source.length()) throw EOFException()
                ByteArray(size).also {
                    source.seek(0)
                    source.readFully(it)
                }
            }
        }

        /** [read] returns the first bytes of the file, as many as asked for. */
        fun parse(name: String, read: (Int) -> ByteArray): ModelHeader = try {
            val start = read(START)
            if (!start.copyOf(MAGIC.size).contentEquals(MAGIC)) throw NotAModel()
            val end = ByteBuffer.wrap(start).order(ByteOrder.LITTLE_ENDIAN).getLong(24)
            val sections = Tables(read(checked(end))).sections()
            val metadata = sections.find { it.type == TYPE_LLM }?.let { section ->
                read(checked(section.end)).copyOfRange(checked(section.begin), checked(section.end))
            }
            header(name, sections, metadata?.let(::Fields))
        } catch (_: IndexOutOfBoundsException) {
            throw NotAModel()
        } catch (_: IllegalArgumentException) {
            throw NotAModel()
        } catch (_: EOFException) {
            throw NotAModel()
        }

        private fun checked(position: Long): Int {
            if (position !in 0..MAX_BYTES) throw NotAModel()
            return position.toInt()
        }

        private fun header(name: String, sections: List<Section>, metadata: Fields?): ModelHeader {
            val parts = sections.mapNotNull { it.modelType }.toSet()
            val template = metadata?.text(7).orEmpty()
            val channels = metadata?.messages(8).orEmpty().mapNotNull { it.text(1) }
            val marks = listOf("<|channel>thought\n" to "<channel|>", "<think>" to "</think>")
                .find { (open, _) -> open.substringBefore("thought\n") in template }
            val switch = "enable_thinking" in template || metadata?.number(11) == 1L
            val declared = channels.any { it == "thought" || it == "thinking" }
            // Some files declare thoughts for a whole family of models. Without a switch, only the name tells them apart.
            val thinks = (switch && (declared || marks != null)) || (declared && THINKER.containsMatchIn(name))
            val browser = "tf_lite_artisan_text_decoder" in parts
            val sampler = metadata?.messages(4)?.firstOrNull()
            return ModelHeader(
                // Older files do not name their parts.
                writesText = metadata != null && (parts.isEmpty() || MAIN_PART in parts || browser),
                needsAiChip = "tf_lite_aux" in parts || sections.any { it.constraint == "npu" },
                madeForBrowsers = browser,
                cpuOnly = sections.any { it.modelType == MAIN_PART && it.constraint == "cpu" },
                senses = Senses(vision = "tf_lite_vision_encoder" in parts, audio = "tf_lite_audio_encoder_hw" in parts),
                hasDrafter = "tf_lite_mtp_drafter" in parts,
                contextLength = metadata?.number(5)?.toInt() ?: 0,
                supportsTools = metadata?.number(12) == 1L || Regex("""\btools\b""") in template,
                thinkingLevels = when {
                    !thinks -> emptyList()
                    switch -> ThinkingLevel.entries
                    else -> ThinkingLevel.entries - ThinkingLevel.OFF
                },
                undeclaredThoughts = marks.takeIf { thinks && channels.isEmpty() },
                recommended = RecommendedSampling(
                    temperature = sampler?.decimal(4),
                    topK = sampler?.number(2)?.toInt()?.takeIf { it > 0 },
                    topP = sampler?.decimal(3)?.takeIf { it > 0 },
                ),
                minRuntime = metadata?.text(14).orEmpty(),
                architecture = metadata?.messages(6)?.firstOrNull()?.let { type -> FAMILIES.entries.find { type.has(it.key) }?.value },
                template = template,
            )
        }

        /** By their numbers in llm_model_type.proto of LiteRT-LM. */
        private val FAMILIES = mapOf(
            2 to "Gemma 3n", 3 to "FunctionGemma", 4 to "Gemma 3", 5 to "Qwen 3", 7 to "Qwen 2.5", 8 to "Gemma 4", 9 to "FastVLM",
            11 to "LFM2", 12 to "MiniCPM5", 13 to "MiniCPM-V 4", 14 to "Qwen 4",
        )

        private const val MAIN_PART = "tf_lite_prefill_decode"
        private const val TYPE_LLM = 5
    }
}

class NotAModel : EngineException("This is not a LiteRT-LM model, or the file is damaged")

private class Section(val type: Int, val begin: Long, val end: Long, val modelType: String?, val constraint: String?)

/** Just enough of the FlatBuffers format for the list of sections, see litertlm_header_schema.fbs in LiteRT-LM. */
private class Tables(bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    fun sections(): List<Section> {
        val root = follow(ROOT)
        val metadata = follow(required(root, 1))
        return items(required(metadata, 0)).map { section ->
            val texts = field(section, 0)?.let(::items).orEmpty().mapNotNull { pair ->
                val type = field(pair, 1)?.let { data.get(it).toInt() }
                if (type == TYPE_STRING) text(required(pair, 0)) to text(required(follow(required(pair, 2)), 0)) else null
            }.toMap()
            Section(
                type = field(section, 3)?.let { data.get(it).toInt() } ?: 0,
                begin = field(section, 1)?.let(data::getLong) ?: 0,
                end = field(section, 2)?.let(data::getLong) ?: 0,
                modelType = texts["model_type"]?.lowercase(),
                constraint = texts["backend_constraint"]?.lowercase(),
            )
        }
    }

    private fun follow(at: Int) = at + data.getInt(at)

    private fun field(table: Int, index: Int): Int? {
        val layout = table - data.getInt(table)
        if (4 + 2 * index >= data.getShort(layout)) return null
        return data.getShort(layout + 4 + 2 * index).toInt().takeIf { it != 0 }?.let { table + it }
    }

    private fun required(table: Int, index: Int) = field(table, index) ?: throw IllegalArgumentException()

    private fun items(at: Int): List<Int> {
        val list = follow(at)
        val count = data.getInt(list)
        require(count in 0..1000)
        return List(count) { follow(list + 4 + 4 * it) }
    }

    private fun text(at: Int): String {
        val start = follow(at)
        val length = data.getInt(start)
        require(length in 0..data.capacity())
        return ByteArray(length).also { bytes -> for (i in bytes.indices) bytes[i] = data.get(start + 4 + i) }.decodeToString()
    }

    private companion object {
        const val ROOT = 32
        const val TYPE_STRING = 9
    }
}

/** The fields of a Protocol Buffers message, see llm_metadata.proto in LiteRT-LM. */
private class Fields(private val bytes: ByteArray) {
    private val numbers = mutableMapOf<Int, Long>()
    private val blocks = mutableMapOf<Int, MutableList<ByteArray>>()
    private var at = 0

    init {
        while (at < bytes.size) {
            val key = varint().toInt()
            val field = key ushr 3
            when (key and 7) {
                0 -> numbers[field] = varint()
                1 -> at += 8
                2 -> {
                    val length = varint()
                    require(length in 0..bytes.size - at)
                    blocks.getOrPut(field, ::mutableListOf) += bytes.copyOfRange(at, at + length.toInt())
                    at += length.toInt()
                }
                5 -> {
                    numbers[field] = ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong()
                    at += 4
                }
                else -> throw IllegalArgumentException()
            }
        }
    }

    fun has(field: Int) = field in blocks
    fun number(field: Int): Long? = numbers[field]
    fun decimal(field: Int): Float? = numbers[field]?.let { Float.fromBits(it.toInt()) }
    fun text(field: Int): String? = blocks[field]?.last()?.decodeToString()
    fun messages(field: Int): List<Fields> = blocks[field].orEmpty().map(::Fields)

    private fun varint(): Long {
        var value = 0L
        for (shift in 0..63 step 7) {
            val byte = bytes[at++].toLong()
            value = value or ((byte and 127) shl shift)
            if (byte >= 0) return value
        }
        throw IllegalArgumentException()
    }
}
