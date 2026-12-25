package com.localmind.engine.llamacpp

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.localmind.engine.ThinkingLevel
import com.localmind.engine.ThinkingLevel.HIGH
import com.localmind.engine.ThinkingLevel.LOW
import com.localmind.engine.ThinkingLevel.MEDIUM
import com.localmind.engine.ThinkingLevel.OFF
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Looks at the chat templates of real models, in files that contain nothing else. */
@RunWith(AndroidJUnit4::class)
class ThinkingLevelsTest {
    private val engine = LlamaEngine(ApplicationProvider.getApplicationContext())
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val cache = ApplicationProvider.getApplicationContext<Context>().cacheDir

    private fun levelsOf(template: String): List<ThinkingLevel>? = runBlocking {
        val file = File(cache, "template.gguf")
        file.writeBytes(modelWith(assets.open("$template.jinja").use { it.readBytes() }))
        engine.readMetadata(file).thinkingLevels.also { file.delete() }
    }

    /** A GGUF file without tensors. */
    private fun modelWith(template: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(template.size + 300).order(ByteOrder.LITTLE_ENDIAN)
        fun put(text: ByteArray) = buffer.putLong(text.size.toLong()).put(text)
        buffer.put("GGUF".encodeToByteArray()).putInt(3).putLong(0).putLong(2)
        for ((key, value) in listOf("general.architecture" to "llama".encodeToByteArray(), "tokenizer.chat_template" to template)) {
            put(key.encodeToByteArray())
            buffer.putInt(8) // the type of a text
            put(value)
        }
        return buffer.array().copyOf((buffer.position() + 31) / 32 * 32)
    }

    @Test
    fun knowsWhatRealModelsCanDo() {
        for (name in assets.list("")!!.filter { it.endsWith(".jinja") }) {
            Log.i("ThinkingLevelsTest", "$name: ${levelsOf(name.removeSuffix(".jinja"))}")
        }
        val all = ThinkingLevel.entries
        assertEquals("cannot think", emptyList<ThinkingLevel>(), levelsOf("meta-llama-Llama-3.2-3B-Instruct"))
        assertEquals("on or off", all, levelsOf("Qwen-Qwen3-0.6B"))
        assertEquals("on or off", all, levelsOf("google-gemma-4-31B-it"))
        assertEquals("always thinks", all - OFF, levelsOf("llama-cpp-deepseek-r1"))
        assertEquals("has efforts, always thinks", listOf(LOW, MEDIUM, HIGH), levelsOf("openai-gpt-oss-120b"))
    }
}
