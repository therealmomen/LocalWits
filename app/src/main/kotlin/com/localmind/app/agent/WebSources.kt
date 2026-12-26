package com.localmind.app.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.ln

/** One result of a web search. */
internal data class WebHit(val title: String, val url: String, val text: String)

/**
 * Searches that offer an interface to programs and allow its use without a key. Result pages that are made for people, such
 * as those of Google or Bing, are not read, because their terms forbid that. The terms were read on 24 December 2026:
 *
 * - Mwmbl: 1,000 requests a month and 1 a second for each internet address, results under CC BY-NC-SA 4.0,
 *   https://developer.mwmbl.org/terms/
 * - Wikipedia: one request after the other, with a User-Agent that names the program, https://www.mediawiki.org/wiki/API:Etiquette
 * - GitHub: public data without signing in, 10 searches a minute, https://docs.github.com/en/rest/search/search
 */
internal enum class WebSource(
    val title: String,
    val weight: Double,
    /** The least part of the words of the question that a result has to contain. */
    val leastWords: Double,
    /** Between two requests. */
    val pauseMillis: Long,
    /** Asked only about such questions, to save internet; null for all. */
    val topic: Regex? = null,
) {
    MWMBL("Mwmbl", 1.0, 0.5, 1_100) {
        override fun address(query: String, language: String) = "https://api.mwmbl.org/api/v2/search/?q=${encoded(query)}"

        override fun read(answer: JsonElement, language: String) = answer["results"].objects().map { WebHit(it.string("title"), it.string("url"), it.string("content")) }
    },
    WIKIPEDIA("Wikipedia", 1.0, 0.5, 0) {
        override fun address(query: String, language: String) = "https://$language.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=${encoded(mainWords(query))}&gsrlimit=5" +
            "&prop=extracts&exintro=1&explaintext=1&exchars=600&exlimit=5&format=json"

        /** The beginnings of the articles, which answer more than the places where the words were found. */
        override fun read(answer: JsonElement, language: String) = (answer["query"]["pages"] as? JsonObject)?.values.orEmpty().filterIsInstance<JsonObject>()
            .sortedBy { it.string("index").toIntOrNull() ?: Int.MAX_VALUE }
            .map { WebHit(it.string("title"), "https://$language.wikipedia.org/wiki/${encoded(it.string("title").replace(' ', '_'))}", it.string("extract")) }
    },
    GITHUB("GitHub", 0.4, 0.75, 6_000) {
        override fun address(query: String, language: String) = "https://api.github.com/search/repositories?q=${encoded(query)}&per_page=3"

        override fun read(answer: JsonElement, language: String) = answer["items"].objects().map { WebHit(it.string("full_name"), it.string("html_url"), it.string("description")) }
    },
    HACKER_NEWS("Hacker News", 0.7, 0.6, 1_000, Regex("(?i)\\b(tech|news|latest|new|release[ds]?|launch\\w*|announc\\w*|ai|app|software|android|apple|google|linux|startup)\\b")) {
        override fun address(query: String, language: String) =
            "https://hn.algolia.com/api/v1/search?query=${encoded(mainWords(query))}&tags=story&numericFilters=created_at_i%3E${System.currentTimeMillis() / 1000 - 31_536_000}&hitsPerPage=5&attributesToHighlight=&attributesToRetrieve=title,url,created_at,points,objectID"

        override fun read(answer: JsonElement, language: String) = answer["hits"].objects().map {
            val url = it.string("url").ifEmpty { "https://news.ycombinator.com/item?id=${it.string("objectID")}" }
            WebHit(it.string("title"), url, "${it.string("title")}. Posted ${it.string("created_at").take(10)}.")
        }
    },
    STACK_OVERFLOW("Stack Overflow", 0.6, 0.6, 2_000, Regex("(?i)\\b(error|exception|code|kotlin|java|python|javascript|gradle|sql|git|bash|function|compile\\w*|crash\\w*)\\b")) {
        override fun address(query: String, language: String) =
            "https://api.stackexchange.com/2.3/search/excerpts?order=desc&sort=relevance&q=${encoded(mainWords(query))}&site=stackoverflow&pagesize=3"

        override fun read(answer: JsonElement, language: String) = answer["items"].objects().map {
            WebHit(it.string("title"), "https://stackoverflow.com/q/${it.string("question_id")}", it.string("excerpt").ifEmpty { it.string("body") })
        }
    },
    BOOKS("Open Library", 0.6, 0.5, 1_000, Regex("(?i)\\b(books?|novels?|author|wrote|isbn)\\b|كتاب|رواية|مؤلف")) {
        override fun address(query: String, language: String) =
            "https://openlibrary.org/search.json?q=${encoded(mainWords(query).replace(Regex("(?i)\\b(books?|novels?|author|wrote)\\b"), "").trim())}&limit=3&fields=key,title,author_name,first_publish_year"

        override fun read(answer: JsonElement, language: String) = answer["docs"].objects().map {
            val authors = (it["author_name"] as? JsonArray).orEmpty().joinToString { name -> (name as? JsonPrimitive)?.contentOrNull.orEmpty() }
            WebHit(it.string("title"), "https://openlibrary.org${it.string("key")}", "${it.string("title")}, a book by $authors, first published ${it.string("first_publish_year")}.")
        }
    },
    CROSSREF("Crossref", 0.5, 0.6, 1_000, Regex("(?i)\\b(study|studies|research|paper|journal|scien\\w*)\\b|دراسة|بحث علمي")) {
        override fun address(query: String, language: String) = "https://api.crossref.org/works?query=${encoded(mainWords(query))}&rows=3&select=title,URL,abstract"

        override fun read(answer: JsonElement, language: String) = answer["message"]["items"].objects().map {
            WebHit(((it["title"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull.orEmpty(), it.string("URL"), it.string("abstract"))
        }
    },
    PREPRINTS("Europe PMC preprints", 0.5, 0.5, 1_000, Regex("(?i)\\b(preprints?|biorxiv|medrxiv|arxiv|study|studies|research)\\b|دراسة")) {
        override fun address(query: String, language: String) = "https://www.ebi.ac.uk/europepmc/webservices/rest/search?format=json&pageSize=3&resultType=lite&query=" +
            encoded(mainWords(query).replace(Regex("(?i)\\b(preprints?|biorxiv|medrxiv|arxiv|study|studies|research)\\b"), "").trim() + " AND SRC:PPR")

        override fun read(answer: JsonElement, language: String) = answer["resultList"]["result"].objects().map {
            WebHit(it.string("title"), "https://europepmc.org/article/PPR/${it.string("id")}", "${it.string("title")} ${it.string("authorString").take(120)}. Preprint, not peer reviewed, ${it.string("firstPublicationDate")}.")
        }
    },
    QUESTIONS("Stack Exchange", 0.6, 0.5, 2_000, Regex("(?i)\\b(cook\\w*|recipe|bake|boil|fry|repair|fix|drill|paint\\w*|garden\\w*|plants?|travel|visa|flight|physics|math\\w*|pet|dog|cat|bike|car)\\b|طبخ|وصفة|سفر|تأشيرة")) {
        override fun address(query: String, language: String): String {
            val words = query.lowercase()
            val site = SITES.entries.firstOrNull { (pattern, _) -> pattern.containsMatchIn(words) }?.value ?: "cooking"
            return "https://api.stackexchange.com/2.3/search/excerpts?order=desc&sort=relevance&q=${encoded(mainWords(query))}&site=$site&pagesize=3"
        }

        override fun read(answer: JsonElement, language: String) = answer["items"].objects().map {
            WebHit(it.string("title"), "https://stackexchange.com/search?q=${encoded(it.string("title"))}", it.string("excerpt").ifEmpty { it.string("body") })
        }
    },
    PLACES("OpenStreetMap", 1.0, 0.0, 1_100, Regex("(?i)\\b(where is|near|nearest|address of|restaurants?|cafes?|pharmacy|pharmacies|hospital|hotel|museum|station|airport|bank)\\b|أين|مطعم|صيدلية|مستشفى|فندق")) {
        override fun address(query: String, language: String) = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=4&q=" +
            encoded(query.replace(Regex("(?i)\\b(where is|where|is|the|nearest|near|address of|find|a|an)\\b|أين|[?؟]"), " ").replace(Regex("\\s+"), " ").trim())

        override fun read(answer: JsonElement, language: String) = answer.objects().map {
            val name = it.string("name").ifEmpty { it.string("type") }
            WebHit(name, "https://www.openstreetmap.org/${it.string("osm_type")}/${it.string("osm_id")}", "$name (${it.string("type")}): ${it.string("display_name")}. © OpenStreetMap contributors.")
        }
    },
    DICTIONARY("Wiktionary", 1.0, 0.0, 0, Regex("(?i)\\b(define|definition|meaning of|what does .+ mean)\\b|معنى")) {
        override fun address(query: String, language: String) = "https://en.wiktionary.org/api/rest_v1/page/definition/${encoded(definedWord(query))}"

        override fun read(answer: JsonElement, language: String) = (answer as? JsonObject)?.values.orEmpty().flatMap { it.objects() }.take(3).map {
            val meanings = it["definitions"].objects().map { meaning -> plainText(meaning.string("definition")) }.filter { text -> text.isNotBlank() }.take(3)
            WebHit("${it.string("language")}, ${it.string("partOfSpeech")}", "https://en.wiktionary.org/", meanings.joinToString(" "))
        }
    };

    /** It has something about most things. */
    val isGeneral get() = this == MWMBL || this == WIKIPEDIA

    abstract fun address(query: String, language: String): String
    abstract fun read(answer: JsonElement, language: String): List<WebHit>
}

private val SITES = linkedMapOf(
    Regex("\\b(travel|visa|flight)\\b|سفر|تأشيرة") to "travel", Regex("\\b(repair|fix|drill|paint\\w*)\\b") to "diy", Regex("\\b(garden\\w*|plants?)\\b") to "gardening",
    Regex("\\bphysics\\b") to "physics", Regex("\\bmath") to "math", Regex("\\b(pet|dog|cat)\\b") to "pets", Regex("\\bbike\\b") to "bicycles", Regex("\\bcar\\b") to "mechanics",
)

/** The word that is asked about. */
internal fun definedWord(query: String) = query.lowercase().replace(Regex("\\b(what|does|do|is|the|a|an|define|definition|meaning|mean|of|word)\\b|معنى|كلمة|ما|[?؟\"']"), " ").trim().replace(Regex("\\s+"), "_")

private fun encoded(text: String) = URLEncoder.encode(text, "UTF-8")
internal operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
internal fun JsonElement?.objects(): List<JsonObject> = (this as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
private fun JsonElement?.text(): String = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.string(key: String): String = this[key].text()

/** Which Wikipedia to ask: the letters tell more than the phone, which may well be set to another language. */
internal fun wikipediaLanguage(query: String, phone: Locale): String {
    val scripts = query.filter(Char::isLetter).map { Character.UnicodeScript.of(it.code) }
    val main = scripts.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: return "en"
    val own = phone.language.takeIf { it.matches(Regex("[a-z]{2,3}")) } ?: "en"
    return when (main) {
        Character.UnicodeScript.LATIN -> if (own in LATIN_LANGUAGES) own else "en"
        Character.UnicodeScript.ARABIC -> if (own in setOf("fa", "ur")) own else "ar"
        Character.UnicodeScript.CYRILLIC -> if (own in setOf("uk", "bg", "sr")) own else "ru"
        Character.UnicodeScript.GREEK -> "el"
        Character.UnicodeScript.HEBREW -> "he"
        Character.UnicodeScript.DEVANAGARI -> "hi"
        Character.UnicodeScript.THAI -> "th"
        Character.UnicodeScript.HANGUL -> "ko"
        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> "ja"
        Character.UnicodeScript.HAN -> if (scripts.any { it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA }) "ja" else "zh"
        else -> "en"
    }
}

private val LATIN_LANGUAGES = setOf("en", "de", "fr", "es", "it", "pt", "nl", "sv", "pl", "tr", "id", "vi", "cs", "ro", "hu", "da", "fi", "nb", "no", "ca")

/** The same page under slightly different addresses. */
internal fun sameAddress(url: String): String = try {
    val uri = URI(url)
    val query = uri.rawQuery?.split('&')?.filterNot { it.startsWith("utm_") }?.joinToString("&").orEmpty()
    uri.host.orEmpty().lowercase().removePrefix("www.") + uri.path.orEmpty().trimEnd('/') + if (query.isEmpty()) "" else "?$query"
} catch (_: URISyntaxException) {
    url
}

/** One list out of those of several sources. What contains more words of the question, above all in its title, stands higher or was found more than once comes first. */
internal fun merged(query: String, found: Map<WebSource, List<WebHit>>, count: Int): List<WebHit> {
    val words = wordsOf(query)
    val scores = linkedMapOf<String, Double>()
    val hits = hashMapOf<String, WebHit>()
    for ((source, list) in found) {
        list.filter { it.url.startsWith("http") }.distinctBy { sameAddress(it.url) }.forEachIndexed { place, hit ->
            val name = wordsOf(hit.name()).toSet()
            val all = partOf(words, name + wordsOf(hit.text))
            if (all < source.leastWords) return@forEachIndexed
            val named = partOf(words, name)
            val key = sameAddress(hit.url)
            scores[key] = (scores[key] ?: 0.0) + (all * all + named * named) / 2 * source.weight / (10 + place)
            hits[key] = listOfNotNull(hits[key], hit).maxBy { it.text.length }
        }
    }
    return scores.entries.sortedByDescending { it.value }.take(count).map { hits.getValue(it.key) }
}

/** Whether the title or the address has every word of the question, so that the page is worth its internet. */
internal fun WebHit.isAbout(query: String): Boolean {
    val words = wordsOf(query)
    return words.isNotEmpty() && wordsOf(name()).toSet().containsAll(words)
}

private fun WebHit.name() = "$title " + try {
    URLDecoder.decode(url, "UTF-8")
} catch (_: IllegalArgumentException) {
    url
}

private fun partOf(words: List<String>, text: Set<String>) = if (words.isEmpty()) 1.0 else words.count { word -> text.any { it.fits(word) } }.toDouble() / words.size

/** Also "screen" in "touchscreen". */
private fun String.fits(word: String) = this == word || word.length > 3 && !word[0].isDigit() && word in this

/** The part of a page that has most to do with the question: neighbouring lines with many of its words, the rare ones above all. */
internal fun passage(query: String, page: String, most: Int): String {
    val words = wordsOf(query)
    val parts = page.lines().filter { it.isNotBlank() }.flatMap(::sentences).take(MOST_PARTS)
    // How often each word of the question stands in each part.
    val counts = parts.map { part -> splitWords(part).map(::plain).let { found -> words.map { word -> found.count { it.fits(word) } } } }
    val worth = words.indices.map { word -> ln(1 + parts.size / (1.0 + counts.count { it[word] > 0 })) }
    var best = 0.0
    var chosen = IntRange.EMPTY
    for (start in parts.indices) {
        var size = 0
        var end = start
        val seen = IntArray(words.size)
        while (end < parts.size && size + parts[end].length <= most) {
            counts[end].forEachIndexed { word, count -> seen[word] += count }
            size += parts[end].length + 1
            end++
        }
        val score = seen.indices.sumOf { worth[it] * seen[it] / (seen[it] + 1.0) } * minOf(1.0, size / 300.0)
        if (score > best * 1.02) {
            best = score
            chosen = start until end
        }
    }
    return if (chosen.isEmpty()) "" else parts.slice(chosen).joinToString("\n")
}

private const val MOST_PARTS = 2_000

/** Long paragraphs in pieces, at the ends of sentences where possible. */
private fun sentences(line: String): List<String> = buildList {
    var rest = line.trim()
    while (rest.length > 400) {
        val end = rest.lastIndexOf(". ", 400).takeIf { it > 150 }?.plus(1) ?: 400
        add(rest.take(end).trim())
        rest = rest.drop(end).trim()
    }
    if (rest.isNotEmpty()) add(rest)
}

/** The question without "how", "the" and the like, for searches that want all words to occur. */
internal fun mainWords(query: String) = splitWords(query).filter { it !in SMALL_WORDS }.joinToString(" ").ifEmpty { query }

/** The words that say what it is about. */
private fun wordsOf(text: String): List<String> =
    splitWords(text).filter { (it.length > 1 || it[0].isDigit()) && it !in SMALL_WORDS }.map(::plain).distinct()

private fun splitWords(text: String) = text.lowercase().split(NO_WORD).filter { it.isNotEmpty() }

private val NO_WORD = Regex("[^\\p{L}\\p{M}\\p{N}]+")
private val ENDING = Regex("(?<=...)(ing|ed|es|e|s)$")
private val ARABIC_MARKS = Regex("[\u064B-\u0652\u0640]")

/** "hole" and "holes", "boiled" and "boiling" as one word, and Arabic letters that people write in several ways as one letter. */
private fun plain(word: String): String = when {
    word[0] in '\u0600'..'\u06FF' -> word.replace(ARABIC_MARKS, "").replace(Regex("[أإآ]"), "ا").replace('ة', 'ه').replace('ى', 'ي').ifEmpty { word }
    else -> word.replace(ENDING, "")
}

private val SMALL_WORDS = ("a an and are as at be by can did do does for from has have how i in is it its me my of on or that the there this to was were what when where which who why will with you your " +
    "في من على إلى الى عن هل ما هو هي متى أين اين كيف كم").split(' ').toSet()

/** What You.com answers to a call of its tool, or null when it has had enough questions for now. */
internal fun youHits(answer: JsonElement, query: String, most: Int): List<WebHit>? {
    val result = answer["result"]
    if ((result as? JsonObject)?.string("isError") == "true") return null
    val text = result["content"].objects().firstOrNull()?.string("text") ?: return null
    val results = Json.parseToJsonElement(text)["results"]
    return listOf("web", "news").flatMap { results[it].objects() }.map { hit ->
        val parts = (hit["snippets"] as? JsonArray).orEmpty().map { it.text() }.ifEmpty { listOf(hit.string("description")) }
        WebHit(hit.string("title"), hit.string("url"), passage(query, parts.joinToString("\n"), most).ifEmpty { parts.first() })
    }
}

/** The results in the answer of an MCP server: JSON with a list of results, or lines such as "Title:", "URL:" and "Content:". */
internal fun hitsIn(answer: String): List<WebHit> {
    val json = answer.trim().takeIf { it.startsWith("{") }?.let(::readObject)
    val listed = listOf("results", "web", "data").firstNotNullOfOrNull { key -> (json?.get(key) as? JsonArray)?.takeIf { it.isNotEmpty() } }
    if (listed != null) {
        return listed.filterIsInstance<JsonObject>().map { hit ->
            fun first(vararg names: String) = names.firstNotNullOfOrNull { name -> hit.text(name).ifBlank { null } }.orEmpty()
            WebHit(first("title", "name"), first("url", "link"), first("content", "snippet", "description", "text", "summary"))
        }.filter { it.text.isNotBlank() || it.title.isNotBlank() }
    }
    val blocks = answer.split(Regex("(?m)^(?=Title: )")).filter { it.startsWith("Title: ") }
    if (blocks.isEmpty()) return if (json != null || answer.isBlank()) emptyList() else listOf(WebHit("", "", answer))
    return blocks.map { block ->
        fun line(name: String) = Regex("(?m)^$name: (.*)$").find(block)?.groupValues?.get(1)?.trim().orEmpty()
        WebHit(line("Title"), line("URL"), block.substringAfter("\nContent: ", block.substringAfter("\nText: ", "")).trim())
    }
}
