package com.localmind.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.localmind.app.chat.AttachmentStore
import com.localmind.app.privacy.AppLock
import com.localmind.app.privacy.isOnThisPhone
import com.localmind.app.privacy.seemsSecret
import com.localmind.app.privacy.withoutMetadata
import com.localmind.data.LocalMindDatabase
import com.localmind.data.chat.Attachment
import com.localmind.data.chat.ChatRepository
import com.localmind.data.chat.Role
import com.localmind.data.settings.AppOptions
import com.localmind.data.settings.Privacy
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PrivacyTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `only the question before a service is on at first, also with the settings of an older version`() {
        assertEquals(Privacy(), AppOptions.fromJson("""{"cloud":true}""").privacy)
        assertEquals(Privacy(false, 0, false, true, false, false, false, false, false, false, false, 0), Privacy())
        assertTrue(AppOptions.fromJson("""{"cloud":true}""").asksService)
        assertFalse(AppOptions(cloud = true, privacy = Privacy(localOnly = true)).asksService)
        assertFalse(AppOptions.fromJson(AppOptions(privacy = Privacy(askBeforeCloud = false)).toJson()).privacy.askBeforeCloud)
    }

    @Test
    fun `passwords and keys are found`() {
        val secrets = listOf(
            "my password is hunter2", "Password: correcthorse", "API_KEY=abcd1234efgh", "use gsk_abcdefghijklmnop1234567890 for it", "\"token\": \"9f8e7d6c5b\"",
            "sk-proj-abcdefghijklmnopqrstuvwxyz", "-----BEGIN OPENSSH PRIVATE KEY-----", "ghp_abcdefghijklmnopqrstuvwxyz0123456789", "كلمة السر: 12345678", "الرقم السري هو 4821",
            "aB3dE5fG7hJ9kL1mN3pQ5rS7tU9vW1xY",
        )
        for (text in secrets) assertTrue(text, seemsSecret(text))
        val harmless = listOf(
            "I forgot my password, what can I do?", "the password is wrong", "val password: String", "password: <your password>", "token = getToken()", "How many tokens per second?",
            "commit 3ad84460000000000000000000000000000000ab", "const apiKey = null", "Make the button bigger", "the pin is broken",
        )
        for (text in harmless) assertFalse(text, seemsSecret(text))
    }

    @Test
    fun `only servers on the phone itself count as local`() {
        for (url in listOf("http://127.0.0.1:8080/mcp", "http://localhost/mcp", "http://[::1]:3000")) assertTrue(url, isOnThisPhone(url))
        for (url in listOf("https://mcp.notion.com/mcp", "http://192.168.1.5/mcp", "http://127.0.0.1.example.com", "http://localhost@example.com/", "nonsense")) assertFalse(url, isOnThisPhone(url))
    }

    private fun photo(): File = File(context.cacheDir, "photo.jpg").apply {
        outputStream().use { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(path).run {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "30/1,2/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "31/1,14/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
            setAttribute(ExifInterface.TAG_MODEL, "Camera")
            saveAttributes()
        }
    }

    private fun placeIn(bytes: ByteArray) = ExifInterface(bytes.inputStream()).getAttribute(ExifInterface.TAG_GPS_LATITUDE)

    @Test
    fun `the location of a photo is taken out, and a picture without one stays as it is`() {
        val file = photo()
        assertNotNull(placeIn(file.readBytes()))
        val clean = withoutMetadata(file)
        assertNull(placeIn(clean))
        assertNull(ExifInterface(clean.inputStream()).getAttribute(ExifInterface.TAG_MODEL))
        assertEquals(40, BitmapFactory.decodeByteArray(clean, 0, clean.size).width)
        file.writeBytes(clean)
        assertTrue(clean.contentEquals(withoutMetadata(file)))
    }

    @Test
    fun `attached photos have never kept their location`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, LocalMindDatabase::class.java).build()
        val store = AttachmentStore(context, MainScope(), ChatRepository(database.chatDao()))
        assertNull(placeIn(store.file(store.addImage(Uri.fromFile(photo()))).readBytes()))
        database.close()
    }

    @Test
    fun `old chats go with their files, but not pinned ones or those in use`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, LocalMindDatabase::class.java).build()
        val chats = ChatRepository(database.chatDao())
        val store = AttachmentStore(context, MainScope(), chats)
        val ids = List(4) { chats.startConversation("chat $it", listOf(store.addImage(Uri.fromFile(photo())))).conversationId }
        chats.addMessage(ids[0], null, Role.ASSISTANT, "answer")
        for (id in ids.take(3)) database.chatDao().touch(id, 1_000)
        chats.pin(ids[1], true)
        val files = File(context.filesDir, "attachments")
        assertEquals(4, files.list()?.size)

        assertEquals(1, chats.countOld(2_000, listOf(ids[2])))
        store.deletingFiles { chats.deleteOld(2_000, listOf(ids[2])) }
        assertEquals(ids.drop(1), chats.conversations().first().map { it.id }.sorted())
        assertEquals(3, files.list()?.size)

        store.deletingFiles { chats.deleteAll() }
        assertEquals(0, chats.conversations().first().size)
        assertEquals(0, files.list()?.size)
        database.close()
    }

    @Test
    fun `the app locks again after the chosen time`() = runBlocking {
        var time = 0L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val file = File(context.cacheDir, "lock.preferences_pb")
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { file })
        suspend fun choose(minutes: Int) = settings.changeOptions { it.copy(privacy = Privacy(appLock = true, lockAfterMinutes = minutes)) }

        val without = AppLock(scope, settings) { time }
        assertEquals(false, without.locked.first { it != null })
        choose(0)
        val lock = AppLock(scope, settings) { time }
        assertEquals(true, lock.locked.first { it != null }) // every start of the app
        assertTrue(lock.isLocked())
        lock.open()
        lock.locked.first { it == false }
        lock.leave()
        lock.locked.first { it == true }
        // Away for a moment only, or in a question for a permission.
        lock.open()
        lock.leaving()
        assertTrue(lock.isLocked())
        lock.enter()
        lock.locked.first { it == true }
        lock.open()
        lock.locked.first { it == false }
        lock.leaving()
        lock.stay()
        lock.enter()
        assertFalse(lock.isLocked())

        choose(5)
        val later = AppLock(scope, settings) { time }
        later.locked.first { it != null }
        later.open()
        later.leave()
        time += 4 * 60_000
        assertFalse(later.isLocked())
        later.enter()
        assertFalse(later.isLocked())
        later.leave()
        time += 5 * 60_000
        assertTrue(later.isLocked()) // also when the timer is late
        later.enter()
        later.locked.first { it == true }
        assertTrue(later.isLocked())

        choose(Privacy.AT_RESTART)
        val seldom = AppLock(scope, settings) { time }
        seldom.locked.first { it != null }
        seldom.open()
        seldom.leave()
        time += 1_000_000_000
        seldom.enter()
        assertFalse(seldom.isLocked())
        scope.cancel()
    }
}
