package com.localmind.data.search

import java.text.Normalizer
import kotlin.math.abs

/** The words of an index that are spelled like [word], the nearest first: with a letter wrong, missing, too many or swapped, or as part of a longer word. */
internal fun similarWords(word: String, all: Collection<String>, count: Int): List<String> {
    val wanted = plain(word)
    if (wanted.length < 4) return emptyList() // too many words are like it
    val most = if (wanted.length < 7) 1 else 2
    return all.mapNotNull { term ->
        val steps = when {
            term == wanted -> 0
            wanted in term -> 1
            abs(term.length - wanted.length) > most -> return@mapNotNull null
            else -> distance(wanted, term, most)
        }
        if (steps <= most) term to steps else null
    }.sortedWith(compareBy({ it.second }, { abs(it.first.length - wanted.length) })).take(count).map { it.first }
}

/** Without accents, as in the index. */
private fun plain(word: String) = Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }

/** How many letters have to change; anything above [most] means "too many". */
internal fun distance(a: String, b: String, most: Int): Int {
    var older = IntArray(b.length + 1)
    var before = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val row = IntArray(b.length + 1)
        row[0] = i
        for (j in 1..b.length) {
            val same = a[i - 1] == b[j - 1]
            row[j] = minOf(row[j - 1] + 1, before[j] + 1, before[j - 1] + if (same) 0 else 1)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) row[j] = minOf(row[j], older[j - 2] + 1)
        }
        if (row.min() > most) return most + 1
        older = before
        before = row
    }
    return before[b.length]
}
