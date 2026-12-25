package com.localmind.app.chat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.localmind.data.LocalMindDatabase
import com.localmind.data.chat.Attachment
import com.localmind.data.chat.ChatRepository
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class AttachmentStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val database = Room.inMemoryDatabaseBuilder(context, LocalMindDatabase::class.java).build()
    private val store = AttachmentStore(context, MainScope(), ChatRepository(database.chatDao()))

    @After
    fun close() = database.close()

    @Test
    fun `photos are made smaller and stored as JPEG`() = runBlocking {
        val source = File(context.cacheDir, "big.png")
        source.outputStream().use {
            Bitmap.createBitmap(4000, 2000, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val attachment = store.addImage(Uri.fromFile(source))

        assertEquals(Attachment.Kind.IMAGE, attachment.kind)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(store.file(attachment).path, size)
        assertEquals("image/jpeg", size.outMimeType)
        assertEquals(1536 to 768, size.outWidth to size.outHeight)
    }

    @Test
    fun `damaged photos give a message for the user and leave nothing behind`() {
        val source = File(context.cacheDir, "broken.jpg").apply { writeText("not a picture") }
        assertThrows(AttachmentException::class.java) { runBlocking { store.addImage(Uri.fromFile(source)) } }
        assertTrue(File(context.filesDir, "attachments").list().orEmpty().isEmpty())
    }
}
