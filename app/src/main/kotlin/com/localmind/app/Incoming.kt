package com.localmind.app

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** What another app has shared, or a shortcut has asked for. It goes into a new chat. */
class Shared(val text: String, val files: List<Uri>, val type: String, val listen: Boolean)

@Singleton
class Incoming @Inject constructor() {
    private val _shared = MutableStateFlow<Shared?>(null)
    val shared: StateFlow<Shared?> = _shared.asStateFlow()

    /** Whether to show the goals. */
    val showGoals = MutableStateFlow(false)

    /** Whether the user sees the app. */
    val onScreen = MutableStateFlow(false)

    /** The chat of a notification. */
    val openChat = MutableStateFlow<Long?>(null)

    fun receive(intent: Intent) {
        if (intent.action == OPEN_CHAT) openChat.value = intent.getLongExtra(CHAT_ID, 0).takeIf { it > 0 }
        if (intent.action == GOALS) showGoals.value = true
        _shared.value = when (intent.action) {
            NEW_CHAT -> Shared("", emptyList(), "", listen = false)
            TALK -> Shared("", emptyList(), "", listen = true)
            Intent.ACTION_SEND -> Shared(
                intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty(),
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)).filter(::isForeign), intent.type.orEmpty(), listen = false,
            )
            Intent.ACTION_SEND_MULTIPLE -> Shared(
                intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty(),
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filter(::isForeign).take(MAX_FILES),
                intent.type.orEmpty(), listen = false,
            )
            else -> return
        }
    }

    /** Another app must not get at the files of this one by sharing their addresses. */
    private fun isForeign(uri: Uri) = uri.scheme == "content" && uri.authority?.startsWith(BuildConfig.APPLICATION_ID) != true

    fun take(): Shared? = _shared.value.also { _shared.value = null }

    companion object {
        /** From a notification about a goal. */
        const val GOALS = "com.localmind.app.GOALS"
        const val OPEN_CHAT = "com.localmind.app.OPEN_CHAT"
        const val CHAT_ID = "chat"
        private const val NEW_CHAT = "com.localmind.app.NEW_CHAT"
        private const val TALK = "com.localmind.app.TALK"
        private const val MAX_FILES = 10
    }
}
