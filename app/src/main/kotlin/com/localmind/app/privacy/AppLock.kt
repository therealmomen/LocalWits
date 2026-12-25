package com.localmind.app.privacy

import android.os.SystemClock
import com.localmind.app.di.AppScope
import com.localmind.data.settings.Privacy
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the app waits for a fingerprint or the like. Every start of the app begins locked, if the user wants a lock at all. */
@Singleton
class AppLock internal constructor(private val scope: CoroutineScope, private val settings: SettingsRepository, private val clock: () -> Long) {

    @Inject
    constructor(@AppScope scope: CoroutineScope, settings: SettingsRepository) : this(scope, settings, SystemClock::elapsedRealtime)

    private val opened = MutableStateFlow(false)
    private val privacy = settings.options.map { it.privacy }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Null until the settings have been read. */
    val locked: StateFlow<Boolean?> = combine(privacy, opened) { privacy, opened -> privacy?.let { it.appLock && !opened } }.stateIn(scope, SharingStarted.Eagerly, null)

    /** When the user left the app, or null while it is in front. */
    @Volatile
    private var leftAt: Long? = null
    private var timer: Job? = null

    /** The time counts, because [locked] can be late after the phone has slept. */
    fun isLocked(): Boolean {
        val now = privacy.value ?: return true
        return now.appLock && (!opened.value || isOver(now))
    }

    private fun isOver(privacy: Privacy): Boolean {
        val left = leftAt ?: return false
        return privacy.lockAfterMinutes >= 0 && clock() - left >= privacy.lockAfterMinutes * 60_000L
    }

    /** The user has shown who they are. */
    fun open() {
        leftAt = null
        opened.value = true
    }

    /** The user is leaving. Android needs seconds until it stops the app, and the user may be back before. */
    fun leaving() {
        leftAt = clock()
    }

    /** It was only a dialog of Android. */
    fun stay() {
        leftAt = null
    }

    /** The app has gone to the background. */
    fun leave() {
        val now = privacy.value?.takeIf { it.appLock && opened.value } ?: return
        if (leftAt == null) leftAt = clock()
        if (now.lockAfterMinutes == 0) opened.value = false
        if (now.lockAfterMinutes > 0) timer = scope.launch {
            delay(now.lockAfterMinutes * 60_000L)
            opened.value = false
        }
    }

    /** The app is in front again. */
    fun enter() {
        timer?.cancel()
        if (privacy.value?.let(::isOver) == true) opened.value = false
        leftAt = null
    }

    /**
     * Whether notifications say nothing about chats. With a lock they never do: they stay when Android ends the app, and
     * then nobody could take the text away again.
     */
    suspend fun hidesText(): Boolean = settings.options.first().privacy.let { it.hideNotificationText || it.appLock }
}
