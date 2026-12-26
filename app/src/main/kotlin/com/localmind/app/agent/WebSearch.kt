package com.localmind.app.agent

import android.net.Uri
import android.os.SystemClock
import com.localmind.app.BuildConfig
import com.localmind.app.problems.Problems
import com.localmind.data.agent.OwnSource
import com.localmind.data.SecretStore
import com.localmind.data.settings.SettingsRepository
import com.localmind.mcp.HttpException
import com.localmind.mcp.exchange
import com.localmind.mcp.open
import com.localmind.mcp.sseEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLEncoder
import java.util.Collections
import java.util.EnumMap
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Searches the web: with Tavily or Brave when the user has a key, or else with several free sources at once, see [WebSource]. */
@Singleton
class WebSearch @Inject constructor(private val secrets: SecretStore, private val settings: SettingsRepository, private val servers: McpServers) {
    private class Found(val hits: List<WebHit>, val by: String)

    private val turns = WebSource.entries.associateWith { Mutex() }
    private val nextAt = Collections.synchronizedMap(EnumMap<WebSource, Long>(WebSource::class.java))

    @Volatile
    private var youRestsUntil = 0L

    /** The free sources have limits, and asking the same twice costs internet. */
    private val recent = object : LinkedHashMap<String, Pair<Long, Found>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Found>>) = size > 20
    }

    suspend fun search(query: String, count: Int): String {
        if (query.isBlank()) throw ToolException("Write what to search for")
        val bytes = AtomicLong()
        val problems = Collections.synchronizedList(mutableListOf<String>())
        val with = settings.agent.first().searchWith
        suspend fun asked(name: String) = with.isEmpty() || with == name
        // The chosen one, or with no choice the best that is set up. When it fails, the built-in search answers.
        val chosen = (if (asked("tavily")) withKey("Tavily", tavilyKey(), problems) { tavily(query, count, it, bytes) } else null)
            ?: (if (asked("brave")) withKey("Brave Search", secrets[BRAVE_KEY], problems) { brave(query, count, it, bytes) } else null)
            ?: (if (asked("server")) withServer(query, count, problems) else null)
            ?: (if (with == "you") you(query, count, problems, bytes) else null)
        if (chosen == null && with in setOf("tavily", "brave") && secrets[if (with == "brave") BRAVE_KEY else TAVILY_KEY] == null && problems.isEmpty()) problems += "No key is stored for $with"
        val found = chosen ?: free(query, count, problems, bytes)
        problems.forEach { Problems.add("Web search", it) }
        if (found.hits.isEmpty() && problems.isNotEmpty()) throw ToolException("Nothing was found. ${problems.joinToString(". ")}")
        val results = if (found.hits.isEmpty()) "No results. Search again with other or fewer words." else found.hits.joinToString("\n\n") { "${it.title}\n${it.url}\n${it.text}".trim() }
        val next = if (found.hits.isEmpty()) "" else "\n\nIf the answer is not here, read the page that fits best, or search once more with other words."
        return "$results$next\n\n[Searched with ${found.by}, ${"%.1f".format(Locale.ROOT, bytes.get() / 1000.0)} KB of internet]"
    }

    private suspend fun withKey(name: String, key: String?, problems: MutableList<String>, search: suspend (String) -> List<WebHit>): Found? {
        if (key.isNullOrEmpty()) return null
        return try {
            Found(search(key), name).takeIf { it.hits.isNotEmpty() }
        } catch (e: HttpException) {
            problems += if (e.status == 401 || e.status == 403) "$name does not accept the key" else "$name answered with HTTP ${e.status}"
            null
        } catch (e: IOException) {
            problems += "$name cannot be reached: ${e.message}"
            null
        }
    }

    /** A server that did not answer is left alone for a while. Otherwise each search would wait for it first. */
    private suspend fun withServer(query: String, count: Int, problems: MutableList<String>): Found? {
        if (SystemClock.elapsedRealtime() < serverRestsUntil) return null
        fun rest() { serverRestsUntil = SystemClock.elapsedRealtime() + REST_MILLIS }
        return try {
            var answered = false
            withTimeoutOrNull(SERVER_MILLIS) { servers.search(query, count).also { answered = true } }?.let { (name, text) ->
                hitsIn(text).map { it.copy(text = it.text.short()) }.take(count).takeIf { it.isNotEmpty() }?.let { Found(it, name) }
            }.also {
                if (!answered) {
                    rest()
                    problems += "The server for searches was silent for ${SERVER_MILLIS / 1000} seconds. It is asked again in a few minutes"
                }
            }
        } catch (e: ToolException) {
            rest()
            problems += "The server for searches: ${e.message?.take(120)}"
            null
        }
    }

    @Volatile private var serverRestsUntil = 0L

    /** The one for the search, or that of the MCP server of Tavily. */
    private suspend fun tavilyKey(): String? = secrets[TAVILY_KEY] ?: settings.agent.first().servers
        .filter { it.enabled && Uri.parse(it.url).host == "mcp.tavily.com" }
        .firstNotNullOfOrNull { server ->
            Uri.parse(server.url).getQueryParameter("tavilyApiKey")
                ?: secrets[server.secret]?.let { Json.parseToJsonElement(it)["Authorization"] as? JsonPrimitive }?.content?.removePrefix("Bearer ")
        }

    /** The credits of the Tavily key, which Tavily tells for free; null without a key. */
    suspend fun tavilyUsage(): String? {
        val key = tavilyKey() ?: return null
        return try {
            withTimeoutOrNull(TIMEOUT_MILLIS) { tavilyCredits(ask("https://api.tavily.com/usage", mapOf("Authorization" to "Bearer $key"), null, AtomicLong())) }
                ?: "Tavily did not answer"
        } catch (e: IOException) {
            "Tavily: ${e.message?.take(120)}"
        } catch (e: SerializationException) {
            "Tavily: the answer cannot be read"
        }
    }

    private suspend fun tavily(query: String, count: Int, key: String, bytes: AtomicLong): List<WebHit> {
        val body = buildJsonObject {
            put("query", query)
            put("max_results", count)
        }
        return ask("https://api.tavily.com/search", mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"), body.toString(), bytes)["results"].objects()
            .map { WebHit(it.string("title"), it.string("url"), it.string("content").short()) }
    }

    private suspend fun brave(query: String, count: Int, key: String, bytes: AtomicLong): List<WebHit> =
        ask("https://api.search.brave.com/res/v1/web/search?q=${URLEncoder.encode(query, "UTF-8")}&count=$count&text_decorations=false", mapOf("X-Subscription-Token" to key), null, bytes)["web"]["results"].objects()
            .map { WebHit(it.string("title"), it.string("url"), plainText(it.string("description")).short()) }

    /** Its free access for agents, https://you.com/docs/agents/mcp-server. Every result brings about 4 KB, so only a few are asked for. */
    private suspend fun you(query: String, count: Int, problems: MutableList<String>, bytes: AtomicLong): Found? {
        if (SystemClock.elapsedRealtime() < youRestsUntil) return null
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "tools/call")
            putJsonObject("params") {
                put("name", "you-search")
                putJsonObject("arguments") {
                    put("query", query)
                    put("count", minOf(count, 3))
                }
            }
        }
        return try {
            val hits = withTimeoutOrNull(SERVER_MILLIS) {
                ask("https://api.you.com/mcp/free", mapOf("Content-Type" to "application/json", "Accept" to "application/json, text/event-stream", "User-Agent" to "LocalWits"), body.toString(), bytes)
            }?.let { youHits(it, query, MOST_CHARS) }
            if (hits == null) youRestsUntil = SystemClock.elapsedRealtime() + REST_MILLIS
            hits?.takeIf { it.isNotEmpty() }?.let { Found(it.take(count), "You.com") }
        } catch (e: IOException) {
            youRestsUntil = SystemClock.elapsedRealtime() + YOU_REST_MILLIS
            if ((e as? HttpException)?.status != 429) problems += "You.com: ${e.message?.take(120)}"
            null
        } catch (e: SerializationException) {
            problems += "You.com: the answer cannot be read"
            null
        }
    }

    /** The excerpts of Mwmbl end after a line, often just before the answer. So the best page that is clearly about the question is read. */
    private suspend fun withPage(query: String, hits: List<WebHit>, bytes: AtomicLong): List<WebHit> {
        val worth = hits.filter { it.isAbout(query) && Uri.parse(it.url).host?.endsWith("wikipedia.org") == false }.take(2)
        val (read, text) = withTimeoutOrNull(PAGE_MILLIS) {
            worth.firstNotNullOfOrNull { hit -> pagePassage(query, hit.url, bytes)?.let { hit to it } }
        } ?: return hits
        return hits.map { if (it === read) it.copy(text = text) else it }
    }

    private suspend fun pagePassage(query: String, url: String, bytes: AtomicLong): String? = try {
        withTimeoutOrNull(PAGE_MILLIS / 2) {
            val headers = mapOf("Accept" to "text/html", "Accept-Encoding" to "gzip", "User-Agent" to "Mozilla/5.0 (Android) LocalWits")
            // Results come from strangers, and must not lead to devices at home, also not over a redirect.
            if (!withContext(Dispatchers.IO) { isPublic(Uri.parse(url).host.orEmpty()) }) return@withTimeoutOrNull null
            open(Uri.encode(url, "%/:=&?~#+!$,;'@()*[]"), "GET", headers, 3_000).exchange(null) { http ->
                if ("html" !in http.contentType.orEmpty() || !isPublic(http.url.host)) return@exchange null
                val counted = Counted(http.inputStream, bytes, PAGE_BYTES, stops = true)
                val html = (if (http.contentEncoding.equals("gzip", ignoreCase = true)) GZIPInputStream(counted) else counted).use(::readWhatComes)
                passage(query, pageText(html.replace(CUT_OFF, "")), MOST_CHARS).takeIf { it.length > 100 }
            }
        }
    } catch (_: IOException) {
        null // the search has its excerpts anyway
    }

    private fun isPublic(host: String) = InetAddress.getAllByName(host).none { it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress || it is Inet6Address && it.address[0].toInt() and 0xfe == 0xfc }

    /** Up to the end, or to where the stream was cut. */
    private fun readWhatComes(stream: InputStream): String {
        val text = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        try {
            while (text.size() < 1_500_000) {
                val count = stream.read(buffer)
                if (count < 0) break
                text.write(buffer, 0, count)
            }
        } catch (_: EOFException) {
            // cut on purpose
        }
        return text.toByteArray().decodeToString()
    }

    private suspend fun free(query: String, count: Int, problems: MutableList<String>, bytes: AtomicLong): Found = coroutineScope {
        val options = settings.agent.first()
        // A search with every source switched off could never find anything, so then all are asked.
        val allowed = WebSource.entries.filter { it.name !in options.searchWithout }.ifEmpty { WebSource.entries }
        val sources = allowed.filter { it.topic?.containsMatchIn(query) != false }
        val key = "${options.searchWithout} ${options.ownSources} $sources ${options.searchReadsPage} $count ${query.trim().lowercase()}"
        synchronized(recent) { recent[key] }?.let { (at, found) -> if (SystemClock.elapsedRealtime() - at < KEPT_MILLIS) return@coroutineScope found }
        val language = wikipediaLanguage(query, Locale.getDefault())
        val arriving = Channel<Pair<WebSource, List<WebHit>>>(Channel.UNLIMITED)
        val own = options.ownSources.map { source ->
            async {
                try {
                    withTimeoutOrNull(PAGE_MILLIS) { own(source, query, bytes) }.orEmpty()
                } catch (e: IOException) {
                    problems += "${source.name}: ${e.message?.take(120)}"
                    emptyList()
                } catch (e: SerializationException) {
                    problems += "${source.name}: the answer cannot be read"
                    emptyList()
                } catch (e: IllegalArgumentException) {
                    problems += "${source.name}: the address is not valid"
                    emptyList()
                }
            }
        }
        val live = async {
            try {
                withTimeoutOrNull(PAGE_MILLIS) {
                    val json: suspend (String) -> JsonElement = { ask(it, emptyMap(), null, bytes, FEED_BYTES) }
                    liveHits(query, options.searchWithout, json) + moreHits(query, options.searchWithout, { fetch(it, emptyMap(), null, bytes, FEED_BYTES) }, json)
                }.orEmpty()
            } catch (e: IOException) {
                problems += "Live data: ${e.message?.take(120)}"
                emptyList()
            }
        }
        val asking = sources.map { source ->
            launch {
                val hits = try {
                    source.read(inTurn(source) { ask(source.address(query, language), emptyMap(), null, bytes, MOST_BYTES) }, language)
                } catch (e: IOException) {
                    problems += "${source.title}: ${e.message?.take(120)}"
                    emptyList()
                }
                arriving.send(source to hits)
            }
        }
        val answers = mutableMapOf<WebSource, List<WebHit>>()
        var end = SystemClock.elapsedRealtime() + TIMEOUT_MILLIS
        var left = asking.size
        while (left-- > 0) {
            val (source, found) = withTimeoutOrNull(end - SystemClock.elapsedRealtime()) { arriving.receive() } ?: break
            answers[source] = found
            // The others may be slow, and do not make the user wait then.
            if (source.isGeneral && found.isNotEmpty()) end = minOf(end, SystemClock.elapsedRealtime() + PATIENCE_MILLIS)
        }
        asking.forEach { it.cancel() }
        if (answers.isEmpty() && problems.isEmpty()) problems += "The sources did not answer in time"
        val excerpts = merged(query, answers, count).map { it.copy(title = plainText(it.title), text = plainText(it.text).short()) }
        val mine = own.map { it.await() }
        val now = mine.flatten() + live.await()
        // A measured value needs no page to be read.
        val hits = (now + if (options.searchReadsPage && now.isEmpty()) withPage(query, excerpts, bytes) else excerpts).take(count)
        val names = answers.filterValues { it.isNotEmpty() }.keys.map { it.title } + options.ownSources.filterIndexed { i, _ -> mine[i].isNotEmpty() }.map { it.name } + (now - mine.flatten().toSet()).map { it.title }
        val found = Found(hits, names.joinToString().ifEmpty { "no source" })
        if (hits.isNotEmpty()) synchronized(recent) { recent[key] = SystemClock.elapsedRealtime() to found }
        found
    }

    /** Keeps to the pace that a source allows, and leaves it alone for a while when it has had enough. */
    private suspend fun <T> inTurn(source: WebSource, ask: suspend () -> T): T = turns.getValue(source).withLock {
        val wait = (nextAt[source] ?: 0) - SystemClock.elapsedRealtime()
        if (wait > TIMEOUT_MILLIS) throw IOException("its limit is reached")
        if (wait > 0) delay(wait)
        nextAt[source] = SystemClock.elapsedRealtime() + source.pauseMillis
        try {
            ask()
        } catch (e: HttpException) {
            if (e.status == 429 || e.status == 403) nextAt[source] = SystemClock.elapsedRealtime() + (e.retryAfter?.toLongOrNull()?.times(1_000) ?: REST_MILLIS).coerceIn(1_000, 24 * 60 * 60_000L)
            throw e
        }
    }

    /** A feed, a JSON answer such as SearXNG gives, or a page. */
    private suspend fun own(source: OwnSource, query: String, bytes: AtomicLong): List<WebHit> {
        val text = fetch(ownAddress(source.url, query), mapOf("Accept" to "*/*"), null, bytes, OWN_BYTES).trimStart()
        val searched = "{q}" in source.url
        val hits = when {
            text.startsWith("{") || text.startsWith("[") -> {
                val results = Json.parseToJsonElement(text)["results"].objects()
                results.map { WebHit(it.string("title"), it.string("url"), it.string("content")) }
                    .ifEmpty { listOf(WebHit(source.name, source.url, text)) }
            }
            "<rss" in text.take(600) || "<feed" in text.take(600) -> feedHits(text).let { if (searched) it else aboutQuery(it, query) }
            else -> listOf(WebHit(source.name, ownAddress(source.url, query), pageText(text))).let { if (searched) it else aboutQuery(it, query) }
        }
        return hits.take(3).map { it.copy(text = plainText(it.text).short()) }
    }

    /** Counts what arrives, as it comes over the line. */
    private suspend fun fetch(url: String, headers: Map<String, String>, body: String?, bytes: AtomicLong, limit: Long): String {
        val all = mapOf("Accept" to "application/json", "Accept-Encoding" to "gzip", "User-Agent" to USER_AGENT) + headers
        return open(url, if (body == null) "GET" else "POST", all, 20_000).exchange(body?.encodeToByteArray()) { http ->
            val counted = Counted(http.inputStream, bytes, limit)
            (if (http.contentEncoding.equals("gzip", ignoreCase = true)) GZIPInputStream(counted) else counted).use { it.readBytes().decodeToString() }
        }
    }

    private suspend fun ask(url: String, headers: Map<String, String>, body: String?, bytes: AtomicLong, limit: Long = Long.MAX_VALUE): JsonElement {
        val text = fetch(url, headers, body, bytes, limit)
        return try {
            // MCP servers may answer with a stream of events.
            Json.parseToJsonElement(if (text.startsWith("event:") || text.startsWith("data:")) text.byteInputStream().sseEvents().last().data else text)
        } catch (e: SerializationException) {
            throw IOException("the answer cannot be read", e)
        }
    }

    private class Counted(stream: InputStream, private val bytes: AtomicLong, private var left: Long, private val stops: Boolean = false) : FilterInputStream(stream) {
        private fun count(read: Int) {
            bytes.addAndGet(read.toLong())
            left -= read
            if (left < 0 && !stops) throw IOException("the answer is too large")
        }

        override fun read(): Int = if (stops && left <= 0) -1 else super.read().also { if (it >= 0) count(1) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = if (stops && left <= 0) -1 else super.read(buffer, offset, length).also { if (it > 0) count(it) }
    }

    private fun String.short() = replace(Regex("\\s+"), " ").trim().let { if (it.length > MOST_CHARS) it.take(MOST_CHARS) + "…" else it }

    companion object {
        /** The names of the keys in the [SecretStore]. */
        const val BRAVE_KEY = "brave"
        const val TAVILY_KEY = "tavily"

        private const val TIMEOUT_MILLIS = 8_000L
        private const val SERVER_MILLIS = 5_000L
        private const val PATIENCE_MILLIS = 1_500L
        private const val KEPT_MILLIS = 10 * 60_000L
        private const val REST_MILLIS = 5 * 60_000L
        private const val YOU_REST_MILLIS = 10_000L
        private const val PAGE_MILLIS = 4_000L
        private const val PAGE_BYTES = 60_000L
        /** A script or style that has no end because the page was cut. */
        private val CUT_OFF = Regex("<(script|style|svg|head)\\b(?![\\s\\S]*</\\1)[\\s\\S]*$", RegexOption.IGNORE_CASE)
        /** Of one free source. A single entry with a huge description took 36 KB. */
        private const val MOST_BYTES = 16_000L
        private const val MOST_CHARS = 600
        /** Of a feed or a live value. */
        private const val FEED_BYTES = 40_000L
        private const val OWN_BYTES = 300_000L

        /** Wikipedia wants to know whom to tell when a program causes trouble. */
        private val USER_AGENT = "LocalWits/${BuildConfig.VERSION_NAME} (${if (BuildConfig.DEBUG) "Android app; test" else "https://github.com/therealmomen/LocalWits"})"
    }
}
