package com.localmind.app.model

import com.localmind.app.remote.isRemote
import com.localmind.data.chat.Message
import com.localmind.data.chat.ToolRecord
import com.localmind.data.model.InstalledModel
import com.localmind.engine.LoadConfig

/** What suits a phone: [quick] and [strong] are among the models that the user has, and may be the same one or missing. */
data class PhoneAdvice(val largestFile: Long, val quick: InstalledModel?, val strong: InstalledModel?, val contextSize: Int)

private val CONTEXTS = listOf(32_768, 16_384, 8_192, 4_096, 2_048)

fun adviceFor(models: List<InstalledModel>, largestFile: Long, memory: Long): PhoneAdvice {
    val fitting = models.filter { !it.isRemote && it.sizeBytes + it.projectorBytes <= largestFile }
    val strong = fitting.maxByOrNull { it.parameters }
    // Without its size per token, nobody knows what a longer context would take.
    val context = strong?.takeIf { it.contextBytesPerToken > 0 }?.let { model ->
        CONTEXTS.firstOrNull { (model.contextLength == 0 || it <= model.contextLength) && memoryNeeded(model, LoadConfig(contextSize = it)) <= memory * 6 / 10 }
    } ?: LoadConfig().contextSize
    return PhoneAdvice(largestFile, fitting.minByOrNull { it.sizeBytes }, strong, context)
}

/** The next better model for a question that [current] cannot answer: first on the phone, and online only when the user allows that at all. */
fun strongerModel(current: InstalledModel?, models: List<InstalledModel>, largestFile: Long, online: Boolean): InstalledModel? {
    if (current == null || current.isRemote) return null
    return models.filter { !it.isRemote && it.id != current.id && it.parameters > current.parameters * 3 / 2 && it.sizeBytes + it.projectorBytes <= largestFile }.minByOrNull { it.parameters }
        ?: models.firstOrNull { it.isRemote }?.takeIf { online }
}

/** Whether a reply looks as if the question was too hard: an error, nothing but failed tools, or the user had to ask for it again. */
fun seemsTooHard(reply: Message, versions: Int): Boolean {
    val calls = reply.steps.flatMap { it.calls }
    return versions > 1 || reply.error != null || reply.content.isBlank() || calls.isNotEmpty() && calls.all { it.state == ToolRecord.State.FAILED }
}
