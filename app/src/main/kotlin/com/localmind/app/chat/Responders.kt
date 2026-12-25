package com.localmind.app.chat

import com.localmind.app.model.ModelRunner
import com.localmind.app.model.Runners
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

/** One [ChatResponder] for each of the [Runners], so that a chat with a service and one with the phone go on at the same time. */
@Singleton
class Responders @Inject constructor(runners: Runners, factory: ChatResponder.Factory) {
    val all: List<ChatResponder> = runners.all.map(factory::create)

    /** All replies that are being written. */
    val active: Flow<List<ActiveReply>> = combine(all.map { it.active }) { it.filterNotNull() }

    fun of(runner: ModelRunner): ChatResponder = all.first { it.runner === runner }

    /** The one that is writing in this chat. */
    fun writing(conversationId: Long?): ChatResponder? = all.find { conversationId != null && it.active.value?.conversationId == conversationId }
}
