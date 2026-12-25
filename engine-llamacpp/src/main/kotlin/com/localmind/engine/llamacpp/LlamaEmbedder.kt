package com.localmind.engine.llamacpp

import android.content.Context
import com.localmind.engine.EngineException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/** Turns texts into vectors that are near each other when the texts mean similar things. It works beside the [LlamaEngine]. */
class LlamaEmbedder(context: Context) {
    private val libraryDir = context.applicationInfo.nativeLibraryDir
    private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "embedder") }.asCoroutineDispatcher()
    private val native: LlamaNative by lazy { LlamaNative.prepare(libraryDir) }
    private var handle = 0L // only the thread of the dispatcher uses it

    /** Loads the model if it is not loaded yet. Throws an [EngineException] when the file is something else. */
    suspend fun load(file: File) = withContext(dispatcher) {
        if (handle == 0L) handle = native.loadEmbedder(file.path.encodeToByteArray(), THREADS)
    }

    /** Null when no model is loaded. */
    suspend fun embed(text: String): FloatArray? = withContext(dispatcher) {
        if (handle == 0L) null else native.embed(handle, text.encodeToByteArray())
    }

    suspend fun unload() = withContext(dispatcher) {
        if (handle != 0L) native.freeEmbedder(handle)
        handle = 0
    }

    private companion object {
        const val THREADS = 2
    }
}
