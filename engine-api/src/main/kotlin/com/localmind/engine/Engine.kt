package com.localmind.engine

import kotlinx.coroutines.flow.Flow
import java.io.File

/** Runs one kind of model file. An engine holds at most one loaded model. */
interface Engine {
    /** File extensions this engine can open, in lower case and without the dot. */
    val extensions: Set<String>

    /** The settings that make a difference with this engine. */
    val options: Set<EngineOption>

    /** Reads what the file says about itself, without loading the model. */
    suspend fun readMetadata(file: File): ModelMetadata

    /** Reads what a separate vision or audio part can do. Throws when the file is something else. */
    suspend fun readProjector(file: File): Senses

    /** Loads a model in place of the current one. Cancelling the caller stops the loading. */
    suspend fun load(file: File, config: LoadConfig, onProgress: (Float) -> Unit): LoadedModel

    /**
     * Writes the next reply of a conversation. Every item replaces the one before it, and the last one has a
     * [GenerationUpdate.stopReason]. Cancelling the collector stops the model.
     */
    fun generate(request: GenerationRequest): Flow<GenerationUpdate>

    /**
     * Reads everything of [request] while the user still speaks or writes. A request with these messages and one more then begins at
     * once. Engines that cannot do it do nothing.
     */
    suspend fun readAhead(request: GenerationRequest) = Unit

    /** How many tokens the loaded model needs for [text], or null when the engine cannot tell in advance. */
    suspend fun countTokens(text: String): Int? = null

    /** The same for a picture or a sound that is given to the model. */
    suspend fun countTokens(media: File): Int? = null

    /** Ends the current reply early. The flow still delivers its last item. */
    fun stop()

    suspend fun unload()

    /** Storage taken by what the engine has prepared to load this model faster. */
    fun preparedBytes(file: File): Long = 0

    /** Deletes what was prepared for a model file that is being deleted. */
    suspend fun forget(file: File) = Unit
}

/** Settings that not every engine has. */
enum class EngineOption { PROCESSOR, MIN_P, BATCH_SIZE, BATCH_THREADS, COMPRESS_CONTEXT, GUESS_AHEAD, PROJECTOR, MIROSTAT, FLASH_ATTENTION, LOAD_MODE, ROPE }

/** The message is meant for the user. */
open class EngineException(message: String) : Exception(message)
