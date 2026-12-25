package com.localmind.app.privacy

import java.net.URI
import java.net.URISyntaxException

/** Said wherever "Local only" blocks something. Models read it too. */
internal const val LOCAL_ONLY = "\"Local only\" is switched on in Settings, under Privacy"

internal fun isOnThisPhone(url: String): Boolean = try {
    val host = URI(url).host.orEmpty().trim('[', ']').lowercase()
    host == "localhost" || host == "::1" || Regex("127(\\.\\d{1,3}){3}").matches(host)
} catch (_: URISyntaxException) {
    false
}
