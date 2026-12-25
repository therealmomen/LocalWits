package com.localmind.engine.litert

import android.util.Log
import com.localmind.engine.Smoothness
import java.io.File

/** Decides how a model shares the graphics processor with the screen, see share.cpp. */
object GpuShare {
    /** As the driver does it, with a low priority, or with a low priority and in short pieces. */
    enum class Mode { OFF, LOW, SLICES }

    /** Only for measuring: a way that is used in place of what fits. */
    @Volatile
    var forced: Mode? = null

    /** Only for measuring: whether a model with a drafter uses it. */
    @Volatile
    var drafts = true

    /** Null when it works, or else why not. Models then run as they would without this. */
    private val problem: String? by lazy {
        try {
            System.loadLibrary("shareloader")
            begin().ifEmpty { null }
        } catch (e: UnsatisfiedLinkError) {
            e.message.orEmpty()
        }.also { if (it != null) Log.w("GpuShare", it) else Smoothness.listener = ::setCareful }
    }

    /** Has to come before a model is loaded. [costs] is where the app keeps what the work of this model costs on this phone. */
    internal fun begin(costs: File) {
        if (problem == null) beginModel(costs.path)
    }

    internal fun save(costs: File) {
        if (problem == null) saveModel(costs.path)
    }

    /**
     * Has to come before LiteRT-LM looks for the driver for the first time, because it keeps its queues, and then whenever it may have
     * changed whether somebody looks at the screen. Applies at once.
     */
    internal fun share(inPieces: Boolean) {
        if (problem == null) setMode((forced ?: if (inPieces) Mode.SLICES else Mode.LOW).ordinal)
    }

    /** Only for measuring. */
    fun tune(what: Int, value: Int) {
        if (problem == null) setKnob(what, value)
    }

    fun describe(): String = problem ?: report()

    private external fun begin(): String
    private external fun beginModel(path: String)
    private external fun saveModel(path: String)
    private external fun setCareful(millis: Long)
    private external fun setMode(mode: Int)
    private external fun setKnob(what: Int, value: Int)
    private external fun report(): String
}
