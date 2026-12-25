package com.localmind.app.code

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.localmind.app.agent.ToolException
import com.localmind.skills.FolderWebClient
import com.localmind.skills.SkillWebClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/** Shows the files of a project to a WebView. Scripts get a page of their own. */
open class ProjectWebClient(private val project: Project, private val logged: Boolean = false) : FolderWebClient(project.host) {
    override fun openFile(path: String): InputStream? {
        if (path.startsWith(SCRIPT_PAGE)) {
            val script = path.removePrefix(SCRIPT_PAGE).trimStart('/').removeSuffix(".html")
            val module = script.endsWith(".mjs") || MODULE.containsMatchIn(read(script)?.decodeToString().orEmpty())
            val tag = "<script${if (module) " type=\"module\"" else ""} src=\"/${script.replace("\"", "")}\"></script>"
            return ByteArrayInputStream("<!doctype html>$LOGGER<body>$tag</body>".encodeToByteArray())
        }
        val bytes = read(path.trimStart('/').ifEmpty { "index.html" }) ?: return null
        val isPage = path.isEmpty() || path == "/" || path.endsWith(".html", ignoreCase = true)
        if (!logged || !isPage) return ByteArrayInputStream(bytes)
        // On the same line, so that the numbers of lines in errors stay right.
        val text = bytes.decodeToString()
        val start = DOCTYPE.find(text)?.range?.last?.plus(1) ?: 0
        return ByteArrayInputStream((text.take(start) + LOGGER + text.drop(start)).encodeToByteArray())
    }

    private fun read(path: String): ByteArray? = try {
        project.files.file(path).takeIf { it.isFile }?.readBytes()
    } catch (_: ToolException) {
        null
    } catch (_: java.io.IOException) {
        null
    }

    companion object {
        private const val SCRIPT_PAGE = "/.localwits-run/"
        private val MODULE = Regex("""^\s*(import\s|export\s)""", RegexOption.MULTILINE)
        private val DOCTYPE = Regex("""^\s*<!doctype[^>]*>""", RegexOption.IGNORE_CASE)

        /** The console of a WebView only shows "[object Object]". */
        private const val LOGGER = "<script>for(const n of['log','info','warn','error','debug']){const f=console[n].bind(console);" +
            "console[n]=(...a)=>f(a.map(x=>{if(typeof x==='string')return x;if(x instanceof Error)return x.stack||String(x);" +
            "try{const j=JSON.stringify(x);return j===undefined?String(x):j}catch(e){return String(x)}}).join(' '))}</script>"

        fun canRun(path: String) = path.substringAfterLast('.').lowercase() in setOf("html", "htm", "js", "mjs")

        /** The address of a page, or of a page that runs a script. */
        fun address(project: Project, path: String): String {
            val name = project.files.nameOf(project.files.file(path)).split(File.separatorChar).joinToString("/") { android.net.Uri.encode(it) }
            return "https://${project.host}/" + if (path.substringAfterLast('.').lowercase() in setOf("js", "mjs")) SCRIPT_PAGE.trimStart('/') + name + ".html" else name
        }
    }
}

/** Runs a page or script of a project where nobody sees it, and tells what happened. */
internal suspend fun runCode(context: Context, project: Project, path: String, seconds: Int): String = withContext(Dispatchers.Main) {
    val messages = mutableListOf<String>()
    val loaded = CompletableDeferred<Unit>()
    val gone = CompletableDeferred<Unit>()
    val view = WebView(context)
    try {
        SkillWebClient.prepare(view)
        view.webViewClient = object : ProjectWebClient(project, logged = true) {
            override fun onPageFinished(view: WebView, url: String) {
                loaded.complete(Unit)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                gone.complete(Unit)
                loaded.complete(Unit)
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                val kind = when (message.messageLevel()) {
                    ConsoleMessage.MessageLevel.ERROR -> "ERROR: "
                    ConsoleMessage.MessageLevel.WARNING -> "WARNING: "
                    else -> ""
                }
                val place = if (kind.isEmpty()) "" else " (${message.sourceId().substringAfter(project.host).trimStart('/')}:${message.lineNumber()})"
                if (messages.size < MAX_MESSAGES) messages += kind + message.message() + place
                return true
            }

            // Nobody is there to answer.
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                messages += "alert: $message"
                result.confirm()
                return true
            }

            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean = onJsAlert(view, url, message, result)

            override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean {
                messages += "prompt: $message"
                result.confirm(defaultValue)
                return true
            }
        }
        view.layout(0, 0, 1080, 1920)
        view.loadUrl(ProjectWebClient.address(project, path))
        val finished = withTimeoutOrNull(LOAD_MILLIS) { loaded.await() } != null
        if (finished) delay(seconds * 1_000L)
        val text = CompletableDeferred<String>()
        view.evaluateJavascript("(document.title ? document.title + '\\n' : '') + (document.body ? document.body.innerText : '')") { text.complete(it) }
        val shown = withTimeoutOrNull(3_000) { text.await() }
        buildString {
            if (gone.isCompleted) append("The page needed too much memory and was ended.\n")
            else if (shown == null) append("The page does not react any more. It may be caught in a loop.\n")
            append(if (messages.isEmpty()) "The console is empty, without errors." else "Console:\n" + messages.joinToString("\n"))
            val visible = shown?.let { (Json.parseToJsonElement(it) as? JsonPrimitive)?.contentOrNull }?.trim().orEmpty()
            if (visible.isNotEmpty()) append("\nText on the page:\n" + visible.take(MAX_TEXT))
        }
    } finally {
        Handler(Looper.getMainLooper()).post(view::destroy)
    }
}

private const val LOAD_MILLIS = 20_000L
private const val MAX_MESSAGES = 200
private const val MAX_TEXT = 3_000
