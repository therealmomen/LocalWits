package com.localmind.vectors

import java.io.Closeable
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Thrown by vectors.c. */
class VectorException(message: String) : Exception(message)

/** The functions of vectors.c. */
internal object NativeVectors {
    init {
        System.loadLibrary("localmind-vectors")
    }

    external fun open(path: String, size: Int): Long
    external fun close(handle: Long)
    external fun replace(handle: Long, kind: Int, source: Long, length: Int, vectors: ByteArray?, size: Int)
    external fun sources(handle: Long): LongArray
    external fun nearest(handle: Long, vector: ByteArray, count: Int): LongArray
}

/**
 * Vectors of texts on the storage, searched by sqlite-vec. It compares with all of them, which takes some milliseconds
 * for 20,000, and needs next to no memory. Every number of a vector is rounded to one byte.
 */
class VectorIndex(file: File, private val size: Int) : Closeable {
    data class Source(val kind: Int, val id: Long)

    /** [similarity] is at most 1. */
    class Near(val source: Source, val piece: Int, val similarity: Float)

    private var handle = NativeVectors.open(file.path, size)

    /** Of every text the length that it had when it was added. */
    @Synchronized
    fun sources(): Map<Source, Int> = NativeVectors.sources(open()).asList().chunked(3).associate { (kind, id, length) -> Source(kind.toInt(), id) to length.toInt() }

    /** Takes the vectors of the pieces of a text in place of those it had. Without any, it is deleted. */
    @Synchronized
    fun replace(source: Source, length: Int, vectors: List<FloatArray>) {
        val bytes = ByteArray(vectors.size * size)
        vectors.forEachIndexed { index, vector -> rounded(vector).copyInto(bytes, index * size) }
        NativeVectors.replace(open(), source.kind, source.id, length, bytes, size)
    }

    @Synchronized
    fun nearest(vector: FloatArray, count: Int): List<Near> = NativeVectors.nearest(open(), rounded(vector), count).asList().chunked(4)
        .map { (kind, id, piece, similarity) -> Near(Source(kind.toInt(), id), piece.toInt(), similarity / 1e6f) }

    @Synchronized
    override fun close() {
        if (handle != 0L) NativeVectors.close(handle)
        handle = 0
    }

    private fun open(): Long = handle.also { check(it != 0L) { "closed" } }

    private fun rounded(vector: FloatArray): ByteArray {
        require(vector.size == size) { "${vector.size} numbers instead of $size" }
        return bytesOf(vector)
    }

    companion object {
        /** Vectors of length 1 have small numbers, so each is stretched until its largest number uses the whole byte. The angle stays. */
        internal fun bytesOf(vector: FloatArray): ByteArray {
            val largest = vector.maxOf { abs(it) }
            if (largest == 0f || largest.isNaN()) return ByteArray(vector.size)
            return ByteArray(vector.size) { (vector[it] / largest * 127).roundToInt().toByte() }
        }

        /** With the files that SQLite keeps beside it. */
        fun delete(file: File) = listOf("", "-wal", "-shm").forEach { File(file.path + it).delete() }
    }
}
