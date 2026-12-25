package com.localmind.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** What a sign-in has brought. It has to be kept secret. */
data class SignIn(
    val accessToken: String,
    val refreshToken: String?,
    /** In milliseconds since 1970; null when the server did not say. */
    val expiresAt: Long?,
    val tokenEndpoint: String,
    val clientId: String,
    val clientSecret: String?,
    /** Whether the secret goes into a header instead of the form. */
    val basic: Boolean,
    val resource: String,
) {
    fun toJson(): String = buildJsonObject {
        put("access", accessToken)
        put("refresh", refreshToken)
        put("expires", expiresAt?.toString())
        put("endpoint", tokenEndpoint)
        put("client", clientId)
        put("secret", clientSecret)
        put("basic", basic.toString())
        put("resource", resource)
    }.toString()

    companion object {
        /** Null when the text is not from [toJson]. */
        fun fromJson(text: String): SignIn? {
            val json = objectFrom(text) ?: return null
            return SignIn(
                json.string("access") ?: return null, json.string("refresh"), json.string("expires")?.toLongOrNull(),
                json.string("endpoint") ?: return null, json.string("client") ?: return null, json.string("secret"),
                json.string("basic") == "true", json.string("resource") ?: return null,
            )
        }
    }
}

/** The way that MCP servers let users sign in: OAuth 2.1 with PKCE in the browser, for a client that registers itself. */
class OAuth(private val appName: String, /** Leads from the browser back to the app. */ private val backLink: String) {

    /** Waits for the user, who has to open [address] in the browser. */
    inner class Attempt internal constructor(
        val address: String, private val socket: ServerSocket, private val redirect: String, private val state: String, private val verifier: String,
        private val issuer: String?, private val unfinished: SignIn,
    ) : AutoCloseable {
        suspend fun finish(): SignIn = use {
            val code = codeFromBrowser()
            token(
                unfinished,
                mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect, "code_verifier" to verifier),
            )
        }

