package com.localmind.engine.llamacpp

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.localmind.engine.EngineException
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.FlashAttention
import com.localmind.engine.LoadConfig
import com.localmind.engine.LoadMode
import com.localmind.engine.PromptMessage
import com.localmind.engine.PromptMessage.Role
import com.localmind.engine.RopeScaling
import com.localmind.engine.Sampling
import com.localmind.engine.StopReason
import com.localmind.engine.ThinkingLevel
import com.localmind.engine.ToolSpec
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs a real model. It needs a GGUF file of a small thinking model such as Qwen3 0.6B as `test.gguf` in the external
 * files folder of the test app, and is skipped without it.
 */
@RunWith(AndroidJUnit4::class)
class LlamaEngineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val model = File(context.getExternalFilesDir(null), "test.gguf")
    private val engine = LlamaEngine(context)
    private val greedy = Sampling(temperature = 0f)

    @Before
    fun needsModel() = assumeTrue("no $model", model.exists())

    /** Guessing ahead must not change what a model writes, and it is there to be faster. */
    @Test
    fun guessesAhead() = runBlocking<Unit> {
        val code = (1..12).joinToString("\n") { "    fun price$it(count: Int): Int = count * ${it * 7} + shipping(country, weight$it)" }
        val tasks = listOf(
            "change" to "Rename the class to Orders and write the whole code again, without explanations:\n\nclass Shop {\n$code\n}",
            "story" to "Write a short story about a lighthouse in the desert.",
        )
        val results = mutableMapOf<Pair<String, Boolean>, GenerationUpdate>()
        for (guesses in listOf(true, false, true, false)) { // twice, because phones and laptops get slower with heat
            engine.load(model, LoadConfig(contextSize = 4096, guessAhead = guesses)) {}
            for ((name, task) in tasks) {
                val reply = engine.generate(GenerationRequest(listOf(PromptMessage(Role.USER, task)), greedy, ThinkingLevel.OFF, maxTokens = 300)).last()
                results[name to guesses] = reply
                Log.i("GuessAhead", "$name guesses=$guesses: ${reply.stats.replyTokens} tokens, ${reply.stats.guessedTokens} guessed, ${reply.stats.replyTokensPerSecond} t/s, reads ${reply.stats.promptTokensPerSecond} t/s")
            }
        }
        assertEquals(0, results.getValue("change" to false).stats.guessedTokens)
        assertTrue(results.getValue("change" to true).stats.guessedTokens > 0)
        // Rounding may differ between one token and many at a time, so a word may too, but not the beginning.
        for ((name, _) in tasks) assertEquals(results.getValue(name to false).content.take(150), results.getValue(name to true).content.take(150))
    }

    /** The settings for experts all have to load, and still give sense. */
    @Test
    fun expertSettings() = runBlocking<Unit> {
        val question = listOf(PromptMessage(Role.USER, "What is the capital of France? Answer with one word."))
        val configs = listOf(
            LoadConfig(contextSize = 1024, flashAttention = FlashAttention.OFF, loadMode = LoadMode.COPIED, compressContext = false),
            LoadConfig(contextSize = 1024, flashAttention = FlashAttention.OFF),
            LoadConfig(contextSize = 1024, flashAttention = FlashAttention.ON, loadMode = LoadMode.MAPPED),
            LoadConfig(contextSize = 1024, loadMode = LoadMode.LOCKED),
            LoadConfig(contextSize = 1024, ropeScaling = RopeScaling.YARN, ropeFactor = 1.5f),
            LoadConfig(contextSize = 1024, ropeScaling = RopeScaling.LINEAR, ropeFactor = 1f),
        )
        for (config in configs) {
            engine.load(model, config) {}
            val reply = engine.generate(GenerationRequest(question, greedy, ThinkingLevel.OFF, maxTokens = 40)).last()
            Log.i("LlamaEngineTest", "$config: ${reply.content}")
            assertTrue("$config: ${reply.content}", "Paris" in reply.content)
        }
        for (version in 1..2) {
            val sampling = Sampling(temperature = 0.7f, mirostat = version, mirostatTau = 3f, seed = 1)
            val reply = engine.generate(GenerationRequest(question, sampling, ThinkingLevel.OFF, maxTokens = 40)).last()
            assertTrue("mirostat $version: ${reply.content}", "Paris" in reply.content)
        }
        val counting = listOf(PromptMessage(Role.USER, "Count from 1 to 10, separated by commas."))
        val cut = engine.generate(GenerationRequest(counting, greedy, ThinkingLevel.OFF, maxTokens = 60, stop = listOf("5"))).last()
        assertTrue(cut.content, "4" in cut.content && "5" !in cut.content)
        assertEquals(StopReason.END, cut.stopReason)
        // The model thinks about the numbers first, which must not end its reply.
        val thoughtful = engine.generate(GenerationRequest(counting, greedy, ThinkingLevel.LOW, maxTokens = 700, stop = listOf("5"))).last()
        assertTrue(thoughtful.thinking, thoughtful.thinking.length > 20)
        assertTrue(thoughtful.content, "4" in thoughtful.content && "5" !in thoughtful.content)
    }

    @After
    fun unload() = runBlocking { engine.unload() }

    private fun ask(vararg texts: String, thinking: ThinkingLevel? = ThinkingLevel.OFF, maxTokens: Int = 60) = GenerationRequest(
        messages = texts.mapIndexed { i, text -> PromptMessage(if (i % 2 == 0) Role.USER else Role.ASSISTANT, text) },
        sampling = greedy,
        thinking = thinking,
        maxTokens = maxTokens,
    )

    private fun log(what: String, update: GenerationUpdate) = with(update.stats) {
        Log.i(
            "LlamaEngineTest",
            "$what: prompt $processedTokens+$cachedTokens at %.1f/s, reply $replyTokens at %.1f/s, first $firstTokenMillis ms, %s, %s"
                .format(promptTokensPerSecond, replyTokensPerSecond, update.stopReason, update.content.take(200)),
        )
    }

    @Test
    fun readsMetadata() = runBlocking {
        val metadata = engine.readMetadata(model)
        Log.i("LlamaEngineTest", metadata.toString())
        assertTrue(metadata.architecture.isNotEmpty())
        assertTrue(metadata.parameters > 1_000_000)
        assertTrue(metadata.contextLength > 0)
        assertTrue(metadata.contextBytesPerToken > 0)
        assertTrue(metadata.hasChatTemplate)
    }

    @Test
    fun refusesBrokenFiles() = runBlocking {
        val broken = File(context.cacheDir, "broken.gguf")
        broken.writeText("this is not a model")
        expectError { engine.readMetadata(broken) }
        expectError { engine.load(broken, LoadConfig()) {} }

        broken.outputStream().use { out -> model.inputStream().use { it.copyTo(out, limit = 20_000_000) } }
        expectError { engine.readMetadata(broken) }
        broken.delete()
        Unit
    }

    @Test
    fun answersAndReusesTheContext() = runBlocking {
        val loaded = engine.load(model, LoadConfig(contextSize = 2048)) {}
        Log.i("LlamaEngineTest", loaded.toString())
        val first = engine.generate(ask("What is the capital of France? Answer in one word.")).last()
        log("first", first)
        assertEquals(StopReason.END, first.stopReason)
        assertTrue(first.content, first.content.contains("Paris"))
        assertEquals("", first.thinking.trim())

        val followUp = ask("What is the capital of France? Answer in one word.", first.content, "List three rivers in Europe.")
        val second = engine.generate(followUp).last()
        log("second", second)
        assertTrue("nothing was reused", second.stats.cachedTokens > 0)

        // Reusing the context must not change what the model says.
        engine.load(model, LoadConfig(contextSize = 2048)) {}
        val fresh = engine.generate(followUp).last()
        log("fresh", fresh)
        assertEquals(0, fresh.stats.cachedTokens)
        assertEquals(fresh.content, second.content)
    }

    @Test
    fun separatesThoughtsFromTheReply() = runBlocking {
        val levels = engine.load(model, LoadConfig(contextSize = 2048)) {}.thinkingLevels
        assertEquals(ThinkingLevel.entries, levels)
        assertEquals(levels, engine.readMetadata(model).thinkingLevels)
        val update = engine.generate(ask("What is 2 + 3?", thinking = ThinkingLevel.MAX, maxTokens = 1000)).last()
        log("thinking", update)
        assertTrue(update.thinking.isNotBlank())
        assertTrue(update.content, update.content.contains("5"))
        assertTrue(update.content, "think>" !in update.content)
    }

    @Test
    fun thinksOnlyAsLongAsAllowed() = runBlocking {
        engine.load(model, LoadConfig(contextSize = 4096)) {}
        val question = "A farmer has 17 sheep, buys twice as many, and sells 9. How many sheep are left? Check your answer twice."
        val lengths = listOf(ThinkingLevel.MINIMAL, ThinkingLevel.LOW).map { level ->
            val update = engine.generate(ask(question, thinking = level, maxTokens = 700)).last()
            log("$level, ${update.thinking.length} characters of thoughts", update)
            // How the answer ends does not matter here: small models like to repeat themselves.
            assertTrue(update.content.isNotBlank())
            assertTrue(update.content, "think>" !in update.content)
            update.thinking.length
        }
        assertTrue("$lengths", lengths[0] in 1..1000 && lengths[0] < lengths[1])
    }

    @Test
    fun handlesEmojiAndStopStrings() = runBlocking {
        engine.load(model, LoadConfig(contextSize = 2048)) {}
        val emoji = engine.generate(ask("Reply with five different emoji.")).last()
        log("emoji", emoji)
        assertTrue(emoji.content, emoji.content.any { it.isSurrogate() } && "\uFFFD" !in emoji.content)

        val stopped = engine.generate(ask("Count from 1 to 9 with spaces.").copy(stop = listOf("5"))).last()
        log("stop string", stopped)
        assertTrue(stopped.content, "4" in stopped.content && "5" !in stopped.content)
    }

    @Test
    fun stopsAndStaysUsable() = runBlocking {
        engine.load(model, LoadConfig(contextSize = 2048)) {}
        val long = ask("Write a very long story about a camel.", maxTokens = 0)
        val reply = async { engine.generate(long).last() }
        delay(3_000)
        engine.stop()
        assertEquals(StopReason.USER, withTimeout(5_000) { reply.await() }.stopReason)

        // first() cancels the flow in the middle of the reply.
        withTimeout(60_000) { engine.generate(long).first { it.stats.replyTokens > 3 } }
        val after = withTimeout(60_000) { engine.generate(ask("What is the capital of France? Answer in one word.")).last() }
        assertTrue(after.content, after.content.contains("Paris"))
    }

    @Test
    fun copesWithAFullContext() = runBlocking {
        engine.load(model, LoadConfig(contextSize = 512)) {}
        val filler = "The camel walked on. ".repeat(40)
        val dropped = engine.generate(ask(filler, "Yes.", filler, "Yes.", "What is the capital of France?")).last()
        log("dropped", dropped)
        assertTrue(dropped.stats.droppedMessages > 0)
        assertTrue(dropped.content, dropped.content.contains("Paris"))

        val full = engine.generate(ask("Write a very long story about a camel.", maxTokens = 0)).last()
        log("full", full)
        assertTrue(full.stopReason == StopReason.CONTEXT_FULL || full.stopReason == StopReason.END)

        expectError { engine.generate(ask(filler.repeat(5))).last() }
    }

    private suspend fun expectError(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: EngineException) {
            Log.i("LlamaEngineTest", "expected error: ${e.message}")
            assertTrue(!e.message.isNullOrBlank())
            return
        }
        fail("no error")
    }

    private fun java.io.InputStream.copyTo(out: java.io.OutputStream, limit: Int) = out.write(readNBytes(limit))

    /** Calls a tool, and uses its result. */
    @Test
    fun callsTools() = runBlocking<Unit> {
        engine.load(model, LoadConfig(contextSize = 2048)) {}
        val weather = ToolSpec(
            "get_weather", "Get the current weather of a city",
            """{"type":"object","properties":{"city":{"type":"string","description":"Name of the city"}},"required":["city"]}""",
        )
        val question = PromptMessage(PromptMessage.Role.USER, "What is the weather in Cairo?")
        val asked = engine.generate(GenerationRequest(listOf(question), greedy, ThinkingLevel.OFF, maxTokens = 200, tools = listOf(weather), mustCallTool = true)).last()
        Log.i("LlamaEngineTest", "calls: ${asked.toolCalls}, text: ${asked.content}")
        val call = asked.toolCalls.single()
        assertEquals("get_weather", call.name)
        assertTrue(call.arguments, "Cairo" in call.arguments)

        val messages = listOf(
            question,
            PromptMessage(PromptMessage.Role.ASSISTANT, asked.content, toolCalls = listOf(call)),
            PromptMessage(PromptMessage.Role.TOOL, "31 degrees, sandstorm", resultOf = call),
        )
        val answer = engine.generate(GenerationRequest(messages, greedy, ThinkingLevel.OFF, maxTokens = 200, tools = listOf(weather))).last()
        Log.i("LlamaEngineTest", "answer: ${answer.content}")
        assertTrue(answer.content, "31" in answer.content)
        assertTrue(answer.toolCalls.isEmpty())
    }
}
