package com.localmind.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LocalMindDatabase::class.java)

    @Test
    fun `chats of version 1 become threads`() {
        helper.createDatabase("test", 1).use { db ->
            for (id in 1..2) db.execSQL("INSERT INTO conversations (id, title, createdAt, updatedAt) VALUES ($id, 'Chat $id', 1, 1)")
            // Messages of two chats, mixed.
            for ((id, chat) in listOf(1 to 1, 2 to 2, 3 to 1, 4 to 1)) {
                db.execSQL("INSERT INTO messages (id, conversationId, role, content, createdAt) VALUES ($id, $chat, 'USER', 'm$id', 1)")
            }
        }
        // This also compares the tables with what Room expects.
        val db = helper.runMigrationsAndValidate("test", 2, true, MIGRATION_1_2)

        db.query("SELECT parentId FROM messages ORDER BY id").use { cursor ->
            val parents = buildList { while (cursor.moveToNext()) add(if (cursor.isNull(0)) null else cursor.getLong(0)) }
            assertEquals(listOf(null, null, 1L, 3L), parents)
        }
        db.query("SELECT leafId FROM conversations ORDER BY id").use { cursor ->
            assertTrue(cursor.moveToNext())
            assertEquals(4L, cursor.getLong(0))
            assertTrue(cursor.moveToNext())
            assertEquals(2L, cursor.getLong(0))
        }
    }

    @Test
    fun `models and messages of version 2 get the new columns`() {
        helper.createDatabase("test3", 2).use { db ->
            db.execSQL("INSERT INTO conversations (id, title, createdAt, updatedAt) VALUES (1, 'Chat', 1, 1)")
            db.execSQL("INSERT INTO messages (id, conversationId, role, content, createdAt) VALUES (1, 1, 'USER', 'm', 1)")
        }
        helper.runMigrationsAndValidate("test3", 3, true, MIGRATION_2_3).query("SELECT attachments FROM messages").use { cursor ->
            assertTrue(cursor.moveToNext())
            assertEquals("[]", cursor.getString(0))
        }
    }

    @Test
    fun `models of version 3 do not know yet how much they can think`() {
        helper.createDatabase("test4", 3).use { db ->
            db.execSQL(
                "INSERT INTO models (name, fileName, sizeBytes, architecture, quantization, parameters, contextLength, " +
                    "contextBytesPerToken, hasChatTemplate, supportsTools, addedAt) VALUES ('m', 'm.gguf', 1, 'a', 'q', 1, 1, 1, 1, 1, 1)",
            )
        }
        helper.runMigrationsAndValidate("test4", 4, true, MIGRATION_3_4).query("SELECT thinkingLevels FROM models").use { cursor ->
            assertTrue(cursor.moveToNext())
            assertTrue(cursor.isNull(0))
        }
    }

    @Test
    fun `version 5 has a place for downloads`() {
        helper.createDatabase("test5", 4).close()
        helper.runMigrationsAndValidate("test5", 5, true, MIGRATION_4_5)
    }

    @Test
    fun `version 6 knows vision parts and memory cards`() {
        helper.createDatabase("test6", 5).close()
        helper.runMigrationsAndValidate("test6", 6, true, MIGRATION_5_6)
    }

    @Test
    fun `version 7 keeps chats and has a place for speed tests`() {
        helper.createDatabase("test7", 6).use { db ->
            db.execSQL("INSERT INTO conversations (id, title, createdAt, updatedAt) VALUES (1, 'Chat', 1, 1)")
        }
        helper.runMigrationsAndValidate("test7", 7, true, MIGRATION_6_7).query("SELECT title, settings FROM conversations").use { cursor ->
            assertTrue(cursor.moveToNext())
            assertEquals("Chat", cursor.getString(0))
            assertTrue(cursor.isNull(1))
        }
    }

    @Test
    fun `messages of version 7 have no steps of an agent`() {
        helper.createDatabase("test8", 7).use { db ->
            db.execSQL("INSERT INTO conversations (id, title, createdAt, updatedAt) VALUES (1, 'Chat', 1, 1)")
            db.execSQL("INSERT INTO messages (id, conversationId, role, content, createdAt) VALUES (1, 1, 'USER', 'm', 1)")
        }
        helper.runMigrationsAndValidate("test8", 8, true, MIGRATION_7_8).query("SELECT steps FROM messages").use { cursor ->
            assertTrue(cursor.moveToNext())
            assertEquals("[]", cursor.getString(0))
        }
    }

    @Test
    fun `version 9 has goals and finds old messages`() {
        helper.createDatabase("test9", 8).use { db ->
            db.execSQL("INSERT INTO conversations (id, title, createdAt, updatedAt) VALUES (1, 'Chat', 1, 1)")
            db.execSQL("INSERT INTO messages (id, conversationId, role, content, createdAt) VALUES (7, 1, 'USER', 'green tea', 1)")
        }
        val db = helper.runMigrationsAndValidate("test9", 9, true, MIGRATION_8_9)
        db.query("SELECT rowid FROM messages_fts WHERE messages_fts MATCH 'tea'").use { cursor ->
            assertTrue(cursor.moveToNext())
            assertEquals(7, cursor.getInt(0))
        }
    }

    @Test
    fun `chats of version 9 have no project`() {
        helper.createDatabase("test10", 9).use { it.execSQL("INSERT INTO conversations (id, title, createdAt, updatedAt, pinned, temporary) VALUES (1, 'Chat', 1, 1, 0, 0)") }
        helper.runMigrationsAndValidate("test10", 10, true, MIGRATION_9_10).query("SELECT title, project FROM conversations").use { cursor ->
            assertTrue(cursor.moveToNext())
            assertTrue(cursor.isNull(1))
        }
    }

    @Test
    fun `chats of version 10 have no summary`() {
        helper.createDatabase("test11", 10).use { it.execSQL("INSERT INTO conversations (id, title, createdAt, updatedAt, pinned, temporary) VALUES (1, 'Chat', 1, 1, 0, 0)") }
        helper.runMigrationsAndValidate("test11", 11, true, MIGRATION_10_11).query("SELECT summary, summaryUntil FROM conversations").use { cursor ->
            assertTrue(cursor.moveToNext())
            assertTrue(cursor.isNull(0) && cursor.isNull(1))
        }
    }

    @Test
    fun `version 12 has a table for facts`() {
        helper.createDatabase("test12", 11).close()
        helper.runMigrationsAndValidate("test12", 12, true, MIGRATION_11_12).run {
            execSQL("INSERT INTO facts (text, createdAt, updatedAt) VALUES ('Likes tea', 1, 1)")
            query("SELECT previous, vector FROM facts").use { assertTrue(it.moveToNext() && it.getString(0) == "" && it.isNull(1)) }
        }
    }

    @Test
    fun `version 13 has reminders`() {
        helper.createDatabase("test13", 12).close()
        helper.runMigrationsAndValidate("test13", 13, true, MIGRATION_12_13).execSQL("INSERT INTO reminders (text, at) VALUES ('Tea', 1)")
    }
}
