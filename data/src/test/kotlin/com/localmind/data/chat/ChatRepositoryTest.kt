package com.localmind.data.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.localmind.data.LocalMindDatabase
import com.localmind.data.settings.ModelSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ChatRepositoryTest {
    private lateinit var database: LocalMindDatabase
    private lateinit var repository: ChatRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, LocalMindDatabase::class.java).build()
        repository = ChatRepository(database.chatDao())
    }

    @After
    fun tearDown() = database.close()

    private suspend fun texts(id: Long) = repository.threadOnce(id)!!.messages.map { it.message.content }

    private suspend fun reply(to: Message, text: String) = repository.addMessage(to.conversationId, to.id, Role.ASSISTANT, text)

    @Test
    fun `history shows the newest message of each conversation`() = runTest {
        val question = repository.startConversation("Hello")
        reply(question, "Hi there")

        val summary = repository.conversations().first().single()
        assertEquals("Hello", summary.title)
        assertEquals("Hi there", summary.lastMessage)
    }

    @Test
    fun `history tells who answered last`() = runTest {
        fun stats(service: String?) = MessageStats(
            model = "Test", backend = "CPU", threads = 4, promptTokens = 10, cachedTokens = 2, promptMillis = 100, promptTokensPerSecond = 80f, replyTokens = 5, replyMillis = 500,
            replyTokensPerSecond = 8.5f, firstTokenMillis = 120, contextUsed = 15, contextSize = 4096, droppedMessages = 0, stopReason = "END", more = ReplyTotals(rounds = 1, service = service),
        )
        suspend fun online() = repository.conversations().first().single().online
        val question = repository.startConversation("Hello")
        assertFalse(online())
        repository.update(reply(question, "from the phone").copy(stats = stats(null)))
        assertFalse(online())
        val online = reply(question, "from a service").copy(stats = stats("Groq"))
        repository.update(online)
        assertTrue(online())
        repository.addMessage(question.conversationId, online.id, Role.USER, "and now?")
        assertTrue(online())
    }

    @Test
    fun `search covers titles and all messages`() = runTest {
        val soup = repository.startConversation("Soup recipe")
        val answer = reply(soup, "Chop the leeks")
        repository.addMessage(soup.conversationId, answer.id, Role.USER, "Thanks")
        repository.startConversation("Kotlin flows")

        val expected = listOf(soup.conversationId)
        assertEquals(expected, repository.conversations("LEEKS").first().map { it.id })
        assertEquals(expected, repository.conversations(" soup ").first().map { it.id })
        assertEquals(2, repository.conversations("").first().size)
    }

    @Test
    fun `search treats wildcards as plain text`() = runTest {
        val percent = repository.startConversation("Save 50% today")
        repository.startConversation("Save 500 today")

        assertEquals(listOf(percent.conversationId), repository.conversations("50%").first().map { it.id })
        assertTrue(repository.conversations("_").first().isEmpty())
        assertTrue(repository.conversations("\\").first().isEmpty())
    }

    @Test
    fun `deleting a conversation deletes its messages`() = runTest {
        val id = repository.startConversation("Hello").conversationId
        repository.delete(id)

        assertNull(repository.threadOnce(id))
        assertTrue(database.chatDao().messages(id).isEmpty())
    }

    @Test
    fun `a regenerated reply becomes a second version and both can be shown`() = runTest {
        val question = repository.startConversation("Question")
        val id = question.conversationId
        val first = reply(question, "First")
        repository.addMessage(id, first.id, Role.USER, "Follow-up")
        val second = reply(question, "Second")

        assertEquals(listOf("Question", "Second"), texts(id))
        val shown = repository.threadOnce(id)!!.messages.last()
        assertEquals(listOf(first.id, second.id), shown.versionIds)
        assertEquals(1, shown.version)

        repository.showVersion(id, first.id)
        assertEquals(listOf("Question", "First", "Follow-up"), texts(id))
    }

    @Test
    fun `even the first message can have versions`() = runTest {
        val question = repository.startConversation("Tpyo")
        repository.addMessage(question.conversationId, null, Role.USER, "Typo")

        val shown = repository.threadOnce(question.conversationId)!!.messages.single()
        assertEquals("Typo", shown.message.content)
        assertEquals(2, shown.versionIds.size)
    }

    @Test
    fun `a branch copies the thread up to a message and leaves the original alone`() = runTest {
        val question = repository.startConversation("Question")
        reply(question, "Old version")
        val answer = reply(question, "Answer")
        repository.addMessage(question.conversationId, answer.id, Role.USER, "Later")

        val branch = repository.branch(question.conversationId, answer.id)
        assertEquals(listOf("Question", "Answer"), texts(branch))
        assertEquals(listOf("Question", "Answer", "Later"), texts(question.conversationId))
    }

    @Test
    fun `branches keep attachments, and files are known until the last message is gone`() = runTest {
        val picture = Attachment(Attachment.Kind.IMAGE, "cat.jpg", "1.jpg")
        val question = repository.startConversation("", listOf(picture))
        assertEquals("cat.jpg", repository.conversations().first().single().title)

        val branch = repository.branch(question.conversationId, question.id)
        repository.delete(question.conversationId)
        assertEquals(listOf(picture), repository.threadOnce(branch)!!.messages.single().message.attachments)
        assertEquals(setOf("1.jpg"), repository.attachmentFiles())

        repository.delete(branch)
        assertTrue(repository.attachmentFiles().isEmpty())
    }

    @Test
    fun `an export can be imported again with versions, thoughts and statistics`() = runTest {
        val question = repository.startConversation("Emoji 🐪 \"quotes\"")
        reply(question, "Old version")
        val stats = MessageStats(
            model = "Test", backend = "CPU", threads = 4, promptTokens = 10, cachedTokens = 2, promptMillis = 100,
            promptTokensPerSecond = 80f, replyTokens = 5, replyMillis = 500, replyTokensPerSecond = 8.5f,
            firstTokenMillis = 120, contextUsed = 15, contextSize = 4096, droppedMessages = 0, stopReason = "END",
        )
        val steps = listOf(AgentStep("Let me look", "", listOf(ToolRecord("1", "get_time", "Time", "{}", ToolRecord.State.DONE, "12:00", 5))))
        repository.update(reply(question, "Answer").copy(thinking = "Hmm", stats = stats, steps = steps))

        assertEquals(1, repository.import(repository.export()))

        val copy = repository.conversations().first().map { it.id }.single { it != question.conversationId }
        val messages = repository.threadOnce(copy)!!.messages
        assertEquals(listOf("Emoji 🐪 \"quotes\"", "Answer"), messages.map { it.message.content })
        assertEquals("Hmm", messages.last().message.thinking)
        assertEquals(stats, messages.last().message.stats)
        assertEquals(steps, messages.last().message.steps)
        assertEquals(2, messages.last().versionIds.size)
    }

    @Test
    fun `broken imports are refused and change nothing`() = runTest {
        val circle = """{"format":"localmind-chats","version":1,"conversations":[{"title":"x","createdAt":1,"updatedAt":1,
            "messages":[{"id":1,"parent":1,"role":"USER","content":"a","createdAt":1}]}]}"""
        for (text in listOf("", "hello", "{}", """{"conversations":[],"format":"other"}""", """{"conversations":[],"version":99}""", circle)) {
            assertThrows(text, InvalidExportException::class.java) { runBlocking { repository.import(text) } }
        }
        assertTrue(repository.conversations().first().isEmpty())
    }

    @Test
    fun `titles use the first line and are cut at a word`() {
        assertEquals("First", titleFrom("\n First \nsecond"))
        val title = titleFrom("word ".repeat(30))
        assertTrue(title, title.endsWith("word…") && title.length <= 61)
    }

    @Test
    fun `settings of a chat go with its branches and exports`() = runTest {
        val question = repository.startConversation("Hello")
        val settings = ModelSettings(temperature = 0.2f, stop = listOf("\n", "End"), mirostat = 2)
        repository.setSettings(question.conversationId, settings)

        val branch = repository.branch(question.conversationId, question.id)
        assertEquals(settings, repository.threadOnce(branch)!!.settings)

        val text = repository.export(question.conversationId)
        repository.delete(question.conversationId)
        repository.delete(branch)
        repository.import(text)
        val imported = repository.conversations().first().single().id
        assertEquals(settings, repository.threadOnce(imported)!!.settings)

        repository.setSettings(imported, ModelSettings())
        assertEquals(ModelSettings(), repository.threadOnce(imported)!!.settings)
    }
}
