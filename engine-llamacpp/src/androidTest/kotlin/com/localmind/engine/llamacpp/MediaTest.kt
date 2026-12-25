package com.localmind.engine.llamacpp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.localmind.engine.EngineException
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.LoadConfig
import com.localmind.engine.PromptMessage
import com.localmind.engine.PromptMessage.Role
import com.localmind.engine.Sampling
import com.localmind.engine.ThinkingLevel
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Shows pictures to a real model, and plays sound to it when it can listen. It needs `media.gguf` with its vision part
 * `media-mmproj.gguf` in the external files folder of the test app, and `speech.wav` saying "hello world" for the sound.
 */
@RunWith(AndroidJUnit4::class)
class MediaTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = context.getExternalFilesDir(null)!!
    private val model = File(folder, "media.gguf")
    private val projector = File(folder, "media-mmproj.gguf")
    private val engine = LlamaEngine(context)

    @Before
    fun needsModel() = assumeTrue("no $model", model.exists() && projector.exists())

    @After
    fun unload() = runBlocking { engine.unload() }

    private fun picture(name: String, color: Int): File {
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            drawCircle(320f, 240f, 200f, Paint().apply { this.color = color })
        }
        return File(context.cacheDir, name).also { file -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
    }

    private suspend fun ask(vararg messages: PromptMessage): GenerationUpdate {
        val request = GenerationRequest(messages.toList(), Sampling(temperature = 0f), thinking = ThinkingLevel.OFF, maxTokens = 60)
        return engine.generate(request).last().also {
            val s = it.stats
            Log.i("MediaTest", "prompt ${s.processedTokens}+${s.cachedTokens} in ${s.promptMillis} ms, reply ${s.replyTokensPerSecond} t/s: ${it.content}")
        }
    }

    @Test
    fun seesPicturesAndRemembersThem() = runBlocking {
        val loaded = engine.load(model, LoadConfig(contextSize = 4096, projector = projector)) {}
        Log.i("MediaTest", loaded.toString())
        assertTrue(loaded.senses.vision)
        assertEquals(loaded.senses, engine.readProjector(projector))

        val question = PromptMessage(Role.USER, "What color is the circle? One word.", media = listOf(picture("red.jpg", Color.RED)))
        val first = ask(question)
        assertTrue(first.content, first.content.contains("red", ignoreCase = true))

        // The picture is not looked at again for the next question.
        val second = ask(question, PromptMessage(Role.ASSISTANT, first.content), PromptMessage(Role.USER, "And what shape is it?"))
        assertTrue(second.content, second.content.contains("circle", ignoreCase = true) || second.content.contains("round", ignoreCase = true))
        assertTrue("the picture was processed again", second.stats.cachedTokens > second.stats.processedTokens)

        // Another picture in the same place must not be mistaken for the first one.
        val other = ask(question.copy(media = listOf(picture("blue.jpg", Color.BLUE))))
        assertTrue(other.content, other.content.contains("blue", ignoreCase = true))
    }

    @Test
    fun hears() = runBlocking {
        val speech = File(folder, "speech.wav")
        val loaded = engine.load(model, LoadConfig(contextSize = 4096, projector = projector)) {}
        assumeTrue("the model is deaf", loaded.senses.audio && speech.exists())
        val reply = ask(PromptMessage(Role.USER, "Write down what is said.", media = listOf(speech)))
        assertTrue(reply.content, reply.content.contains("hello", ignoreCase = true))
    }

    @Test
    fun refusesOtherFiles() {
        assertThrows(EngineException::class.java) { runBlocking { engine.readProjector(model) } }
        assertThrows(EngineException::class.java) { runBlocking { engine.readMetadata(projector) } }
        val text = File(context.cacheDir, "text.jpg").apply { writeText("not a picture") }
        runBlocking { engine.load(model, LoadConfig(contextSize = 2048, projector = projector)) {} }
        assertThrows(EngineException::class.java) { runBlocking { ask(PromptMessage(Role.USER, "Hi", media = listOf(text))) } }
    }
}
