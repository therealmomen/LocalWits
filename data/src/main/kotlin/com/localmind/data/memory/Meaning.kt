package com.localmind.data.memory

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

// What two facts have to do with each other, judged by their words. This is fast, needs no model and gives the same answer each time.

/** What there can be only one of. A new fact of the same kind about the same subject takes the place of the old one. */
private val SINGLE = listOf(
    "name" to "names? (?:is|are)|is called|is named|call me|اسم(?:ي|ه|ها|)",
    "home" to "lives? (?:in|at|near)|living in|(?:has |have )?moved to|address is|home is in|يسكن|أسكن|اسكن|يعيش|أعيش|اعيش|تعيش|انتقل(?:ت|) إلى|عنوان(?:ي|ه|ها|)",
    "job" to "works? (?:as|at|for|in)|job is|profession is|is employed|now works|يعمل|تعمل|أعمل|اعمل|وظيفت(?:ي|ه|ها)",
    "birthday" to "birthday (?:is|on)|was born (?:on|in)|born on|عيد ميلاد(?:ي|ه|ها|)|مواليد",
    "age" to "is \\d+ years old|is \\d+$|age is|عمر(?:ي|ه|ها|)",
    "number" to "phone number is|number is|e-?mail (?:address )?is|رقم(?:ي|ه|ها|)",
    "language" to "(?:wants?|prefers?) (?:answers|replies|answers? in|replies in)",
).map { (kind, words) -> kind to Regex("(?:$words)(?=\\s|$|[:,.])", RegexOption.IGNORE_CASE) }

private val FAVORITE = Regex("(?:favou?rite|preferred) ([\\p{L}]+)", RegexOption.IGNORE_CASE)
private val NEGATION = Regex("\\b(?:not|no longer|never|isn't|isn’t|doesn't|doesn’t|don't|don’t|stopped|quit|anymore|any more)\\b|(?:^|\\s)(?:لا|لم|ليس|لست|توقف(?:ت|))(?=\\s)", RegexOption.IGNORE_CASE)

private val FILLERS = ("the a an user user's users is are was i i'm am me my mine he she they his her their him them it its of to in on at for and or that this has have had do does did " +
    "not no longer never isn't doesn't don't isn’t doesn’t don’t stopped quit anymore any more now currently really very also name's " +
    "المستخدم أنا انا هو هي في من على إلى الى أن ان لا لم ليس لست الآن جدا").split(' ').toSet()

/** The words that carry a meaning, without endings, so that "likes" and "like" are one. */
internal fun words(text: String): Set<String> =
    Regex("[\\p{L}\\p{N}']+").findAll(text.lowercase().replace('’', '\'')).map { it.value.removeSuffix("'s") }.filter { it !in FILLERS && it.isNotEmpty() }.map(::stem).toSet()

private fun stem(word: String): String {
    val plain = word.replace(Regex("[أإآ]"), "ا").replace('ة', 'ه').replace('ى', 'ي').replace(Regex("[\\u064B-\\u0652]"), "")
    if (plain.any { it in '\u0600'..'\u06FF' }) return plain.removePrefix("ال").ifEmpty { plain }
    return if (plain.length > 4) plain.replace(Regex("(?:ies|es|ed|ing|s|e|y)$"), "") else if (plain.length == 4) plain.removeSuffix("s") else plain
}

/** The kind of a fact and whom it is about, or null when there can be many like it. */
internal fun slot(text: String): Pair<String, Set<String>>? {
    FAVORITE.find(text)?.let { return "favorite ${stem(it.groupValues[1].lowercase())}" to words(text.take(it.range.first)) }
    val (kind, match) = SINGLE.firstNotNullOfOrNull { (kind, regex) -> regex.find(text)?.let { kind to it } } ?: return null
    // "The email address is" and "the phone number is" are two things.
    val what = if (kind == "number") words(match.value) else emptySet()
    return kind to words(text.take(match.range.first)) + what
}

/** Whether [new] makes [old] outdated: the same said again, its opposite, or another value where there can be only one. */
fun replaces(new: String, old: String): Boolean {
    val (now, before) = words(new) to words(old)
    if (now.isEmpty() || before.isEmpty()) return false
    if (now == before) return true
    if (NEGATION.containsMatchIn(new) != NEGATION.containsMatchIn(old)) {
        val (more, less) = if (now.size >= before.size) now to before else before to now
        if (more.containsAll(less)) return true
    }
    val slot = slot(new) ?: return false
    return slot == slot(old)
}

/** From 0 to 1: how much of [question] is about [fact]. Words with the same beginning count half. */
internal fun wordScore(question: Set<String>, fact: Set<String>): Float {
    if (question.isEmpty() || fact.isEmpty()) return 0f
    val hits = fact.sumOf { word -> if (word in question) 1.0 else if (word.length >= 4 && question.any { it.length >= 4 && (it.startsWith(word) || word.startsWith(it)) }) 0.5 else 0.0 }
    return (hits / fact.size).toFloat()
}

internal fun cosine(a: FloatArray, b: FloatArray): Float {
    if (a.size != b.size) return 0f
    var (dot, aa, bb) = Triple(0f, 0f, 0f)
    for (i in a.indices) {
        dot += a[i] * b[i]
        aa += a[i] * a[i]
        bb += b[i] * b[i]
    }
    return if (aa == 0f || bb == 0f) 0f else dot / sqrt(aa * bb)
}

internal fun FloatArray.toBytes(): ByteArray = ByteBuffer.allocate(size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asFloatBuffer().put(this) }.array()
internal fun ByteArray.toFloats(): FloatArray = FloatArray(size / 4).also { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
