package com.localmind.data.hub

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What the beginning of a GGUF file tells, before the long lists of the tokenizer. */
data class GgufHead(val architecture: String?, val contextLength: Int, /** 0 when the file does not say. */ val contextBytesPerToken: Long) {
    companion object {
        /** Enough for what stands before the tokenizer in nearly every file. */
        const val BYTES = 32 * 1024

        /** Reads as far as [bytes] go. Null when this is no GGUF file. */
        fun parse(bytes: ByteArray): GgufHead? {
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val values = HashMap<String, Any>()
            try {
                if (data.int != MAGIC || data.int < 2) return null
                data.long // number of tensors
                repeat(data.long.coerceIn(0, 10_000).toInt()) {
                    val key = data.text()
                    data.value(data.int)?.let { values[key] = it }
                }
            } catch (_: BufferUnderflowException) {
                // The rest was not loaded.
            } catch (_: IllegalArgumentException) {
                // Not worth more than what was read up to here.
            }
            val architecture = values["general.architecture"] as? String
            fun number(name: String) = (values["$architecture.$name"] as? Number)?.toLong() ?: 0
            val layers = number("block_count")
            val heads = number("attention.head_count")
            val keyLength = number("attention.key_length").takeIf { it > 0 } ?: if (heads > 0) number("embedding_length") / heads else 0
            // Some models have another number of heads in each layer.
            val perLayer = values["$architecture.attention.head_count_kv"] as? List<*>
            val allHeads = perLayer?.sumOf { (it as Number).toLong() } ?: (layers * (number("attention.head_count_kv").takeIf { it > 0 } ?: heads))
            return GgufHead(architecture, number("context_length").toInt(), keyLength * allHeads * KEY_AND_VALUE_BYTES)
        }

        private fun ByteBuffer.text(): String {
            val length = long
            require(length >= 0)
            if (length > remaining()) throw BufferUnderflowException()
            return ByteArray(length.toInt()).also(::get).decodeToString()
        }

        private fun ByteBuffer.value(type: Int): Any? = when (type) {
            0, 1, 7 -> get()
            2, 3 -> short
            4, 5 -> int
            6 -> float
            8 -> text()
            9 -> {
                val items = int
                val count = long
                require(count >= 0 && items != 9)
                if (items in listOf(4, 5) && count <= 1000) {
                    List(count.toInt()) { int }
                } else {
                    for (i in 0 until count) value(items)
                    null
                }
            }
            10, 11 -> long
            12 -> double
            else -> throw IllegalArgumentException()
        }

        private const val MAGIC = 0x46554747

        /** 16 bits each. */
        private const val KEY_AND_VALUE_BYTES = 4L
    }
}