        private suspend fun codeFromBrowser(): String = withContext(Dispatchers.IO) {
            socket.soTimeout = 500
            val end = System.nanoTime() + PATIENCE_NANOS
            while (System.nanoTime() < end) {
                currentCoroutineContext().ensureActive()
                try {
                    socket.accept().use { browser ->
                        browser.soTimeout = 2_000 // browsers also open connections that they do not use
                        val target = browser.getInputStream().bufferedReader().readLine()?.split(' ')?.getOrNull(1).orEmpty()
                        val answer = parametersOf(target.substringAfter('?', ""))
                        val ours = target.substringBefore('?') == "/callback" && answer["state"] == state
                        val error = answer["error_description"] ?: answer["error"]
                        val wrongIssuer = issuer != null && answer["iss"] != null && answer["iss"] != issuer
                        val text = if (!ours) "Nothing here" else if (error != null || wrongIssuer) "The sign-in did not work." else "You are signed in."
                        val page = "<!doctype html><meta name=viewport content='width=device-width'><title>$appName</title>" +
                            "<body style='font:1.2em sans-serif;text-align:center;padding:3em 1em'><p>$text</p><p><a href='$backLink'>Back to $appName</a></p>"
                        val bytes = page.encodeToByteArray()
                        browser.getOutputStream().write(
                            "HTTP/1.1 ${if (ours) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".encodeToByteArray() + bytes,
                        )
                        if (ours) {
                            if (wrongIssuer) throw McpException("The answer to the sign-in came from another server")
                            if (error != null) throw McpException("The sign-in was refused: $error")
                            answer["code"]?.let { return@withContext it }
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // Nobody yet.
                } catch (e: McpException) {
                    throw e
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (socket.isClosed) throw McpException("The sign-in was cancelled")
                }
            }
            throw McpException("Nobody has signed in in time")
        }

        override fun close() = socket.close()
    }

    /** Asks the server at [url] where to sign in, and introduces the app there. [challenge] is its WWW-Authenticate header. */
    suspend fun begin(url: String, challenge: String?): Attempt {
        val server = URI(url)
        val origin = "${server.scheme}://${server.rawAuthority}"
        val path = server.rawPath.orEmpty().trimEnd('/')
        val named = challenge?.let { parameter(it, "resource_metadata") }
        val about = firstObject(listOfNotNull(named, "$origin/.well-known/oauth-protected-resource$path", "$origin/.well-known/oauth-protected-resource").distinct())
        val issuer = (about?.get("authorization_servers") as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull } ?: origin
        val login = URI(issuer)
        val loginOrigin = "${login.scheme}://${login.rawAuthority}"
        val loginPath = login.rawPath.orEmpty().trimEnd('/')
        val services = firstObject(
            listOf(
                "$loginOrigin/.well-known/oauth-authorization-server$loginPath", "$loginOrigin/.well-known/openid-configuration$loginPath",
                "$loginOrigin$loginPath/.well-known/openid-configuration", "$loginOrigin/.well-known/oauth-authorization-server",
            ).distinct(),
        )
        // Servers of an older version have fixed addresses instead of a description.
        fun service(key: String, usual: String) = (services?.string(key) ?: if (services == null) "$loginOrigin/$usual" else null)?.also {
            if (URI(it).scheme != "https" && server.scheme == "https") throw McpException("The server wants the sign-in without encryption")
        }
        val authorize = service("authorization_endpoint", "authorize") ?: throw McpException(NO_REGISTRATION)
        val tokenEndpoint = service("token_endpoint", "token") ?: throw McpException(NO_REGISTRATION)
        val register = service("registration_endpoint", "register") ?: throw McpException(NO_REGISTRATION)

        val socket = withContext(Dispatchers.IO) { ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")) }
        try {
            val redirect = "http://127.0.0.1:${socket.localPort}/callback"
            val client = try {
                post(register, "application/json", registration(redirect).toString())
            } catch (e: HttpException) {
                throw McpException(NO_REGISTRATION, e)
            }
            val secret = client.string("client_secret")
            val resource = about?.string("resource")?.takeIf { url.startsWith(it.trimEnd('/')) } ?: url
            val unfinished = SignIn(
                "", null, null, tokenEndpoint, client.string("client_id") ?: throw McpException(NO_REGISTRATION), secret,
                basic = secret != null && client.string("token_endpoint_auth_method") == "client_secret_basic", resource,
            )
            val state = random()
            val verifier = random()
            val scope = challenge?.let { parameter(it, "scope") } ?: about?.strings("scopes_supported")?.joinToString(" ")
            val offline = "offline_access".takeIf { it in services?.strings("scopes_supported").orEmpty() }
            val scopes = (scope.orEmpty().split(' ') + listOfNotNull(offline)).filter { it.isNotEmpty() }.distinct().joinToString(" ")
            val parameters = mapOf(
                "response_type" to "code", "client_id" to unfinished.clientId, "redirect_uri" to redirect, "state" to state,
                "code_challenge" to base64(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray())), "code_challenge_method" to "S256",
                "resource" to resource,
            ) + if (scopes.isEmpty()) emptyMap() else mapOf("scope" to scopes)
            return Attempt(authorize + (if ('?' in authorize) "&" else "?") + form(parameters), socket, redirect, state, verifier, services?.string("issuer"), unfinished)
        } catch (e: Throwable) {
            socket.close()
            throw e
        }
    }

    /** A new token for an old one. Null when the user has to sign in again; throws when the server cannot be reached. */
    suspend fun renew(old: SignIn): SignIn? = try {
        old.refreshToken?.let { token(old, mapOf("grant_type" to "refresh_token", "refresh_token" to it)) }
    } catch (e: HttpException) {
        if (e.status in 400..499 && e.status != 429) null else throw e
    }

    private suspend fun token(known: SignIn, parameters: Map<String, String>): SignIn {
        val own = parameters + mapOf("client_id" to known.clientId, "resource" to known.resource) +
            if (known.clientSecret != null && !known.basic) mapOf("client_secret" to known.clientSecret) else emptyMap()
        val header = if (known.clientSecret == null || !known.basic) emptyMap() else {
            val pair = "${encode(known.clientId)}:${encode(known.clientSecret)}"
            mapOf("Authorization" to "Basic " + Base64.getEncoder().encodeToString(pair.encodeToByteArray()))
        }
        val answer = post(known.tokenEndpoint, "application/x-www-form-urlencoded", form(own), header)
        val seconds = (answer["expires_in"] as? JsonPrimitive)?.doubleOrNull
        return known.copy(
            accessToken = answer.string("access_token") ?: throw McpException("The server gave no access"),
            refreshToken = answer.string("refresh_token") ?: known.refreshToken,
            expiresAt = seconds?.let { System.currentTimeMillis() + (it * 1000).toLong() },
        )
    }

    private fun registration(redirect: String) = buildJsonObject {
        put("client_name", appName)
        putJsonArray("redirect_uris") { add(JsonPrimitive(redirect)) }
        putJsonArray("grant_types") {
            add(JsonPrimitive("authorization_code"))
            add(JsonPrimitive("refresh_token"))
        }
        putJsonArray("response_types") { add(JsonPrimitive("code")) }
        put("token_endpoint_auth_method", "none")
    }

    private suspend fun firstObject(addresses: List<String>): JsonObject? {
        for (address in addresses) {
            try {
                val text = open(address, "GET", mapOf("Accept" to "application/json", "User-Agent" to appName), 15_000)
                    .exchange(null) { http -> http.inputStream.use { it.readStart(LIMIT).decodeToString() } }
                objectFrom(text)?.let { return it }
            } catch (_: HttpException) {
                // Then it is elsewhere, or nowhere.
            }
        }
        return null
    }

    private suspend fun post(address: String, type: String, body: String, headers: Map<String, String> = emptyMap()): JsonObject {
        val connection = open(address, "POST", headers + mapOf("Content-Type" to type, "Accept" to "application/json", "User-Agent" to appName), 30_000)
        val text = connection.exchange(body.encodeToByteArray()) { http -> http.inputStream.use { it.readStart(LIMIT).decodeToString() } }
        return objectFrom(text) ?: throw McpException("The server gave an answer that makes no sense")
    }

    private companion object {
        const val LIMIT = 1_000_000
        const val PATIENCE_NANOS = 600_000_000_000L
        const val NO_REGISTRATION = "This server does not let new apps sign in by themselves. Create an access token in your account there, and enter it here as the key."
    }
}

private fun random() = base64(ByteArray(32).also(SecureRandom()::nextBytes))
private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")
private fun form(values: Map<String, String>) = values.entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }

private fun parametersOf(query: String): Map<String, String> = query.split('&').filter { '=' in it }.associate {
    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
}

/** A value from a header such as `Bearer realm="a", scope="b c"`. */
internal fun parameter(header: String, name: String): String? =
    Regex("(?:^|[\\s,])$name=(?:\"([^\"]*)\"|([^\\s,]+))", RegexOption.IGNORE_CASE).find(header)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.ifEmpty { null }

private fun objectFrom(text: String): JsonObject? = try {
    Json.parseToJsonElement(text) as? JsonObject
} catch (_: SerializationException) {
    null
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
