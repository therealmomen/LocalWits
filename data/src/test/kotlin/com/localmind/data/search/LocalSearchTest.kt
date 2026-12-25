package com.localmind.data.search

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.localmind.data.LocalMindDatabase
import com.localmind.data.WordLists
import com.localmind.data.chat.ChatRepository
import com.localmind.data.chat.Role
import com.localmind.data.settings.SearchOptions
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class LocalSearchTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), LocalMindDatabase::class.java).addCallback(WordLists).build()
    private val chats = ChatRepository(database.chatDao())
    private val folder = java.io.File.createTempFile("settings", "").apply { delete() }
    private val settings = SettingsRepository(PreferenceDataStoreFactory.create { java.io.File(folder, "s.preferences_pb") })
    private var near = emptyList<MeaningSearch.Near>()
    private val search = LocalSearch(database.searchDao(), settings, object : MeaningSearch {
        override suspend fun find(question: String, count: Int) = near
    })

    private fun use(ways: SearchOptions) = runBlocking { settings.changeOptions { it.copy(search = ways) } }

    @After
    fun tearDown() = database.close()

    private fun find(question: String, except: Long? = null) = runBlocking { search.find(question, except, 5) }

    @Test
    fun `finds documents by their rarest words`() = runBlocking {
        search.add("Manual", 100, listOf("The boiler has a red valve.", "The pressure of the boiler is 1.5 bar.", "The garden is green."))
        val found = find("What is the boiler's pressure?")
        assertEquals("The pressure of the boiler is 1.5 bar.", found.first().text)
        assertEquals("Manual", found.first().source)
        assertTrue("other forms of the word", find("valves").single().text.contains("valve"))
        search.delete(search.files.first().single())
        assertEquals(emptyList<FoundText>(), find("boiler"))
    }

    @Test
    fun `finds old chats but not private ones or the open one`() = runBlocking {
        val old = chats.startConversation("Which tea did we like?")
        val answer = chats.addMessage(old.conversationId, old.id, Role.ASSISTANT, "")
        chats.update(answer.copy(content = "Sencha from Uji")) // as when a reply is written bit by bit
        chats.startConversation("Sencha is my secret", temporary = true)
        val open = chats.startConversation("Tell me about sencha")
        assertEquals(listOf("Sencha from Uji"), find("sencha", open.conversationId).map { it.text })
        assertTrue("private chats are not in the list", chats.conversations().first().none { "secret" in it.title })
        chats.deletePrivate()
        chats.delete(old.conversationId)
        assertEquals(emptyList<FoundText>(), find("sencha", open.conversationId))
    }

    @Test
    fun `understands Arabic articles and ignores the syntax of the index`() = runBlocking {
        search.add("a", 1, listOf("هذا الكتاب جديد", "NOT a \"trap\" OR so"))
        assertEquals("هذا الكتاب جديد", find("كتاب").single().text)
        assertEquals("هذا الكتاب جديد", find("الكتاب").single().text)
        assertEquals(1, find("\"trap\" AND ) NEAR/ * -").size)
        assertEquals(emptyList<FoundText>(), find("?! *"))
    }

    @Test
    fun `finds words with mistakes only when the user wants that`() = runBlocking {
        search.add("a", 1, listOf("The giraffe eats leaves", "A thermometer in the garden"))
        assertEquals(emptyList<FoundText>(), find("girafe"))
        use(SearchOptions(spelling = true))
        assertEquals("The giraffe eats leaves", find("girafe").single().text)
        assertEquals("The giraffe eats leaves", find("igraffe").single().text)
        assertEquals("part of a word", "A thermometer in the garden", find("meter").single().text)
        assertEquals("the syntax of the index is only text", emptyList<FoundText>(), find("\"NEAR* OR"))
        use(SearchOptions(words = false))
        assertEquals(emptyList<FoundText>(), find("giraffe"))
    }

    @Test
    fun `adds what means the same, but nothing from private chats`() = runBlocking {
        search.add("a", 1, listOf("Our car needs new tyres", "The invoice of the garage"))
        val private = chats.startConversation("the secret vehicle", temporary = true)
        val long = chats.startConversation("filler ".repeat(200) + "the lorry is blue")
        near = listOf(
            MeaningSearch.Near(TextRef(TextRef.Kind.MESSAGE, private.id), 0), MeaningSearch.Near(TextRef(TextRef.Kind.PASSAGE, 1), 0),
            MeaningSearch.Near(TextRef(TextRef.Kind.MESSAGE, long.id), pieces("filler ".repeat(200) + "the lorry is blue").lastIndex),
        )
        assertEquals(emptyList<FoundText>(), find("automobile"))
        use(SearchOptions(meaning = true))
        val found = find("automobile").map { it.text }
        assertEquals("Our car needs new tyres", found.first())
        assertTrue("the part that fits", found.last().endsWith("the lorry is blue"))
        assertEquals(2, found.size)
        assertEquals("both ways together", "Our car needs new tyres", find("car garage").first().text)
    }

    @Test
    fun `pieces end where a sentence ends and leave nothing out`() {
        val text = "One sentence that says something. ".repeat(30) + "\n" + "x".repeat(900)
        val pieces = pieces(text)
        assertTrue(pieces.all { it.length <= 400 })
        assertTrue(pieces.first().endsWith("something."))
        assertEquals(text.filterNot { it.isWhitespace() }, pieces.joinToString("").filterNot { it.isWhitespace() })
    }

    @Test
    fun `what several ways find comes first`() =
        assertEquals(listOf("b", "a", "c"), fused(listOf(listOf("a", "b"), listOf("b", "c"))).entries.sortedByDescending { it.value }.map { it.key })

    @Test
    fun `ways can be switched by their names`() {
        val normal = SearchOptions()
        assertEquals(normal.copy(meaning = true), normal.switched("meaning"))
        assertEquals(normal, normal.copy(meaning = true).switched("Meaning off"))
        assertEquals(SearchOptions(words = false, spelling = true), normal.switched("words, spelling"))
        assertEquals(SearchOptions(true, true, true), normal.switched("all"))
        assertEquals(SearchOptions(false, false, false), normal.switched("off"))
        assertEquals(normal, normal.switched("something"))
    }

    @Test
    fun `stays fast with many texts`() = runBlocking {
        val words = List(3_000) { "word$it" }
        repeat(10) { file -> search.add("f$file", 1, List(1_000) { part -> List(60) { words[(file * 7 + part * 13 + it * 31) % 3_000] }.joinToString(" ") }) }
        find("warm up")
        val started = System.nanoTime()
        assertEquals(5, find("word17 word44 word2999").size)
        val millis = (System.nanoTime() - started) / 1_000_000
        println("Searched 10000 parts in $millis ms")
        assertTrue("$millis ms", millis < 2_000)
    }

    @Test
    fun `pinned chats come first`() = runBlocking {
        val first = chats.startConversation("First")
        chats.startConversation("Second")
        chats.pin(first.conversationId, true)
        assertEquals(listOf("First", "Second"), chats.conversations().first().map { it.title })
    }
}
