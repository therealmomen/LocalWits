package com.localmind.engine.llamacpp

import com.localmind.engine.EngineException

/** Thrown by bridge.cpp. */
internal class NativeException(message: ByteArray) : EngineException(message.decodeToString())

/** The functions of bridge.cpp. Text is UTF-8. */
internal object LlamaNative {
    init {
        System.loadLibrary("localmind-llama")
    }

    interface LoadCallback {
        /** Returns whether loading should go on. */
        fun onProgress(progress: Float): Boolean
    }

    interface GenerateCallback {
        /** [toolCalls] is empty or a JSON list. [stats] has the order of `listener::send` in bridge.cpp. */
        fun onUpdate(content: ByteArray, thinking: ByteArray, toolCalls: ByteArray, stats: LongArray)
    }

    private var ready = false

    /** Looks for the build of ggml that fits the processor, once for all who need it. */
    @Synchronized
    fun prepare(libraryDir: String) = apply {
        if (!ready) init(libraryDir.encodeToByteArray())
        ready = true
    }

    private external fun init(libraryDir: ByteArray)
    external fun readMetadata(path: ByteArray): ByteArray
    external fun readProjector(path: ByteArray): ByteArray
    /** For the current thread and those that it starts; 0 is normal, and more gives way to other threads. */
    external fun setNice(nice: Int)
    external fun load(path: ByteArray, config: ByteArray, callback: LoadCallback): Long
    external fun info(handle: Long): ByteArray
    external fun generate(handle: Long, request: ByteArray, callback: GenerateCallback): Int
    external fun countText(handle: Long, text: ByteArray): Int

    /** A negative number means that the model does not take this file. */
    external fun countMedia(handle: Long, path: ByteArray): Int
    external fun setStopped(handle: Long, stopped: Boolean)
    external fun free(handle: Long)
    external fun loadEmbedder(path: ByteArray, threads: Int): Long
    external fun embed(handle: Long, text: ByteArray): FloatArray
    external fun freeEmbedder(handle: Long)
}
