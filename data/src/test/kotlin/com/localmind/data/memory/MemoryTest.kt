package com.localmind.data.memory

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.localmind.data.LocalMindDatabase
import com.localmind.data.WordLists
import com.localmind.data.chat.ChatRepository
import com.localmind.data.chat.InvalidExportException
import com.localmind.data.search.MeaningSearch
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

@RunWith(RobolectricTestRunner::class)
class MemoryTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), LocalMindDatabase::class.java).addCallback(WordLists).build()
    private val folder = File.createTempFile("settings", "").apply { delete() }
    private val settings = SettingsRepository(PreferenceDataStoreFactory.create { File(folder, "s.preferences_pb") })

    /** With EMBED_URL, a server with the search model of the app answers, as on a phone that has it. */
    private val server: String? = System.getenv("EMBED_URL")
    private val meaning = object : MeaningSearch {
        override suspend fun find(question: String, count: Int) = emptyList<MeaningSearch.Near>()
        override suspend fun vector(text: String): FloatArray? = server?.let { embed(it, text) }
    }
    private val memory = Memory(database.factDao(), settings, meaning)
    private val chats = ChatRepository(database.chatDao())

    @After
    fun tearDown() = database.close()

    private fun texts() = runBlocking { memory.all().map { it.text }.reversed() }

    @Test
    fun `facts of older versions move over once`() = runBlocking {
        settings.changeAgent { it.copy(memory = listOf("Likes tea", "Lives in Cairo")) }
        assertEquals(listOf("Likes tea", "Lives in Cairo"), texts())
        assertEquals(emptyList<String>(), settings.agent.first().memory)
        memory.clear()
        assertEquals(emptyList<String>(), Memory(database.factDao(), settings, meaning).all())
    }

    @Test
    fun `what has changed replaces the old, and can be taken back`() = runBlocking {
        memory.remember("The user lives in Cairo.")
        memory.remember("The user's sister lives in Giza.")
        val moved = memory.remember("The user has moved to Alexandria.")
        assertEquals(listOf("The user lives in Cairo."), moved.replaced)
        assertEquals(setOf("The user's sister lives in Giza.", "The user has moved to Alexandria."), texts().toSet())
        memory.undo("The user has moved to Alexandria.")
        assertTrue("The user lives in Cairo." in texts())
        memory.undo("The user's sister lives in Giza.")
        assertEquals(listOf("The user lives in Cairo."), texts())
    }

    @Test
    fun `knows what contradicts and what does not`() {
        val outdated = listOf(
            "I like coffee" to "The user doesn't like coffee anymore",
            "The user's favorite color is blue" to "The user's favourite color is green",
            "My name is Omar" to "Call me Momo",
            "The user is 24 years old" to "The user is 25 years old",
            "Works at a bank" to "The user works as a teacher",
            "The user likes tea." to "the user likes tea",
            "المستخدم يعيش في القاهرة" to "المستخدم انتقل إلى الإسكندرية",
        )
        val both = listOf(
            "The user likes coffee" to "The user likes tea",
            "The user is allergic to peanuts" to "The user is allergic to milk",
            "The user's favorite color is blue" to "The user's favorite food is koshari",
            "The user's sister is called Mona" to "The user's brother is called Ali",
            "The user's phone number is 123" to "The user's e-mail address is a@b.c",
            "The user works at a bank" to "The user's wife works at a school",
            "The user does not eat meat" to "The user eats fish",
            "The user likes long walks and tea" to "The user never drinks coffee",
        )
        for ((old, new) in outdated) assertTrue("$new | $old", replaces(new, old))
        for ((old, new) in both) assertFalse("$new | $old", replaces(new, old))
    }

    @Test
    fun `nothing is dropped, however much there is`() = runBlocking {
        repeat(300) { memory.remember("The user owns book number $it") }
        assertEquals(300, memory.all().size)
    }

    @Test
    fun `few facts are always known, many only when they matter`() = runBlocking {
        FACTS.take(3).forEach { memory.remember(it) }
        assertEquals(FACTS.take(3) to true, memory.knownFor("anything", 1_000).let { it.facts to it.always })
        FACTS.drop(3).forEach { memory.remember(it) }
        val known = memory.knownFor("When does my flight to Berlin leave?", 200)
        assertFalse(known.always)
        assertTrue(known.facts.toString(), "Berlin" in known.facts.first() && known.facts.sumOf { it.length } <= 200)
    }

    /** The fixed test: 40 facts, and questions that often use other words. */
    @Test
    fun `the right facts are used`() = runBlocking {
        FACTS.forEach { memory.remember(it) }
        assertEquals("no fact takes the place of another", FACTS.size, memory.all().size)
        val missed = QUESTIONS.filter { (question, fact) -> memory.knownFor(question, 600).facts.none { fact in it } }
        println("Memory test${if (server == null) " by words" else " by meaning"}: ${QUESTIONS.size - missed.size} of ${QUESTIONS.size}; missed ${missed.map { it.first }}")
        assertTrue("$missed", QUESTIONS.size - missed.size >= if (server == null) 10 else 24)
    }

    @Test
    fun `forgets by any form of the words`() = runBlocking {
        memory.remember("The user is allergic to peanuts")
        memory.remember("The user has a cat")
        assertEquals(listOf("The user is allergic to peanuts"), memory.forget("peanut"))
        assertEquals(emptyList<String>(), memory.forget("the user"))
        assertEquals(1, memory.all().size)
    }

    @Test
    fun `a backup brings chats and facts back, but only with the password`() = runBlocking {
        memory.remember("Lives in Cairo")
        memory.remember("Moved to Giza")
        chats.startConversation("What is the secret of tea?")
        val backup = Backup(chats, memory)
        val file = backup.create("correct horse")
        assertFalse("nothing can be read", "tea" in file.decodeToString() || "Giza" in file.decodeToString())
        assertThrows(WrongPasswordException::class.java) { runBlocking { backup.restore(file, "wrong horse") } }
        assertThrows(WrongPasswordException::class.java) { runBlocking { backup.restore(file.copyOf().also { it[it.size - 20]++ }, "correct horse") } }
        assertThrows(InvalidExportException::class.java) { runBlocking { backup.restore("{}".encodeToByteArray(), "correct horse") } }

        memory.clear()
        withContext(Dispatchers.IO) { database.clearAllTables() }
        val restored = backup.restore(file, "correct horse")
        assertEquals(1 to 1, restored.chats to restored.facts)
        assertEquals(listOf("Lives in Cairo"), memory.all().single().earlier)
        assertEquals("known facts are not added twice", 0, backup.restore(file, "correct horse").facts)
    }

    private fun embed(url: String, text: String): FloatArray {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write("""{"input":${JsonPrimitive(text)}}""".encodeToByteArray()) }
        val answer = connection.inputStream.use { it.readBytes().decodeToString() }
        return Json.parseToJsonElement(answer).jsonObject.getValue("data").jsonArray[0].jsonObject.getValue("embedding").jsonArray.map { it.jsonPrimitive.float }.toFloatArray()
    }

    private companion object {
        val FACTS = """
            The user is allergic to peanuts.
            The user's sister is called Mona.
            The user's flight to Berlin leaves on 3 March at 9:40.
            The user drives a red Skoda from 2015.
            The user is learning to play the oud.
            The user goes to the gym on Mondays and Thursdays.
            The user's cat is called Simsim.
            The user studies computer engineering at Ain Shams University.
            The user wakes up at six on weekdays.
            The user's favorite food is koshari.
            The user has a mortgage with a rate of 11 percent.
            The user takes a blood pressure pill every evening.
            The user prefers short answers without lists.
            The user's manager is called Hany and dislikes long e-mails.
            The user wants to run a half marathon in autumn.
            The user's landlord wants the rent on the fifth of each month.
            The user's shoe size is 43.
            The user cannot see red and green well.
            The user speaks Arabic, English and some German.
            The user's Wi-Fi router stands in the hall behind the plant.
            The user collects old stamps from Egypt.
            The user's grandmother lives in Tanta and is 84.
            The user bought a washing machine with a guarantee until May 2028.
            The user uses Fedora Linux on a laptop with 16 GB.
            The user watches Al Ahly play football.
            The user is afraid of flying.
            The user has a dentist called Dr. Samir.
            The user is saving for a trip to Japan.
            The user's best friend Karim moved to Canada.
            The user reads science fiction before sleeping.
            The user drinks coffee without sugar.
            The user's daughter starts school in September.
            The user volunteers at an animal shelter.
            The user keeps the spare key at the neighbor's.
            The user sold their old camera last year.
            The user's internet contract has 140 GB a month.
            The user burned their hand in 2019 and avoids frying.
            The user's wedding was on 12 June 2020.
            The user plays chess online.
            The user has a small balcony with mint and basil.
        """.trimIndent().lines()

        val QUESTIONS = listOf(
            "Suggest a snack that is safe for me" to "peanuts", "What should I cook tonight?" to "koshari", "When is my plane?" to "Berlin", "What car do I have?" to "Skoda",
            "Which musical instrument am I practicing?" to "oud", "On which days do I work out?" to "gym", "What's my pet's name?" to "Simsim", "Where am I a student?" to "Ain Shams",
            "Set my usual morning alarm" to "wakes up", "What interest do I pay on my house loan?" to "mortgage", "Which medicine do I need tonight?" to "pill", "Help me write to my boss" to "Hany",
            "Make me a training plan for my race" to "marathon", "When do I have to pay for my flat?" to "rent", "Which size should I order for these sneakers?" to "43",
            "Which colors should my chart have so that I can read it?" to "red and green", "Which languages can I speak?" to "Arabic", "Where is the internet box in my home?" to "router",
            "How old is my grandma?" to "Tanta", "Is my washing machine still under warranty?" to "guarantee", "Which operating system do I use?" to "Fedora", "Which team do I support?" to "Ahly",
            "Who fixes my teeth?" to "Samir", "Where do I want to go on holiday?" to "Japan", "How do I take my coffee?" to "without sugar", "I locked myself out, what now?" to "spare key",
            "When is our anniversary?" to "wedding", "Which herbs do I grow?" to "mint", "ما اسم أختي؟" to "Mona", "متى تبدأ ابنتي المدرسة؟" to "daughter",
        )
    }
}
