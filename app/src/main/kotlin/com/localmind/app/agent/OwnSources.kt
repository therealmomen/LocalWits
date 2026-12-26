package com.localmind.app.agent

import java.net.URLEncoder

internal fun ownAddress(url: String, query: String) = url.replace("{q}", URLEncoder.encode(query, "UTF-8"))

private fun tag(xml: String, name: String) =
    Regex("<$name\\b[^>]*>(?:<!\\[CDATA\\[)?(.*?)(?:]]>)?</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim().orEmpty()

/** The entries of an RSS or Atom feed. */
internal fun feedHits(feed: String): List<WebHit> = feed.split(Regex("<(?:item|entry)\\b[^>]*>")).drop(1).map { entry ->
    val link = tag(entry, "link").ifEmpty { Regex("<link[^>]*href=\"([^\"]+)\"").find(entry)?.groupValues?.get(1).orEmpty() }
    WebHit(tag(entry, "title"), link, tag(entry, "description").ifEmpty { tag(entry, "summary").ifEmpty { tag(entry, "content") } })
}

/** A feed without {q} is searched here: only entries that hold a word of the question count. */
internal fun aboutQuery(hits: List<WebHit>, query: String): List<WebHit> {
    val words = mainWords(query).split(' ').filter { it.length > 2 }
    return hits.filter { hit -> words.any { "${hit.title} ${hit.text}".contains(it, ignoreCase = true) } }
}
