package com.localmind.app.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.localmind.data.chat.Attachment
import java.io.IOException
import java.util.Locale

/** Each still takes a few hundred tokens and some seconds. */
private const val MAX_STILLS = 6

/** Moments of a video of this length, in milliseconds: a short one needs fewer. Never the very first, which is often black. */
internal fun stillTimes(duration: Long): List<Long> {
    val count = (duration / 2_000).toInt().coerceIn(1, MAX_STILLS)
    return List(count) { duration * (2 * it + 1) / (2 * count) }
}

/** 75 seconds are "1:15". */
internal fun clock(millis: Long): String {
    val seconds = millis / 1_000
    return if (seconds < 3_600) "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60) else "%d:%02d:%02d".format(Locale.ROOT, seconds / 3_600, seconds / 60 % 60, seconds % 60)
}

/** Gives stills that are spread over the whole video, each with its moment. Returns whether there is sound as well. */
internal fun videoStills(context: Context, uri: Uri, size: Int, onStill: (Long, Bitmap) -> Unit): Boolean {
    val video = MediaMetadataRetriever()
    try {
        video.setDataSource(context, uri)
        fun number(key: Int) = video.extractMetadata(key)?.toLongOrNull() ?: 0
        val duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
        for (time in stillTimes(duration)) {
            // Keeps the shape of the picture, and never makes it larger.
            video.getScaledFrameAtTime(time * 1_000, MediaMetadataRetriever.OPTION_CLOSEST, size, size)?.let { onStill(time, it) }
        }
        return video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
    } catch (e: RuntimeException) { // for files that it cannot read
        throw IOException(e)
    } finally {
        video.release()
    }
}

/** Models mix up which picture was when, unless each one shows it: measured with Gemma 4 E2B. */
internal fun withTime(still: Bitmap, time: String): Bitmap {
    val picture = still.copy(Bitmap.Config.ARGB_8888, true)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = maxOf(picture.width, picture.height) / 16f; color = Color.WHITE }
    val pad = paint.textSize / 3
    val canvas = Canvas(picture)
    canvas.drawRect(0f, 0f, paint.measureText(time) + 2 * pad, paint.textSize + 2 * pad, Paint().apply { color = Color.BLACK })
    canvas.drawText(time, pad, pad + paint.textSize * 0.85f, paint)
    return picture
}

private val STILL = Regex("(.+), ((?:\\d+:)?\\d+:\\d\\d)")

/** Tells the model which pictures belong together and when each was: "club.mp4" to "0:05, 0:15". */
internal fun stillsIn(files: List<Attachment>): Map<String, String> = files.filter { it.kind == Attachment.Kind.IMAGE }
    .mapNotNull { STILL.matchEntire(it.name)?.destructured }
    .groupBy({ (video, _) -> video }, { (_, time) -> time }).mapValues { it.value.joinToString() }
