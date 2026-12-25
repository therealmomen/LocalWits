package com.localmind.data.search

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.localmind.data.chat.Message
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ln

/** The words of all messages. SQLite keeps it up to date, and it holds no second copy of the text. */
@Fts4(contentEntity = Message::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "messages_fts")
data class MessageWords(val content: String)

/** A document that the user has given to the models for good. */
@Entity(tableName = "library_files")
data class LibraryFile(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val length: Int, val addedAt: Long)

/** A part of a document, small enough for a model to read. */
@Entity(
    tableName = "passages",
    foreignKeys = [ForeignKey(LibraryFile::class, ["id"], ["fileId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("fileId")],
)
data class Passage(@PrimaryKey(autoGenerate = true) val id: Long = 0, val fileId: Long, val text: String)

@Fts4(contentEntity = Passage::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "passages_fts")
data class PassageWords(val text: String)

/** [info] is what matchinfo() of SQLite tells about it. */
class Match(val id: Long, val info: ByteArray)

/** A text that can be found: a message, or a part of a document of the library. */
data class TextRef(val kind: Kind, val id: Long) {
    enum class Kind { MESSAGE, PASSAGE }
}

data class TextSize(val id: Long, val length: Int)

/** Finds texts by their meaning. */
interface MeaningSearch {
    class Near(val text: TextRef, /** Which of its [pieces] it is. */ val piece: Int)

    /** The nearest first; empty when it is not ready. */
    suspend fun find(question: String, count: Int): List<Near>

    /** What [text] means, in numbers; null when it is not ready. */
    suspend fun vector(text: String): FloatArray? = null
}

data class FoundText(val id: Long, val source: String, val text: String, val time: Long)

@Dao
interface SearchDao {
    @Query("SELECT rowid AS id, matchinfo(messages_fts, 'pcnalx') AS info FROM messages_fts WHERE messages_fts MATCH :query LIMIT 5000")
    suspend fun matchingMessages(query: String): List<Match>

    @Query("SELECT rowid AS id, matchinfo(passages_fts, 'pcnalx') AS info FROM passages_fts WHERE passages_fts MATCH :query LIMIT 5000")
    suspend fun matchingPassages(query: String): List<Match>

    @Query(
        "SELECT m.id, c.title AS source, m.content AS text, m.createdAt AS time FROM messages m JOIN conversations c ON c.id = m.conversationId " +
            "WHERE m.id IN (:ids) AND c.temporary = 0 AND c.id != :except",
    )
    suspend fun messages(ids: List<Long>, except: Long): List<FoundText>

    @Query("SELECT p.id, f.name AS source, p.text, f.addedAt AS time FROM passages p JOIN library_files f ON f.id = p.fileId WHERE p.id IN (:ids)")
    suspend fun passages(ids: List<Long>): List<FoundText>

    /** The words of an index, see [WORD_LISTS]. */
    @RawQuery
    suspend fun words(query: SupportSQLiteQuery): List<String>

    /** Whatever changes in the texts, this tells again. */
    @Query("SELECT (SELECT COUNT(*) FROM messages) + (SELECT COUNT(*) FROM conversations) + (SELECT COUNT(*) FROM passages)")
    fun observeChanges(): Flow<Int>

    @Query("SELECT m.id, length(m.content) AS length FROM messages m JOIN conversations c ON c.id = m.conversationId WHERE c.temporary = 0 AND trim(m.content) != '' ORDER BY m.id DESC")
    suspend fun messageSizes(): List<TextSize>

    @Query("SELECT id, length(text) AS length FROM passages ORDER BY id DESC")
    suspend fun passageSizes(): List<TextSize>

    @Query("SELECT content FROM messages WHERE id = :id")
    suspend fun messageText(id: Long): String?

    @Query("SELECT text FROM passages WHERE id = :id")
    suspend fun passageText(id: Long): String?

    @Query("SELECT * FROM library_files ORDER BY id DESC")
    fun observeFiles(): Flow<List<LibraryFile>>

    @Insert
    suspend fun insert(file: LibraryFile): Long

    @Insert
    suspend fun insert(passages: List<Passage>)

    @Transaction
    suspend fun add(file: LibraryFile, parts: List<String>) {
        val id = insert(file)
        insert(parts.map { Passage(fileId = id, text = it) })
    }

    @Query("DELETE FROM library_files WHERE id = :id")
    suspend fun delete(id: Long)
}

/** Lists of the words that the indexes have. SQLite makes them up from the indexes, so they take no storage. */
internal val WORD_LISTS = listOf(
    "CREATE VIRTUAL TABLE IF NOT EXISTS messages_words USING fts4aux(messages_fts)",
    "CREATE VIRTUAL TABLE IF NOT EXISTS passages_words USING fts4aux(passages_fts)",
)

/**
 * Finds parts of the user's documents and old chats, with one or more of three ways that the user can switch on and off,
 * see [SearchOptions]. The index of the words is built into SQLite: it lies on the storage and needs no memory while
 * nobody searches.
 */
@Singleton
class LocalSearch @Inject constructor(private val dao: SearchDao, private val settings: SettingsRepository, private val meaning: MeaningSearch) {
    val files: Flow<List<LibraryFile>> = dao.observeFiles()

    suspend fun add(name: String, length: Int, parts: List<String>) =
        dao.add(LibraryFile(name = name, length = length, addedAt = System.currentTimeMillis()), parts)

    suspend fun delete(file: LibraryFile) = dao.delete(file.id)

    /** The best parts first. [exceptChat] is the one that the model sees anyway. */
    suspend fun find(question: String, exceptChat: Long?, count: Int): List<FoundText> = withContext(Dispatchers.Default) {
        val ways = settings.options.first().search
        val lists = buildList {
            if (ways.words) add(byWords(ftsQuery(question)))
            if (ways.spelling) add(byWords(similarQuery(question)))
        }
        val near = if (ways.meaning) meaning.find(question, MOST_CANDIDATES) else emptyList()
        val scores = fused(lists + listOf(near.map { it.text }.distinct()))
        // Some are left out here: those of private chats and of the open one.
        val pieces = near.reversed().associate { it.text to it.piece }
        val found = scores.keys.groupBy({ it.kind }, { it.id }).flatMap { (kind, ids) ->
            val texts = if (kind == TextRef.Kind.PASSAGE) dao.passages(ids) else dao.messages(ids, exceptChat ?: 0)
            texts.map { TextRef(kind, it.id) to it }
        }
        found.sortedByDescending { scores.getValue(it.first) }.map { (ref, found) ->
            if (ref.kind == TextRef.Kind.PASSAGE) return@map found
            val byWords = lists.any { ref in it }
            found.copy(text = (if (byWords) null else pieces(found.text).getOrNull(pieces[ref] ?: 0)) ?: around(found.text, question))
        }.distinctBy { it.text }.take(count)
    }

    private suspend fun byWords(query: String): List<TextRef> {
        if (query.isEmpty()) return emptyList()
        val messages = best(dao.matchingMessages(query)).mapKeys { TextRef(TextRef.Kind.MESSAGE, it.key) }
        val passages = best(dao.matchingPassages(query)).mapKeys { TextRef(TextRef.Kind.PASSAGE, it.key) }
        return (messages + passages).entries.sortedByDescending { it.value }.map { it.key }
    }

    /** The words of the indexes that are spelled like those of the question. */
    private suspend fun similarQuery(question: String): String {
        val known = listOf("messages_words", "passages_words").flatMap { dao.words(SimpleSQLiteQuery("SELECT term FROM $it WHERE col = '*'")) }.toSet()
        return wordsOf(question).distinct().take(MOST_WORDS).flatMap { similarWords(it, known, SIMILAR_WORDS) }.distinct().joinToString(" OR ") { "\"$it\"" }
    }

    private fun best(matches: List<Match>): Map<Long, Double> =
        matches.map { it.id to bm25(it.info) }.sortedByDescending { it.second }.take(MOST_CANDIDATES).toMap()

    private companion object {
        const val MOST_CANDIDATES = 100
        const val SIMILAR_WORDS = 8
    }
}

/** One order out of several: what stands high in one list or in more than one comes first. Their own numbers cannot be compared. */
internal fun <T> fused(lists: List<List<T>>): Map<T, Double> = buildMap {
    for (list in lists) list.forEachIndexed { place, item -> put(item, (get(item) ?: 0.0) + 1.0 / (60 + place)) }
}

/** A text cut into short parts for a search model, where possible after a line or a sentence. In long parts the meaning gets blurred. */
fun pieces(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length && size < MOST_PIECES) {
        var end = minOf(start + PIECE_CHARS, text.length)
        if (end < text.length) {
            val least = start + PIECE_CHARS / 3
            end = PIECE_ENDS.firstNotNullOfOrNull { marks -> text.lastIndexOfAny(marks, end - 1).takeIf { it > least } }?.plus(1) ?: end
        }
        text.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let(::add)
        start = end
    }
}

/** For a model: where each part is from, and what it says. */
fun List<FoundText>.asText(): String = joinToString("\n\n") { "[${it.source}, ${DateFormat.getDateInstance().format(Date(it.time))}]\n${it.text.trim()}" }

/** How well a text fits, by the usual formula: rare words count more, and long texts have it less easy. */
internal fun bm25(info: ByteArray): Double {
    val numbers = ByteBuffer.wrap(info).order(ByteOrder.nativeOrder()).asIntBuffer()
    val words = numbers[0] // there is a single column
    val texts = numbers[2].toDouble()
    val average = numbers[3].coerceAtLeast(1)
    val length = numbers[4]
    return (0 until words).sumOf { word ->
        val count = numbers[5 + word * 3]
        val having = numbers[5 + word * 3 + 2]
        ln(1 + (texts - having + 0.5) / (having + 0.5)) * count * 2.2 / (count + 1.2 * (0.25 + 0.75 * length / average))
    }
}

/** Any of the words, each with any ending. Nothing that the user writes can become part of the syntax. */
internal fun ftsQuery(question: String): String = wordsOf(question).distinct().take(MOST_WORDS).flatMap { word ->
    val end = if (word.length > 2) "*" else ""
    // The index has Arabic words together with their article.
    if (word.any { it in '\u0620'..'\u064A' }) listOf(word + end, "ال$word$end") else listOf(word + end)
}.joinToString(" OR ")

private fun around(text: String, question: String): String {
    if (text.length <= MOST_CHARS) return text
    val low = text.lowercase()
    val first = wordsOf(question).map { low.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: 0
    val start = (first - MOST_CHARS / 3).coerceIn(0, text.length - MOST_CHARS)
    return (if (start > 0) "…" else "") + text.substring(start, start + MOST_CHARS) + "…"
}

private const val MOST_CHARS = 900
private const val PIECE_CHARS = 400
private const val MOST_PIECES = 40
private val PIECE_ENDS = listOf(charArrayOf('\n'), charArrayOf('.', '!', '?', '؟', '。'), charArrayOf(' '))
private const val MOST_WORDS = 12

private val word = Regex("[\\p{L}\\p{N}]+")
private val vowelMarks = Regex("[\\u064B-\\u0652]")

/** Words without the endings and articles that would keep "file" from finding "files". */
fun wordsOf(text: String): List<String> = word.findAll(text.lowercase().replace(vowelMarks, "")).map { it.value }
    .filter { it.length > 1 || it[0].isDigit() || it[0].code > 0x2E80 }.map { w ->
        when {
            w.startsWith("ال") && w.length > 4 -> w.drop(2)
            w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
            w.length > 4 && (w.endsWith("es") || w.endsWith("ed")) -> w.dropLast(2)
            w.length > 3 && w.endsWith("s") -> w.dropLast(1)
            else -> w
        }
    }.toList()
