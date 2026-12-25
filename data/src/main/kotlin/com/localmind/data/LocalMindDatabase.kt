package com.localmind.data

import com.localmind.data.agent.ReminderDao
import com.localmind.data.agent.Reminder
import com.localmind.data.memory.FactDao
import com.localmind.data.memory.Fact
import com.localmind.data.chat.ReplyTotalsConverter
import com.localmind.data.model.UsageDao
import com.localmind.data.model.Usage
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.localmind.data.agent.Goal
import com.localmind.data.agent.GoalDao
import com.localmind.data.agent.GoalStepConverter
import com.localmind.data.chat.AgentStepConverter
import com.localmind.data.chat.AttachmentConverter
import com.localmind.data.chat.ChatDao
import com.localmind.data.chat.Conversation
import com.localmind.data.chat.Message
import com.localmind.data.model.Benchmark
import com.localmind.data.model.BenchmarkDao
import com.localmind.data.model.Download
import com.localmind.data.model.DownloadDao
import com.localmind.data.model.InstalledModel
import com.localmind.data.model.ModelDao
import com.localmind.data.model.ThinkingLevelsConverter
import com.localmind.data.search.LibraryFile
import com.localmind.data.search.MessageWords
import com.localmind.data.search.Passage
import com.localmind.data.search.PassageWords
import com.localmind.data.search.SearchDao
import com.localmind.data.search.WORD_LISTS

@Database(entities = [Conversation::class, Message::class, InstalledModel::class, Download::class, Benchmark::class, Goal::class, MessageWords::class, LibraryFile::class, Passage::class, PassageWords::class, Usage::class, Fact::class, Reminder::class], version = 13)
@TypeConverters(AttachmentConverter::class, AgentStepConverter::class, ThinkingLevelsConverter::class, GoalStepConverter::class, ReplyTotalsConverter::class)
abstract class LocalMindDatabase : RoomDatabase() {
    abstract fun factDao(): FactDao
    abstract fun reminderDao(): ReminderDao
    abstract fun chatDao(): ChatDao
    abstract fun modelDao(): ModelDao
    abstract fun downloadDao(): DownloadDao
    abstract fun benchmarkDao(): BenchmarkDao
    abstract fun goalDao(): GoalDao
    abstract fun usageDao(): UsageDao
    abstract fun searchDao(): SearchDao
}

internal object WordLists : RoomDatabase.Callback() {
    override fun onOpen(db: SupportSQLiteDatabase) = WORD_LISTS.forEach(db::execSQL)
}

/** Messages become a tree, replies get statistics, and there are models. */
internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE conversations ADD COLUMN leafId INTEGER")
        db.execSQL("ALTER TABLE messages ADD COLUMN parentId INTEGER")
        db.execSQL("ALTER TABLE messages ADD COLUMN thinking TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE messages ADD COLUMN error TEXT")
        for ((name, type) in listOf(
            "model" to "TEXT",
            "backend" to "TEXT",
            "threads" to "INTEGER",
            "promptTokens" to "INTEGER",
            "cachedTokens" to "INTEGER",
            "promptMillis" to "INTEGER",
            "promptTokensPerSecond" to "REAL",
            "replyTokens" to "INTEGER",
            "replyMillis" to "INTEGER",
            "replyTokensPerSecond" to "REAL",
            "firstTokenMillis" to "INTEGER",
            "contextUsed" to "INTEGER",
            "contextSize" to "INTEGER",
            "droppedMessages" to "INTEGER",
            "stopReason" to "TEXT",
        )) {
            db.execSQL("ALTER TABLE messages ADD COLUMN stats_$name $type")
        }
        // Until now every message simply followed the one before it.
        db.execSQL(
            "UPDATE messages SET parentId = (SELECT MAX(p.id) FROM messages p " +
                "WHERE p.conversationId = messages.conversationId AND p.id < messages.id)",
        )
        db.execSQL("UPDATE conversations SET leafId = (SELECT MAX(id) FROM messages WHERE conversationId = conversations.id)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS models (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, " +
                "fileName TEXT NOT NULL, sizeBytes INTEGER NOT NULL, architecture TEXT NOT NULL, " +
                "quantization TEXT NOT NULL, parameters INTEGER NOT NULL, contextLength INTEGER NOT NULL, " +
                "contextBytesPerToken INTEGER NOT NULL, hasChatTemplate INTEGER NOT NULL, " +
                "supportsTools INTEGER NOT NULL, addedAt INTEGER NOT NULL)",
        )
    }
}

