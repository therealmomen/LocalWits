package com.localmind.app.model

import com.localmind.data.model.Usage
import com.localmind.engine.Engine
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationStats
import com.localmind.engine.GenerationUpdate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.LocalDate

/** Tells [onDone] what every reply took, whoever asked for it, also when it was stopped. */
internal class CountingEngine(private val engine: Engine, private val onDone: (GenerationStats) -> Unit) : Engine by engine {
    override fun generate(request: GenerationRequest): Flow<GenerationUpdate> = flow {
        var last: GenerationStats? = null
        try {
            engine.generate(request).collect {
                last = it.stats
                emit(it)
            }
        } finally {
            last?.takeIf { it.replyTokens > 0 || it.promptTokens > 0 }?.let(onDone)
        }
    }
}

internal fun usageOf(model: String, stats: GenerationStats, day: Long = LocalDate.now().toEpochDay()) = Usage(
    day, stats.remote?.service.orEmpty(), model, requests = 1, promptTokens = stats.promptTokens.toLong(), cachedTokens = stats.cachedTokens.toLong(),
    replyTokens = stats.replyTokens.toLong(), thinkingTokens = stats.remote?.thinkingTokens?.toLong() ?: 0, replyMillis = stats.replyMillis, promptMillis = stats.promptMillis,
    cost = stats.remote?.cost,
)
