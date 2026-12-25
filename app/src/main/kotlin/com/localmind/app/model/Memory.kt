package com.localmind.app.model

import android.app.ActivityManager
import android.content.Context
import android.text.format.Formatter
import com.localmind.data.model.InstalledModel
import com.localmind.engine.FlashAttention
import com.localmind.engine.LoadConfig
import com.localmind.engine.RopeScaling

/** Working memory of the engine, on top of the model and its context. */
private const val OVERHEAD_BYTES = 300_000_000L

/** What a model takes when it is loaded, roughly. */
fun memoryNeeded(model: InstalledModel, config: LoadConfig): Long =
    memoryNeeded(model.sizeBytes + model.projectorBytes, model.contextLength, model.contextBytesPerToken, config)

/** [contextLength] and [contextBytesPerToken] are 0 when they are not known. */
fun memoryNeeded(fileBytes: Long, contextLength: Int, contextBytesPerToken: Long, config: LoadConfig): Long {
    val stretched = config.ropeScaling == RopeScaling.LINEAR || config.ropeScaling == RopeScaling.YARN
    val tokens = if (contextLength > 0 && !stretched) minOf(config.contextSize, contextLength) else config.contextSize
    // 8 bits and a scale per 32 values, instead of 16 bits. Without flash attention only half of it can be compressed.
    val share = when {
        !config.compressContext -> 64
        config.flashAttention == FlashAttention.OFF -> (34 + 64) / 2
        else -> 34
    }
    val context = contextBytesPerToken * tokens * share / 64
    return fileBytes + context + OVERHEAD_BYTES
}

/** The largest model file that this phone can run well, with room left for Android and other apps. */
fun largestFittingModel(context: Context): Long = memoryInfo(context).totalMem * 6 / 10 - OVERHEAD_BYTES

fun memoryInfo(context: Context): ActivityManager.MemoryInfo =
    ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)

fun formatBytes(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)