/** Messages can have attachments, and models a vision part and settings of their own. */
internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN attachments TEXT NOT NULL DEFAULT '[]'")
        db.execSQL("ALTER TABLE models ADD COLUMN projectorFile TEXT")
        db.execSQL("ALTER TABLE models ADD COLUMN projectorBytes INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE models ADD COLUMN sees INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE models ADD COLUMN hears INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE models ADD COLUMN settings TEXT")
    }
}

/** The app knows how much each model can think. */
internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE models ADD COLUMN thinkingLevels TEXT")
    }
}

/** Models can be downloaded. */
internal val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE models ADD COLUMN source TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS downloads (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, repo TEXT NOT NULL, " +
                "revision TEXT NOT NULL, path TEXT NOT NULL, name TEXT NOT NULL, sizeBytes INTEGER NOT NULL, sha256 TEXT, " +
                "state TEXT NOT NULL, error TEXT, addedAt INTEGER NOT NULL)",
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_downloads_repo_path ON downloads (repo, path)")
    }
}

/** Downloads can bring a vision part, and models can live on a memory card. */
internal val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN projector TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN modelId INTEGER")
        db.execSQL("ALTER TABLE models ADD COLUMN folder TEXT")
    }
}

/** Chats have settings of their own, and speed tests are kept. */
internal val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE conversations ADD COLUMN settings TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS benchmarks (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, startedAt INTEGER NOT NULL, " +
                "modelId INTEGER NOT NULL, model TEXT NOT NULL, backend TEXT NOT NULL, threads INTEGER NOT NULL, runs INTEGER NOT NULL, " +
                "promptTokens INTEGER NOT NULL, replyTokens INTEGER NOT NULL, promptSpeed REAL NOT NULL, replySpeed REAL NOT NULL, " +
                "slowestReply REAL NOT NULL, fastestReply REAL NOT NULL, firstTokenMillis INTEGER NOT NULL, loadMillis INTEGER NOT NULL, " +
                "memoryBytes INTEGER NOT NULL, celsiusBefore REAL NOT NULL, celsiusAfter REAL NOT NULL)",
        )
    }
}

/** Replies can use tools. */
internal val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN steps TEXT NOT NULL DEFAULT '[]'")
    }
}

/** The model can work on goals and search old chats and a library, and chats can be pinned or private. */
internal val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS goals (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, objective TEXT NOT NULL, state TEXT NOT NULL, " +
                "steps TEXT NOT NULL, notes TEXT NOT NULL, question TEXT, report TEXT, repeatMinutes INTEGER, nextRunAt INTEGER NOT NULL, " +
                "createdAt INTEGER NOT NULL, runs INTEGER NOT NULL)",
        )
        db.execSQL("ALTER TABLE conversations ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE conversations ADD COLUMN temporary INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts USING FTS4(content TEXT NOT NULL, tokenize=unicode61, content=`messages`)")
        db.execSQL("INSERT INTO messages_fts(messages_fts) VALUES('rebuild')") // with the messages there are
        db.execSQL("CREATE TABLE IF NOT EXISTS library_files (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, length INTEGER NOT NULL, addedAt INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS passages (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, fileId INTEGER NOT NULL, text TEXT NOT NULL, " +
                "FOREIGN KEY(fileId) REFERENCES library_files(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_passages_fileId ON passages (fileId)")
        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS passages_fts USING FTS4(text TEXT NOT NULL, tokenize=unicode61, content=`passages`)")
    }
}

/** Chats can write code in a project, goals can belong to the models of services, and the use of every model is counted. */
internal val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE conversations ADD COLUMN project TEXT")
        db.execSQL("ALTER TABLE goals ADD COLUMN cloud INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE messages ADD COLUMN stats_more TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS usage (day INTEGER NOT NULL, service TEXT NOT NULL, model TEXT NOT NULL, requests INTEGER NOT NULL, promptTokens INTEGER NOT NULL, " +
                "cachedTokens INTEGER NOT NULL, replyTokens INTEGER NOT NULL, thinkingTokens INTEGER NOT NULL, replyMillis INTEGER NOT NULL, promptMillis INTEGER NOT NULL, " +
                "cost REAL, PRIMARY KEY(day, service, model))",
        )
    }
}

/** Long chats have a summary of their older messages. */
internal val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE conversations ADD COLUMN summary TEXT")
        db.execSQL("ALTER TABLE conversations ADD COLUMN summaryUntil INTEGER")
    }
}

/** What is remembered about the user has its own table, with what each fact said before. */
internal val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `facts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, `previous` TEXT NOT NULL DEFAULT '', `vector` BLOB)",
        )
    }
}

internal val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `reminders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `text` TEXT NOT NULL, `at` INTEGER NOT NULL)")
        db.execSQL("ALTER TABLE `goals` ADD COLUMN `plan` TEXT")
    }
}
