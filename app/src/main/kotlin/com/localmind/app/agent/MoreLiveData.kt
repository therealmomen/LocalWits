package com.localmind.app.agent

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder

/** Names as in AgentSettings.searchWithout. */
internal const val NEWS = "NEWS"
internal const val RATES = "RATES"
internal const val SPORTS = "SPORTS"
internal const val HEALTH = "HEALTH"

private val NEWS_WORDS = Regex("(?i)\\b(news|headlines?|breaking)\\b|أخبار|اخبار|عاجل")
private val NEWS_FILLER = Regex("(?i)\\b(news|headlines?|breaking|latest|today|todays|world|the|in|about|on|of|what|is|are|any)\\b|أخبار|اخبار|عاجل|آخر|اخر|اليوم|في|عن|العالم")
private val SPORT_WORDS = Regex("(?i)\\b(match|matches|score|result|results|fixture|game|play(ed)?|won|fc)\\b|مباراة|نتيجة")
private val SPORT_FILLER = Regex("(?i)\\b(match|matches|score|results?|fixture|game|play(ed)?|won|did|last|next|latest|the|of|when|is|what|who|today|vs|fc)\\b|مباراة|نتيجة|آخر|اخر|[?؟]")
private val HEALTH_WORDS = Regex("(?i)\\b(symptoms?|treatments?|disease|health|medicine|diabetes|migraine|fever|flu|allergy|asthma|infection|vaccine)\\b|أعراض|علاج|مرض")
private val CURRENCIES = mapOf(
    "dollar" to "USD", "dollars" to "USD", "euro" to "EUR", "euros" to "EUR", "pound" to "GBP", "pounds" to "GBP", "egp" to "EGP", "riyal" to "SAR",
    "dirham" to "AED", "dinar" to "KWD", "yen" to "JPY", "yuan" to "CNY", "rupee" to "INR", "lira" to "TRY", "franc" to "CHF",
    "دولار" to "USD", "يورو" to "EUR", "جنيه" to "EGP", "ريال" to "SAR", "درهم" to "AED", "دينار" to "KWD",
)
private val CODES = setOf("USD", "EUR", "GBP", "EGP", "SAR", "AED", "KWD", "QAR", "JOD", "JPY", "CNY", "INR", "TRY", "CHF", "CAD", "AUD")

/** The two currencies of the question, the first one first; with only one, against the US dollar. */
internal fun currenciesIn(query: String): Pair<String, String>? {
    val words = query.split(Regex("[^\\p{L}]+"))
    val named = words.mapNotNull { word -> word.uppercase().takeIf { it in CODES } ?: CURRENCIES[word.lowercase().removePrefix("ال")] }.distinct()
    val asksRate = words.any { it.lowercase() in setOf("rate", "exchange", "convert", "price", "worth", "to", "in", "سعر", "صرف") }
    return when {
        named.size >= 2 -> named[0] to named[1]
        named.size == 1 && asksRate -> named[0] to if (named[0] == "USD") "EGP" else "USD"
        else -> null
    }
}

private fun tag(xml: String, name: String) = Regex("<$name[^>]*>(?:<!\\[CDATA\\[)?(.*?)(?:]]>)?</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim().orEmpty()

/** Headlines of a feed that are about [topic], or the newest ones when it is empty. */
internal fun headlines(feed: String, topic: List<String>): List<WebHit> = feed.split("<item>").drop(1)
    .map { WebHit(tag(it, "title"), tag(it, "link"), "${tag(it, "description")} (${tag(it, "pubDate").take(16)})") }
    .filter { hit -> topic.isEmpty() || topic.any { "${hit.title} ${hit.text}".contains(it, ignoreCase = true) } }
    .take(3)

internal fun healthTopics(xml: String): List<WebHit> = Regex("<document [^>]*url=\"([^\"]+)\"[^>]*>(.*?)</document>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { found ->
    fun content(name: String) = plainText(plainText(Regex("<content name=\"$name\">(.*?)</content>", RegexOption.DOT_MATCHES_ALL).find(found.groupValues[2])?.groupValues?.get(1).orEmpty()))
    WebHit(content("title"), found.groupValues[1], content("FullSummary").take(600) + " (MedlinePlus)")
}.take(2).toList()

/** BBC News feeds, ExchangeRate-API, TheSportsDB and MedlinePlus. [text] reads an address, [json] as JSON. */
internal suspend fun moreHits(query: String, without: Set<String>, text: suspend (String) -> String, json: suspend (String) -> JsonElement): List<WebHit> = buildList {
    fun JsonElement?.value() = (this as? JsonPrimitive)?.contentOrNull
    if (NEWS !in without && NEWS_WORDS.containsMatchIn(query)) {
        val arabic = query.any { it in '\u0600'..'\u06FF' }
        val topic = query.replace(NEWS_FILLER, " ").split(Regex("[^\\p{L}]+")).filter { it.length > 2 }
        addAll(headlines(text("https://feeds.bbci.co.uk/" + if (arabic) "arabic/rss.xml" else "news/world/rss.xml"), topic))
    }
    currenciesIn(query)?.takeIf { RATES !in without }?.let { (from, to) ->
        val answer = json("https://open.er-api.com/v6/latest/$from")
        val rate = answer["rates"][to].value() ?: return@let
        add(WebHit("$from to $to", "https://www.exchangerate-api.com", "1 $from = $rate $to, updated ${answer["time_last_update_utc"].value()?.take(16)}. Rates by Exchange Rate API."))
    }
    if (SPORTS !in without && SPORT_WORDS.containsMatchIn(query)) {
        val team = query.replace(SPORT_FILLER, " ").replace(Regex("\\s+"), " ").trim()
        if (team.isNotEmpty()) {
            val found = json("https://www.thesportsdb.com/api/v1/json/123/searchteams.php?t=${URLEncoder.encode(team, "UTF-8")}")["teams"].objects().firstOrNull()
            if (found != null) {
                val games = json("https://www.thesportsdb.com/api/v1/json/123/eventslast.php?id=${found.string("idTeam")}")["results"].objects()
                for (game in games.take(3)) add(
                    WebHit(game.string("strEvent"), "https://www.thesportsdb.com/", "${game.string("dateEvent")}, ${game.string("strLeague")}: " +
                        "${game.string("strHomeTeam")} ${game.string("intHomeScore")} - ${game.string("intAwayScore")} ${game.string("strAwayTeam")}."),
                )
            }
        }
    }
    if (HEALTH !in without && HEALTH_WORDS.containsMatchIn(query)) {
        val words = mainWords(query).replace(Regex("(?i)\\b(symptoms?|treatments?|disease|health|medicine)\\b|أعراض|علاج|مرض"), "").trim().ifEmpty { query }
        addAll(healthTopics(text("https://wsearch.nlm.nih.gov/ws/query?db=healthTopics&retmax=2&term=${URLEncoder.encode(words, "UTF-8")}")))
    }
}
