package com.localmind.app.lab

import com.localmind.app.model.Runners
import com.localmind.app.problems.Problems
import android.content.Context
import android.os.Debug
import com.localmind.app.R
import com.localmind.app.di.AppScope
import com.localmind.app.model.ModelRunner
import com.localmind.app.model.RunnerState
import com.localmind.app.model.batteryCelsius
import com.localmind.data.model.Benchmark
import com.localmind.data.model.BenchmarkDao
import com.localmind.data.model.InstalledModel
import com.localmind.engine.EngineException
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationStats
import com.localmind.engine.LoadConfig
import com.localmind.engine.Processor
import com.localmind.engine.PromptMessage
import com.localmind.engine.StopReason
import com.localmind.engine.ThinkingLevel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

enum class Compare { NOTHING, CORES, PROCESSOR }

data class BenchmarkPlan(val promptTokens: Int = 512, val replyTokens: Int = 128, val runs: Int = 3, val compare: Compare = Compare.NOTHING)

sealed interface BenchmarkState {
    data object Idle : BenchmarkState

    /** [run] is null while the model is loading, and 0 while it warms up. [setup] counts from 1. */
    data class Running(val model: String, val setup: Int, val setups: Int, val run: Int?, val runs: Int) : BenchmarkState
    data class Failed(val message: String) : BenchmarkState
}

/** Measures models with replies like those in a chat. It goes on when the user leaves the screen. */
@Singleton
class BenchmarkRunner @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val runners: Runners,
    private val dao: BenchmarkDao,
) {
    private val _state = MutableStateFlow<BenchmarkState>(BenchmarkState.Idle)
    private var job: Job? = null

    val state: StateFlow<BenchmarkState> = _state.asStateFlow()

    fun start(model: InstalledModel, plan: BenchmarkPlan) {
        val runner = runners.of(model)
        if (!runner.reserve()) {
            _state.value = BenchmarkState.Failed(context.getString(R.string.model_busy))
            return
        }
        _state.value = BenchmarkState.Running(model.name, 1, 1, null, plan.runs)
        var result: BenchmarkState = BenchmarkState.Idle
        val measuring = scope.launch {
            try {
                measure(runner, model, plan)
            } catch (e: EngineException) {
                Problems.add("Speed test", e.message.orEmpty(), e)
                result = BenchmarkState.Failed(e.message.orEmpty())
            }
        }
        job = measuring
        // Also runs when the test is stopped before it has begun.
        measuring.invokeOnCompletion {
            runner.release()
            // Leave the model as the settings want it.
            val current = when (val state = runner.state.value) {
                is RunnerState.Ready -> state.model
                is RunnerState.Loading -> state.model
                else -> null
            }
            if (plan.compare != Compare.NOTHING && current?.id == model.id) runner.load(model)
            _state.value = result
        }
    }

    fun stop() {
        job?.cancel()
    }

    private suspend fun measure(runner: ModelRunner, model: InstalledModel, plan: BenchmarkPlan) {
        val startedAt = System.currentTimeMillis()
        val normal = runner.loadConfigFor(model)
        val setups = setups(normal, plan.compare, Runtime.getRuntime().availableProcessors())
        setups.forEachIndexed { index, config ->
            fun show(run: Int?) {
                _state.value = BenchmarkState.Running(model.name, index + 1, setups.size, run, plan.runs)
            }
            show(null)
            val loaded = runner.state.value as? RunnerState.Ready
            if (loaded?.model?.id != model.id || loaded.config != config) runner.load(model, config)
            val ready = when (val state = runner.state.first { it !is RunnerState.Loading }) {
                is RunnerState.Ready -> state
                is RunnerState.Failed -> throw EngineException(state.message)
                else -> throw EngineException(context.getString(R.string.benchmark_stopped))
            }
            if (ready.info.contextSize < plan.promptTokens * 5 / 4 + plan.replyTokens) throw EngineException(context.getString(R.string.benchmark_context))

            show(0)
            val celsius = batteryCelsius(context)
            // The first words are slow, because parts of the file are only read now.
            reply(ready, "0", 64, 8)
            val runs = (1..plan.runs).map { run ->
                show(run)
                reply(ready, "$run", plan.promptTokens, plan.replyTokens)
            }
            val speeds = runs.map { it.replyTokensPerSecond }
            dao.insert(
                Benchmark(
                    startedAt = startedAt,
                    modelId = model.id,
                    model = model.name,
                    backend = ready.info.backend,
                    threads = ready.info.threads,
                    runs = plan.runs,
                    promptTokens = runs.map { it.processedTokens }.average().toInt(),
                    replyTokens = runs.map { it.replyTokens }.average().toInt(),
                    promptSpeed = runs.map { it.promptTokensPerSecond }.average().toFloat(),
                    replySpeed = speeds.average().toFloat(),
                    slowestReply = speeds.min(),
                    fastestReply = speeds.max(),
                    firstTokenMillis = runs.map { it.firstTokenMillis }.average().toLong(),
                    loadMillis = ready.info.loadMillis,
                    memoryBytes = Debug.getPss() * 1024,
                    celsiusBefore = celsius,
                    celsiusAfter = batteryCelsius(context),
                ),
            )
        }
    }

    private suspend fun reply(ready: RunnerState.Ready, label: String, promptTokens: Int, replyTokens: Int): GenerationStats {
        val request = GenerationRequest(
            messages = listOf(PromptMessage(PromptMessage.Role.USER, benchmarkPrompt("$label-${System.nanoTime()}", promptTokens))),
            thinking = ThinkingLevel.OFF.nearestOf(ready.info.thinkingLevels),
            maxTokens = replyTokens,
        )
        val last = ready.engine.generate(request).last()
        if (last.stopReason == StopReason.USER) throw EngineException(context.getString(R.string.benchmark_stopped))
        return last.stats
    }
}

/** The configurations to measure one after the other. */
internal fun setups(normal: LoadConfig, compare: Compare, cores: Int): List<LoadConfig> = when (compare) {
    Compare.NOTHING -> listOf(normal)
    Compare.CORES -> (listOf(2, 4, 6, 8).filter { it < cores } + cores.coerceAtMost(8)).distinct().map { normal.copy(threads = it, batchThreads = it) }
    Compare.PROCESSOR -> listOf(Processor.GPU, Processor.CPU).map { normal.copy(processor = it) }
}

/** A text of about [tokens] tokens. It starts with [label], so that nothing of an earlier run can be used again. */
internal fun benchmarkPrompt(label: String, tokens: Int): String = buildString {
    append("Report ").append(label).append(". Read this diary, then continue it with many more long entries. Do not stop early.\n")
    val words = tokens * 7 / 10 - 30 // English takes about 1.4 tokens per word here, because of the numbers
    var written = 0
    var day = 1
    while (written < words) {
        val line = LINES[day % LINES.size]
        append("Day ").append(day).append(": ").append(line).append('\n')
        written += line.count { it == ' ' } + 3
        day++
    }
}

private val LINES = listOf(
    "The caravan left before sunrise, and the oldest camel carried the water for everyone.",
    "We crossed a dry river, repaired two wheels, and shared bread with a family of shepherds.",
    "Wind covered the road with sand, so the guide followed the stars until midnight.",
    "A trader offered blue cloth, copper pans and a map that turned out to be wrong.",
    "Rain came at last; the children filled every bowl and laughed about the noise.",
    "Near the old tower we found a well, deep and cold, with a broken rope beside it.",
    "The doctor walked from tent to tent and wrote down who needed medicine or rest.",
)
