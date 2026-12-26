package com.localmind.app.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder
import java.time.LocalDateTime

/** What changes by the hour, asked where it is measured. Names as in AgentSettings.searchWithout. */
internal const val WEATHER = "WEATHER"
internal const val PRICES = "PRICES"

private val WEATHER_WORDS = Regex("(?i)\\b(weather|temperature|forecast)\\b|الطقس")
private val AROUND = Regex("(?i)\\b(weather|temperature|forecast|today|tonight|tomorrow|now|current|currently|right|what|whats|is|the|in|at|for|of|like|how)\\b|الطقس|في|اليوم|[^\\p{L} -]")
private val COINS = mapOf("bitcoin" to "bitcoin", "btc" to "bitcoin", "ethereum" to "ethereum", "eth" to "ethereum", "solana" to "solana", "dogecoin" to "dogecoin", "بيتكوين" to "bitcoin")

internal fun weatherPlace(query: String): String? =
    if (!WEATHER_WORDS.containsMatchIn(query)) null else query.replace(AROUND, " ").trim().replace(Regex("\\s+"), " ").ifEmpty { null }

internal fun coinIn(query: String): String? {
    val words = query.lowercase().split(Regex("[^\\p{L}]+"))
    if (words.none { it in setOf("price", "worth", "value", "rate", "سعر") }) return null
    return words.firstNotNullOfOrNull { COINS[it] }
}

/** Open-Meteo (CC BY 4.0, free for apps that earn nothing) and CoinGecko. [get] reads an address. */
internal suspend fun liveHits(query: String, without: Set<String>, get: suspend (String) -> JsonElement): List<WebHit> = buildList {
    weatherPlace(query)?.takeIf { WEATHER !in without }?.let { wanted ->
        val place = get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=${URLEncoder.encode(wanted, "UTF-8")}")["results"].objects().firstOrNull() ?: return@let
        val answer = get(
            "https://api.open-meteo.com/v1/forecast?latitude=${place.string("latitude")}&longitude=${place.string("longitude")}" +
                "&current=temperature_2m,wind_speed_10m,precipitation&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=2&timezone=auto",
        )
        val now = answer["current"] as? JsonObject ?: return@let
        fun day(name: String, index: Int) = ((answer["daily"][name] as? JsonArray)?.getOrNull(index) as? JsonPrimitive)?.contentOrNull
        val days = listOf("Today" to 0, "Tomorrow" to 1).joinToString(" ") { (label, i) ->
            "$label: ${day("temperature_2m_min", i)} to ${day("temperature_2m_max", i)} °C, rain chance ${day("precipitation_probability_max", i)}%."
        }
        add(WebHit("Weather in ${place.string("name")}, ${place.string("country")}", "https://open-meteo.com/", "Now (${now.string("time")}): ${now.string("temperature_2m")} °C, wind ${now.string("wind_speed_10m")} km/h. $days"))
    }
    coinIn(query)?.takeIf { PRICES !in without }?.let { coin ->
        val price = get("https://api.coingecko.com/api/v3/simple/price?ids=$coin&vs_currencies=usd&include_24hr_change=true")[coin] as? JsonObject ?: return@let
        add(WebHit("Price of $coin", "https://www.coingecko.com/en/coins/$coin", "${price.string("usd")} US dollars, ${price.string("usd_24h_change").take(5)}% in 24 hours. As of ${LocalDateTime.now().toString().take(16)}."))
    }
}
