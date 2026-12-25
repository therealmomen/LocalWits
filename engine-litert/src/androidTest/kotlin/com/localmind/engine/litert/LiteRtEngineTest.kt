package com.localmind.engine.litert

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.localmind.engine.EngineException
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.LoadConfig
import com.localmind.engine.LoadedModel
import com.localmind.engine.Processor
import com.localmind.engine.PromptMessage
import com.localmind.engine.PromptMessage.Role
import com.localmind.engine.Sampling
import com.localmind.engine.StopReason
import com.localmind.engine.ThinkingLevel
import com.localmind.engine.ToolSpec
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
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
 * Runs a real model. It needs `test.litertlm`, a small thinking model such as Qwen3 0.6B, in the external files folder
 * of the test app. `media.litertlm`, such as Gemma 4 E2B, and `speech.wav`, which says "hello world", are optional.
 */
@RunWith(AndroidJUnit4::class)
class LiteRtEngineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val folder = checkNotNull(context.getExternalFilesDir(null))
    private val model = File(folder, "test.litertlm")
    private val engine = LiteRtEngine(context)

    @Before
    fun needsModel() = assumeTrue("no $model", model.exists())

    @After
    fun unload() = runBlocking<Unit> { engine.unload() }

    private suspend fun load(file: File = model, processor: Processor = Processor.AUTO, contextSize: Int = 2048): LoadedModel =
        engine.load(file, LoadConfig(processor, contextSize)) {}.also { Log.i(TAG, it.toString()) }

    private suspend fun ask(
        vararg messages: PromptMessage, thinking: ThinkingLevel? = ThinkingLevel.OFF, maxTokens: Int = 200,
    ): GenerationUpdate {
        val request = GenerationRequest(messages.toList(), Sampling(temperature = 0f, topK = 1), thinking, maxTokens)
        return engine.generate(request).last().also { log(it) }
    }

    private fun log(update: GenerationUpdate) = with(update.stats) {
        Log.i(
            TAG,
            "prompt $processedTokens+$cachedTokens at %.0f/s, reply $replyTokens at %.1f/s, first $firstTokenMillis ms, used $contextUsed, %s, thoughts %d, %s"
                .format(promptTokensPerSecond, replyTokensPerSecond, update.stopReason, update.thinking.length, update.content.take(150)),
        )
    }

    /** Calls a tool, and uses its result. */
    @Test
    fun callsTools() = runBlocking<Unit> {
        load(processor = Processor.CPU)
        val weather = ToolSpec(
            "get_weather", "Get the current weather of a city",
            """{"type":"object","properties":{"city":{"type":"string","description":"Name of the city"}},"required":["city"]}""",
        )
        val greedy = Sampling(temperature = 0f, topK = 1)
        val question = user("What is the weather in Cairo?")
        val asked = engine.generate(GenerationRequest(listOf(question), greedy, ThinkingLevel.OFF, 200, tools = listOf(weather), mustCallTool = true)).last()
        Log.i(TAG, "calls: ${asked.toolCalls}, text: ${asked.content}")
        val call = asked.toolCalls.single()
        assertEquals("get_weather", call.name)
        assertTrue(call.arguments, "Cairo" in call.arguments)

        val messages = listOf(
            question,
            PromptMessage(Role.ASSISTANT, asked.content, toolCalls = listOf(call)),
            PromptMessage(Role.TOOL, "31 degrees, sandstorm", resultOf = call),
        )
        val answer = engine.generate(GenerationRequest(messages, greedy, ThinkingLevel.OFF, 200, tools = listOf(weather))).last()
        Log.i(TAG, "answer: ${answer.content}")
        assertTrue(answer.content, "31" in answer.content)
    }

    private fun user(text: String, vararg media: File) = PromptMessage(Role.USER, text, media = media.toList())
    private fun reply(text: String) = PromptMessage(Role.ASSISTANT, text)

    @Test
    fun readsMetadata() = runBlocking<Unit> {
        val metadata = engine.readMetadata(model)
        Log.i(TAG, metadata.toString())
        assertTrue(metadata.contextLength > 0)
        assertEquals(ThinkingLevel.entries, metadata.thinkingLevels)
        val broken = File(context.cacheDir, "broken.litertlm").apply { writeText("this is not a model") }
        try {
            engine.readMetadata(broken)
            fail("no error")
        } catch (e: EngineException) {
            Log.i(TAG, "expected error: ${e.message}")
        }
    }

    @Test
    fun runsOnTheGpuAndRemembers() = runBlocking<Unit> {
        assertEquals("GPU", load().backend)
        val question = user("What is the capital of France? Answer in one word.")
        val first = ask(question)
        assertEquals(StopReason.END, first.stopReason)
        assertTrue(first.content, "Paris" in first.content)
        assertEquals("", first.thinking.trim())
        val second = ask(question, reply(first.content.trim()), user("Which country did I ask about? One word."))
        assertTrue(second.content, "France" in second.content)
        assertTrue("nothing was reused", second.stats.cachedTokens > 0)
        // Another history must not be mixed up with the one in memory.
        val other = ask(user("My cat is called Tom."), reply("Nice!"), user("What is my cat called? One word."))
        assertTrue(other.content, "Tom" in other.content)
        assertEquals(0, other.stats.cachedTokens)
    }

    @Test
    fun runsOnTheCpuWhenAsked() = runBlocking<Unit> {
        assertEquals("CPU", load(processor = Processor.CPU).backend)
        assertTrue("Paris" in ask(user("What is the capital of France? Answer in one word.")).content)
    }

    @Test
    fun thinksAsLongAsAllowed() = runBlocking<Unit> {
        load()
        val question = user("A farmer has 17 sheep, buys twice as many, and sells 9. How many sheep are left? Check your answer twice.")
        val short = ask(question, thinking = ThinkingLevel.MINIMAL, maxTokens = 700)
        val longer = ask(question, thinking = ThinkingLevel.LOW, maxTokens = 700)
        assertTrue("${short.thinking.length} ${longer.thinking.length}", short.thinking.length in 1..1000 && short.thinking.length < longer.thinking.length)
        assertTrue(short.content.isNotBlank() && "think>" !in short.content)
    }

    @Test
    fun cleansUpAfterADeletedModel() = runBlocking<Unit> {
        load()
        engine.unload()
        assertTrue(engine.preparedBytes(model) > 0)
        engine.forget(model)
        assertEquals(0L, engine.preparedBytes(model))
    }

    @Test
    fun stopsAndGoesOn() = runBlocking<Unit> {
        load()
        var updates = 0
        val request = GenerationRequest(listOf(user("Write a long story about a camel.")), thinking = ThinkingLevel.OFF)
        val stopped = engine.generate(request).onEach { if (++updates == 15) engine.stop() }.last()
        log(stopped)
        assertEquals(StopReason.USER, stopped.stopReason)
        assertTrue(stopped.content.isNotBlank())
        assertTrue("Paris" in ask(user("What is the capital of France? Answer in one word.")).content)
        val limited = ask(user("Write a long story about a camel."), maxTokens = 20)
        assertEquals(StopReason.LENGTH, limited.stopReason)
    }

    @Test
    fun leavesOutOldMessages() = runBlocking<Unit> {
        val loaded = load(contextSize = 1024)
        val filler = "The quick brown fox jumps over the lazy dog. ".repeat(40)
        val messages = buildList {
            repeat(loaded.contextSize / 400 + 2) {
                add(user(filler))
                add(reply("I see."))
            }
            add(user("What is the capital of France? Answer in one word."))
        }
        val update = ask(*messages.toTypedArray())
        assertTrue(update.stats.droppedMessages > 0)
        assertTrue(update.content, "Paris" in update.content)
    }

    @Test
    fun seesAndHears() = runBlocking<Unit> {
        val file = File(folder, "media.litertlm")
        assumeTrue("no $file", file.exists())
        val loaded = load(file, contextSize = 4096)
        assertTrue(loaded.senses.vision && loaded.senses.audio)
        val picture = File(context.cacheDir, "circle.jpg")
        val bitmap = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            drawCircle(300f, 200f, 150f, Paint().apply { color = Color.RED })
        }
        picture.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val seen = ask(user("Which color is the shape? Answer in one word.", picture))
        assertTrue(seen.content, seen.content.contains("red", ignoreCase = true))
        ask(user("Describe the picture in one sentence.", picture)) // for its time in the log
        val speech = File(folder, "speech.wav")
        assumeTrue("no $speech", speech.exists())
        val heard = ask(user("Write down exactly what is said.", speech))
        assertTrue(heard.content, heard.content.contains("hello world", ignoreCase = true))
    }

    /** Not a test of right and wrong: the numbers are in the log. */
    @Test
    fun measuresGpu() = measure(Processor.GPU)

    @Test
    fun measuresCpu() = measure(Processor.CPU)

    private fun measure(processor: Processor) = runBlocking<Unit> {
        val file = File(folder, "media.litertlm").takeIf { it.exists() } ?: model
        load(file, processor, contextSize = 4096)
        val text = "The camel is a large animal that lives in the desert and can go without water for many days. ".repeat(40)
        val first = ask(user("$text\nSummarize this, then write a story about a camel."), maxTokens = 150)
        ask(user("$text\nSummarize this, then write a story about a camel."), reply(first.content), user("Go on with the story."), maxTokens = 150)
    }

    private companion object {
        const val TAG = "LiteRtEngineTest"
    }
}
