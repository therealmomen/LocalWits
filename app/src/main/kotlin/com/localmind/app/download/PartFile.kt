package com.localmind.app.download

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicLong

/**
 * A file that arrives in pieces, several at a time. A small journal beside it notes after every write how far each piece
 * is, so that nothing has to be fetched twice, also when Android ends the app in between.
 */
internal class PartFile private constructor(file: File, private val journalFile: File, val size: Long, val pieces: List<Piece>) : Closeable {
    /** The bytes from [start] to [end], which is the first that no longer belongs to it. Only one connection at a time fills it. */
    class Piece(val index: Int, val start: Long, val end: Long, @Volatile var done: Long) {
        val next: Long get() = start + done
        val isComplete: Boolean get() = next == end
    }

    private val data = RandomAccessFile(file, "rw")
    private val journal = RandomAccessFile(journalFile, "rw")
    private val total = AtomicLong(pieces.sumOf { it.done })

    val bytes: Long get() = total.get()

    init {
        // The gaps take no space until they are filled.
        if (data.length() != size) data.setLength(size)
    }

    fun write(piece: Piece, buffer: ByteArray, count: Int) {
        check(piece.next + count <= piece.end)
        data.channel.writeFully(ByteBuffer.wrap(buffer, 0, count), piece.next)
        piece.done += count
        // After the data, so that it never promises too much.
        journal.channel.writeFully(ByteBuffer.allocate(8).putLong(0, piece.done), (HEADER + piece.index) * 8L)
        total.addAndGet(count.toLong())
    }

    /** Without the journal, the file counts as whole. */
    fun finish() {
        check(bytes == size)
        data.fd.sync()
        close()
        journalFile.delete()
    }

    override fun close() {
        data.close()
        journal.close()
    }

    companion object {
        private const val MAGIC = 0x4C57504152545331L // LWPARTS1
        private const val HEADER = 4
        private const val LEAST_PIECE = 1L shl 20
        private const val MOST_PIECE = 32L shl 20

        private fun journalOf(file: File) = File(file.path + ".parts")

        /** How much of a file has arrived. */
        fun arrived(file: File): Long = try {
            read(journalOf(file))?.second?.sumOf { it.done } ?: file.length()
        } catch (_: IOException) {
            0
        }

        fun delete(file: File) {
            file.delete()
            journalOf(file).delete()
        }

        /** Goes on with what is there, also with the start of a file that an older version fetched in one go. */
        fun open(file: File, size: Long): PartFile {
            val journal = journalOf(file)
            val known = read(journal)?.takeIf { it.first == size }?.second
            if (known != null && file.exists()) return PartFile(file, journal, size, known)
            if (known != null || journal.exists()) delete(file) // nothing that could be trusted
            val prefix = file.length()
            val length = (size / 64).coerceIn(LEAST_PIECE, MOST_PIECE)
            val pieces = pieces(size, prefix, length)
            // It has to be complete before the file gets its full length, which would otherwise look like a whole file.
            val new = File(journal.path + ".new")
            RandomAccessFile(new, "rw").use { out ->
                out.setLength(0)
                (listOf(MAGIC, size, prefix, length) + pieces.map { it.done }).forEach(out::writeLong)
                out.fd.sync()
            }
            if (!new.renameTo(journal)) throw IOException("The download cannot be stored")
            return PartFile(file, journal, size, pieces)
        }

        private fun pieces(size: Long, prefix: Long, length: Long): List<Piece> = buildList {
            if (prefix > 0) add(Piece(0, 0, prefix, prefix))
            for (start in prefix until size step length) add(Piece(this.size, start, minOf(start + length, size), 0))
        }

        private fun read(journal: File): Pair<Long, List<Piece>>? {
            if (journal.length() < HEADER * 8) return null
            val numbers = ByteBuffer.wrap(journal.readBytes()).asLongBuffer()
            if (numbers[0] != MAGIC || numbers[3] !in LEAST_PIECE..MOST_PIECE || numbers[2] !in 0..numbers[1]) return null
            val pieces = pieces(numbers[1], numbers[2], numbers[3])
            if (numbers.limit() != HEADER + pieces.size) return null
            pieces.forEach { it.done = numbers[HEADER + it.index] }
            return if (pieces.all { it.done in 0..it.end - it.start }) numbers[1] to pieces else null
        }

        private fun FileChannel.writeFully(buffer: ByteBuffer, position: Long) {
            var at = position
            while (buffer.hasRemaining()) at += write(buffer, at)
        }
    }
}
