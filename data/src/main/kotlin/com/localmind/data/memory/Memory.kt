package com.localmind.data.memory

import com.localmind.data.search.MeaningSearch
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** As it is kept: in one line. */
fun asFact(text: String): String = text.trim().replace(Regex("\\s+"), " ").take(Memory.MAX_FACT)

/** What became of a new fact. */
class Remembered(val id: Long, /** What it took the place of. */ val replaced: List<String>, /** Others about the same, that may be outdated now. */ val similar: List<String>)

/**
 * What is remembered about the user. Nothing disappears without the user knowing: a new fact that contradicts an old one takes its
 * place, and the old wording is kept with it.
 */
@Singleton
class Memory @Inject constructor(private val dao: FactDao, private val settings: SettingsRepository, private val meaning: MeaningSearch) {
    private val changing = Mutex()

    @Volatile
    private var ready = false

    /** The one changed last comes first. */
    val facts: Flow<List<Fact>> = dao.observeAll().onStart { prepare() }

    suspend fun all(): List<Fact> {
        prepare()
        return dao.all()
    }

    /** Versions before 0.14 kept the facts in the settings. */
    private suspend fun prepare() {
        if (ready) return
        changing.withLock {
            val old = settings.agent.first().memory
            val known = dao.all().map { it.text }
            val now = System.currentTimeMillis()
            (old - known.toSet()).forEachIndexed { i, text -> dao.insert(Fact(text = text, createdAt = now + i, updatedAt = now + i)) }
            if (old.isNotEmpty()) settings.changeAgent { it.copy(memory = emptyList()) }
            ready = true
        }
    }

    suspend fun remember(text: String): Remembered {
        prepare()
        val fact = asFact(text)
        require(fact.isNotEmpty())
        return changing.withLock {
            val known = dao.all()
            val now = System.currentTimeMillis()
            val outdated = known.filter { replaces(fact, it.text) }
            val id = if (outdated.isEmpty()) dao.insert(Fact(text = fact, createdAt = now, updatedAt = now)) else {
                val kept = outdated.first()
                val earlier = outdated.flatMap { listOf(it.text) + it.earlier }.filter { it != fact }.distinct()
                dao.change(kept.id, fact, earlier.joinToString("\n"), now)
                outdated.drop(1).forEach { dao.delete(it.id) }
                kept.id
            }
            val words = words(fact)
            val similar = (known - outdated.toSet()).filter { wordScore(words, words(it.text)) >= SIMILAR }.take(3).map { it.text }
            Remembered(id, outdated.map { it.text }.filter { it != fact }, similar)
        }
    }

    /** Takes the last change back: the fact says what it said before, or is gone if it was new. */
    suspend fun undo(id: Long) = changing.withLock {
        val fact = dao.byId(id) ?: return@withLock
        val before = fact.earlier.firstOrNull() ?: return@withLock dao.delete(id)
        dao.change(id, before, fact.earlier.drop(1).joinToString("\n"), System.currentTimeMillis())
    }

    /** By the user, who knows best. */
    suspend fun edit(id: Long, text: String) = changing.withLock {
        val fact = dao.byId(id) ?: return@withLock
        val new = asFact(text)
        if (new.isNotEmpty() && new != fact.text) dao.change(id, new, (listOf(fact.text) + fact.earlier).distinct().joinToString("\n"), System.currentTimeMillis())
    }

    suspend fun delete(id: Long) = changing.withLock { dao.delete(id) }

    suspend fun clear() = changing.withLock {
        dao.deleteAll()
        settings.changeAgent { it.copy(memory = emptyList()) }
    }

    /** Forgets the facts with all of these words, and returns them. */
    suspend fun forget(text: String): List<String> {
        val wanted = words(text)
        if (wanted.isEmpty()) return emptyList()
        val matching = all().filter { fact -> words(fact.text).let { words -> wanted.all { it in words } } }
        matching.forEach { delete(it.id) }
        return matching.map { it.text }
    }

    /** By its text, for a tool that has just remembered it. */
    suspend fun undo(text: String) {
        all().firstOrNull { it.text == text }?.let { undo(it.id) }
    }

    /** The facts that have to do with [question], for the search in what is the user's own. */
    suspend fun find(question: String, count: Int): List<Fact> {
        val wanted = words(question)
        return ranked(question, all().filter { fact -> wordScore(wanted, words(fact.text)) > 0f }).take(count)
    }

    /** Adds what a backup has and this phone does not know yet. */
    suspend fun restore(facts: List<Fact>): Int {
        val known = all().map { it.text }.toSet()
        val new = facts.filter { it.text !in known }
        changing.withLock { new.forEach { dao.insert(Fact(text = it.text, createdAt = it.createdAt, updatedAt = it.updatedAt, previous = it.previous)) } }
        return new.size
    }

    /**
     * What the model has to know for [question], in at most [room] characters. As long as all facts fit they are the same for every
     * question, and [Known.always] is true.
     */
    suspend fun knownFor(question: String, room: Int): Known {
        val facts = all()
        if (facts.sumOf { it.text.length + 3 } <= room) return Known(facts.sortedBy { it.id }.map { it.text }, always = true)
        return Known(ranked(question, facts).within(room), always = false)
    }

    /** All facts, those that have to do with [question] first. */
    suspend fun ranked(question: String, facts: List<Fact>): List<Fact> {
        val words = words(question)
        val wanted = meaning.vector(question)
        val scores = facts.associateWith { fact ->
            val byWords = wordScore(words, words(fact.text))
            val vector = if (wanted == null) null else fact.vector?.toFloats() ?: meaning.vector(fact.text)?.also { dao.setVector(fact.id, fact.text, it.toBytes()) }
            if (wanted == null || vector == null) byWords else cosine(wanted, vector) + byWords * WORDS_WEIGHT
        }
        return facts.sortedByDescending { scores.getValue(it) } // equal ones stay in their order, the newest first
    }

    private fun List<Fact>.within(room: Int): List<String> {
        var left = room
        return takeWhile { fact -> (left >= fact.text.length + 3).also { left -= fact.text.length + 3 } }.map { it.text }
    }

    class Known(val facts: List<String>, val always: Boolean)

    companion object {
        const val MAX_FACT = 300
        private const val SIMILAR = 0.5f
        private const val WORDS_WEIGHT = 0.3f
    }
}
