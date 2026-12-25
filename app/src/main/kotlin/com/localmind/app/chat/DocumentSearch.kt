package com.localmind.app.chat

import com.localmind.data.search.wordsOf
import kotlin.math.ln

/** What tells where in a document something is: "[Page 3]" of [readDocument], or a heading. */
internal val PLACE = Regex("(?m)^(?:\\[((?:Page|Sheet|Slide) [^\\]\\n]+)]|#{1,6} +(.{1,120}))$")

/**
 * Finds the parts of a long document that fit a question, by its words (BM25). It needs no model and no index, but does
 * not know that two different words can mean the same.
 */
internal class DocumentSearch(text: String) {
    /** [place] is for example "Page 3" or a heading; empty when the document has none. */
    class Part(val index: Int, val text: String, val place: String) {
        /** With its place, unless it begins with that anyway. */
        val placed: String get() = if (place.isEmpty() || text.trimStart().let { it.startsWith("[$place]") || it.startsWith("#") }) text else "($place) $text"
    }

    val parts: List<Part> = buildList {
        var place = ""
        split(text).forEachIndexed { index, part ->
            val marks = PLACE.findAll(part).toList()
            // A mark near the beginning is where most of the part is.
            val own = marks.lastOrNull { it.range.first < part.length / 2 }?.let(::nameOf) ?: place
            add(Part(index, part, own))
            marks.lastOrNull()?.let { place = nameOf(it) }
        }
    }

    private fun nameOf(mark: MatchResult) = mark.groupValues[1].ifEmpty { mark.groupValues[2] }.trim()

    /** The best parts first; those without any word of the question are left out. */
    fun find(question: String): List<Part> {
        val wanted = wordsOf(question).distinct()
        if (wanted.isEmpty()) return emptyList()
        // Only these words are counted. All words of a large document would take hundreds of megabytes.
        val lengths = IntArray(parts.size)
        val counts = Array(parts.size) { index ->
            val words = wordsOf(parts[index].text)
            lengths[index] = words.size
            IntArray(wanted.size).also { counts -> for (word in words) wanted.indexOf(word).let { if (it >= 0) counts[it]++ } }
        }
        val average = lengths.average().coerceAtLeast(1.0)
        val weights = wanted.indices.map { word ->
            val having = counts.count { it[word] > 0 }
            ln(1 + (parts.size - having + 0.5) / (having + 0.5))
        }
        return parts.map { part ->
            part to wanted.indices.sumOf { word ->
                val count = counts[part.index][word]
                weights[word] * count * 2.2 / (count + 1.2 * (0.25 + 0.75 * lengths[part.index] / average))
            }
        }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    }

    /** As much as fits: the beginning, which tells what the document is, and the best parts, in the order of the document. */
    fun excerpt(question: String, maxChars: Int): String {
        val chosen = sortedSetOf<Int>()
        var used = 0
        for (part in parts.take(1) + find(question) + parts) {
            if (part.index in chosen) continue
            if (used + part.text.length > maxChars && chosen.isNotEmpty()) break
            chosen += part.index
            used += part.text.length
        }
        return buildString {
            var before = -1
            for (index in chosen) {
                if (index != before + 1) append("\n[…]\n")
                append(if (index != before + 1) parts[index].placed else parts[index].text)
                before = index
            }
            if (before != parts.lastIndex) append("\n[…]")
        }
    }

    private companion object {
        const val PART_CHARS = 900

        /** Cuts at paragraphs or sentences where possible. Nothing is lost. */
        fun split(text: String): List<String> {
            val result = mutableListOf<String>()
            var start = 0
            while (start < text.length) {
                var end = minOf(start + PART_CHARS, text.length)
                if (end < text.length) {
                    val least = start + PART_CHARS / 2
                    end = listOf("\n\n", "\n", ". ", " ").firstNotNullOfOrNull { mark ->
                        text.lastIndexOf(mark, end - mark.length).takeIf { it >= least }?.plus(mark.length)
                    } ?: end
                }
                result += text.substring(start, end)
                start = end
            }
            return result
        }
    }
}
