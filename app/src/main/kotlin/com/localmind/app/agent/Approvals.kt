package com.localmind.app.agent

import com.localmind.data.chat.ToolRecord
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A tool that waits for the user. */
data class PendingApproval(val call: ToolRecord, val key: String, val number: Long = System.nanoTime())

enum class Approval { ALLOW, ALWAYS, DENY }

/** Asks the user about the tools of one model, one question at a time. */
class Approvals(private val scope: CoroutineScope, private val settings: SettingsRepository) {
    private val _pending = MutableStateFlow<PendingApproval?>(null)
    private var decision: CompletableDeferred<Approval>? = null

    val pending: StateFlow<PendingApproval?> = _pending.asStateFlow()

    suspend fun ask(call: ToolRecord, key: String): Boolean {
        val answer = CompletableDeferred<Approval>()
        decision = answer
        _pending.value = PendingApproval(call, key)
        try {
            return answer.await() != Approval.DENY
        } finally {
            _pending.value = null
            decision = null
        }
    }

    fun decide(callId: String, answer: Approval) {
        val waiting = _pending.value?.takeIf { it.call.id == callId } ?: return
        if (answer == Approval.ALWAYS || answer == Approval.ALLOW && isLookingUp(waiting.key) && '/' in waiting.key) {
            scope.launch { settings.changeAgent { it.copy(alwaysAllowed = it.alwaysAllowed + waiting.key) } }
        }
        decision?.complete(answer)
    }

    /** For when the work is stopped. */
    fun deny() {
        decision?.complete(Approval.DENY)
    }
}

/** What only looks something up. A spoken yes is enough for it. One yes counts for good with the tools of the user's servers, but not with the web search. */
internal fun isLookingUp(key: String) = key == AppTools.WEB_SEARCH || key == AppTools.READ_PAGE || '/' in key && !key.startsWith("run_js/") && !key.startsWith("code/")
