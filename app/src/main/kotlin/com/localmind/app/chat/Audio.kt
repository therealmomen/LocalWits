package com.localmind.app.chat

import android.Manifest
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import androidx.annotation.RequiresPermission
import com.localmind.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val MAX_SECONDS = 600

/** Writes 16-bit mono sound to a WAV file. */
internal class WavWriter(file: File, private val sampleRate: Int) : AutoCloseable {
    private val output = RandomAccessFile(file, "rw").apply {
        setLength(0)
        write(ByteArray(HEADER_BYTES)) // filled in by close()
    }
    var samples = 0L
        private set

    fun write(data: ShortArray, count: Int = data.size) {
        val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(data, 0, count)
        output.write(bytes.array())
        samples += count
    }

    override fun close() {
        val size = (samples * 2).toInt()
        val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
        header.putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
        header.put("data".toByteArray()).putInt(size)
        output.seek(0)
        output.write(header.array())
        output.close()
    }

    private companion object {
        const val HEADER_BYTES = 44
    }
}

/** Turns the sound of any audio or video file that Android can play into a WAV file. */
internal fun decodeAudio(context: Context, uri: Uri, target: File) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    var writer: WavWriter? = null
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).find {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw AttachmentException(context.getString(R.string.no_sound))
        extractor.selectTrack(track)
        val input = extractor.getTrackFormat(track)
        codec = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(input, null, null, 0)
        codec.start()

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        while (true) {
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(WAIT_MICROS)
                if (index >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                    inputDone = size < 0
                    if (inputDone) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, WAIT_MICROS)
            if (index < 0) continue
            if (info.size > 0) {
                val format = codec.getOutputFormat(index)
                val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val out = writer ?: WavWriter(target, rate).also { writer = it }
                val data = codec.getOutputBuffer(index)!!.apply {
                    position(info.offset)
                    limit(info.offset + info.size)
                }
                val isFloat = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_FLOAT
                out.write(toMono(data.order(ByteOrder.nativeOrder()), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), isFloat))
                if (out.samples > MAX_SECONDS.toLong() * rate) throw AttachmentException(context.getString(R.string.sound_too_long))
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        if (writer == null) throw AttachmentException(context.getString(R.string.no_sound))
    } finally {
        writer?.close()
        codec?.release()
        extractor.release()
    }
}

private const val WAIT_MICROS = 10_000L

internal fun toMono(data: ByteBuffer, channels: Int, isFloat: Boolean): ShortArray {
    if (isFloat) {
        val samples = data.asFloatBuffer()
        return ShortArray(samples.remaining() / channels) { frame ->
            val sum = (0 until channels).sumOf { samples[frame * channels + it].toDouble() }
            (sum / channels * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767).toShort()
        }
    }
    val samples = data.asShortBuffer()
    return ShortArray(samples.remaining() / channels) { frame ->
        ((0 until channels).sumOf { samples[frame * channels + it].toInt() } / channels).toShort()
    }
}

/** Records the microphone into [target] until the coroutine is cancelled or the time is up. */
@RequiresPermission(Manifest.permission.RECORD_AUDIO)
internal suspend fun recordAudio(target: File) = withContext(Dispatchers.IO) {
    val rate = 16_000 // what speech models listen to
    val bufferBytes = maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), rate)
    val recorder = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes,
    )
    try {
        if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IOException("The microphone is not available")
        WavWriter(target, rate).use { writer ->
            recorder.startRecording()
            val buffer = ShortArray(rate / 10)
            while (currentCoroutineContext().isActive && writer.samples < MAX_SECONDS.toLong() * rate) {
                val count = recorder.read(buffer, 0, buffer.size)
                if (count < 0) throw IOException("The microphone stopped working")
                writer.write(buffer, count)
            }
            recorder.stop()
        }
    } finally {
        recorder.release()
    }
}
