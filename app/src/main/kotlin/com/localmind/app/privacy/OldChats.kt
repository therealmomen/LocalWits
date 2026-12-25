package com.localmind.app.privacy

import com.localmind.app.chat.AttachmentStore
import com.localmind.app.chat.Responders
import com.localmind.data.chat.ChatRepository
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Deletes chats, at the wish of the user or after the time that they have chosen. */
@Singleton
class OldChats @Inject constructor(
    private val chats: ChatRepository, private val attachments: AttachmentStore, private val responders: Responders, private val settings: SettingsRepository,
) {
    /** The chat on the screen. It must not vanish while somebody reads it. */
    @Volatile
    var onScreen: Long? = null

    private fun inUse() = responders.all.mapNotNull { it.active.value?.conversationId } + listOfNotNull(onScreen)

    private fun before(days: Int) = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong())

    suspend fun count(days: Int): Int = chats.countOld(before(days), inUse())

    suspend fun delete() {
        val days = settings.options.first().privacy.deleteChatsAfterDays
        if (days <= 0 || count(days) == 0) return
        attachments.deletingFiles { chats.deleteOld(before(days), inUse()) }
    }

    suspend fun deleteAll() {
        responders.all.forEach {
            it.closeAside()
            it.stop()
        }
        // A reply that is still being written would come back with its message.
        withTimeoutOrNull(10_000) { responders.active.first { it.isEmpty() } }
        attachments.deletingFiles { chats.deleteAll() }
    }
}
