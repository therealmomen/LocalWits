package com.localmind.skills

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID

/** What a script gave back. */
class ScriptResult(
    val text: String,
    /** A picture in base64. */
    val image: String? = null,
    /** An address for [SkillWebClient], or of the internet. */
    val page: String? = null,
    val pageRatio: Float = 4 / 3f,
)

/** Whether pages may load anything besides their own files. */
object PageNetwork {
    @Volatile
    var allowed = true
}

/** Shows files to a WebView, as if they were on the server [host]. */
abstract class FolderWebClient(private val host: String) : WebViewClient() {
    /** Null when there is no such file. */
    protected abstract fun openFile(path: String): InputStream?

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (request.url.host != host) return if (PageNetwork.allowed) null else WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        val path = request.url.path.orEmpty()
        val stream = openFile(path)
            ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        val type = types[path.substringAfterLast('.', if (path.length < 2) "html" else "").lowercase()] ?: "application/octet-stream"
        return WebResourceResponse(type, if (type.startsWith("text/") || "json" in type) "utf-8" else null, stream)
    }

    /** Pages stay where they are; links do not take the place of a skill. */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.isForMainFrame && request.url.scheme != "https"

    private companion object {
        val types = mapOf(
            "html" to "text/html", "htm" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript", "css" to "text/css", "json" to "application/json",
            "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp", "svg" to "image/svg+xml", "gif" to "image/gif",
            "wasm" to "application/wasm", "mp3" to "audio/mpeg", "ogg" to "audio/ogg", "wav" to "audio/wav", "txt" to "text/plain", "csv" to "text/csv",
            "woff" to "font/woff", "woff2" to "font/woff2",
        )
    }
}

/** Shows the files of a skill. Skills cannot see each other's data. */
open class SkillWebClient(private val store: SkillStore, private val skill: Skill) : FolderWebClient(host(skill)) {
    override fun openFile(path: String): InputStream? = store.open(skill, path)

    companion object {
        // Not .localhost, which some libraries treat as a test. Nobody can own .invalid.
        private fun host(skill: Skill) = "${skill.id.replace('_', '-')}.skill.invalid"

        fun address(skill: Skill, path: String) = "https://${host(skill)}/${path.trimStart('/')}"

        @SuppressLint("SetJavaScriptEnabled")
        fun prepare(view: WebView) = view.settings.run {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            blockNetworkLoads = !PageNetwork.allowed // also for what shouldInterceptRequest does not see
        }
    }
}

/** Runs scripts of skills in a page that nobody sees. */
class SkillRunner(private val context: Context, private val store: SkillStore) {

    /** Calls the function that skills of Edge Gallery define. Throws [SkillException]. Cancelling ends the script. */
    suspend fun run(skill: Skill, script: String, data: String, secret: String): ScriptResult = withContext(Dispatchers.Main) {
        val path = script.trim().trimStart('/').ifEmpty { "index.html" }.let { if (it.startsWith("scripts/")) it else "scripts/$it" }
        if (!path.endsWith(".html")) throw SkillException("Scripts of skills are pages, such as index.html")
        store.open(skill, path)?.close() ?: throw SkillException("The skill \"${skill.name}\" has no script \"$script\"")

        val answer = CompletableDeferred<String>()
        val token = UUID.randomUUID().toString()
        val view = WebView(context)
        try {
            SkillWebClient.prepare(view)
            view.webViewClient = object : SkillWebClient(store, skill) {
                private var started = false

                override fun onPageFinished(view: WebView, url: String) {
                    if (started) return
                    started = true
                    view.evaluateJavascript(call(token, data, secret), null)
                }

                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    answer.completeExceptionally(SkillException("The script needed too much memory"))
                    return true
                }
            }
            view.addJavascriptInterface(Bridge(token, answer), "LocalWitsSkill")
            // A page without a size does not draw, and some scripts make pictures from what they draw.
            view.layout(0, 0, 1024, 1024)
            view.loadUrl(SkillWebClient.address(skill, path))
            readResult(skill, answer.await())
        } finally {
            view.removeJavascriptInterface("LocalWitsSkill")
            Handler(Looper.getMainLooper()).post(view::destroy)
        }
    }

    private class Bridge(private val token: String, private val answer: CompletableDeferred<String>) {
        @JavascriptInterface
        fun done(token: String, result: String?) {
            if (token == this.token) answer.complete(result.orEmpty())
        }
    }

    private companion object {
        /** Waits up to ten seconds for the function, because scripts may still be loading, then for its result. */
        fun call(token: String, data: String, secret: String) = """
            (async () => {
              const name = 'ai_edge_gallery_get_result';
              let result;
              try {
                for (let i = 0; i < 100 && typeof window[name] !== 'function'; i++) await new Promise(r => setTimeout(r, 100));
                if (typeof window[name] !== 'function') throw new Error('The script has no function ' + name);
                result = await window[name](${JsonPrimitive(data)}, ${JsonPrimitive(secret)});
                if (typeof result !== 'string') result = JSON.stringify(result ?? {});
              } catch (e) { result = JSON.stringify({error: String(e && e.message || e)}); }
              LocalWitsSkill.done('$token', result);
            })();
        """.trimIndent()
    }
}

internal fun readResult(skill: Skill, answer: String): ScriptResult {
    val json = try {
        Json.parseToJsonElement(answer) as? JsonObject
    } catch (_: SerializationException) {
        null
    } ?: return ScriptResult(answer) // some skills return plain text
    fun JsonObject.text(key: String) = when (val value = this[key]) {
        null -> null
        is JsonPrimitive -> value.contentOrNull
        else -> value.toString()
    }
    json.text("error")?.takeIf { it.isNotEmpty() }?.let { throw SkillException(it) }
    val image = (json["image"] as? JsonObject)?.text("base64")?.substringAfter("base64,")
    val web = json["webview"] as? JsonObject
    val page = web?.text("url")?.let { url ->
        if (url.startsWith("https://")) url else SkillWebClient.address(skill, "assets/${url.removePrefix("./").removePrefix("assets/")}")
    }
    val ratio = (web?.get("aspectRatio") as? JsonPrimitive)?.floatOrNull?.takeIf { it in 0.2f..5f } ?: (4 / 3f)
    val text = json.text("result") ?: if (image != null || page != null) "Shown to the user" else answer
    return ScriptResult(text, image, page, ratio)
}
