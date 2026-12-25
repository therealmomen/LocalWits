package com.localmind.engine

/**
 * Whether models leave enough of the processors to the screen and the other apps. That costs them speed, so they give way fully only
 * while something can move on the screen: after a touch, and whenever something else than the window of the app has the focus.
 */
object Smoothness {
    @Volatile
    var wanted = true

    /** Is told for how many milliseconds models have to be careful from now on; [ALWAYS] until the next call. */
    @Volatile
    var listener: ((millis: Long) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(if (inFront) AFTER_TOUCH_MILLIS else ALWAYS)
        }

    /** The window of the app is in front, without a keyboard. Before anybody says so, it may be another app. */
    @Volatile
    private var alone = false

    /** A window of the app itself that covers the whole screen, as in a spoken conversation. It takes the focus away, but is no other app. */
    @Volatile
    private var covered = false

    private val inFront get() = alone || covered

    fun alone(value: Boolean) = change { alone = value }

    fun covered(value: Boolean) = change { covered = value }

    private fun change(set: () -> Unit) {
        val before = inFront
        set()
        if (inFront != before) listener?.invoke(if (inFront) AFTER_TOUCH_MILLIS else ALWAYS)
    }

    fun touched() {
        if (inFront) listener?.invoke(AFTER_TOUCH_MILLIS)
    }

    const val ALWAYS = -1L

    /** So long can a list roll on after a swipe. */
    const val AFTER_TOUCH_MILLIS = 3_000L
}
