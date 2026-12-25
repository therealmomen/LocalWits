package com.localmind.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the scripts of the app's own skills in a real WebView. */
@RunWith(AndroidJUnit4::class)
class SkillRunnerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = SkillStore(context)
    private val runner = SkillRunner(context, store)

    @Before
    fun load() = runBlocking { store.refresh() }

    private fun run(skill: String, data: String, script: String = "index.html") =
        runBlocking { runner.run(store.skills.value.single { it.id == skill }, script, data, "") }

    @Test
    fun calculatesHashes() = assertEquals(
        "SHA-256: ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        run("calculate-hash", """{"text":"abc"}""").text,
    )

    @Test
    fun countsLetters() {
        val result = run("count-text", """{"text":"strawberry 🍓","find":"r"}""").text
        assertTrue(result, "\"times_r\":3" in result && "\"characters\":12" in result)
    }

    @Test
    fun errorsAreExplained() {
        val error = assertThrows(SkillException::class.java) { run("calculate-hash", "{broken") }
        assertTrue(error.message, "JSON" in error.message.orEmpty())
        assertThrows(SkillException::class.java) { run("calculate-hash", "{}", "../../count-text/scripts/index.html") }
        assertThrows(SkillException::class.java) { run("send-message", "{}") }
    }
}
