package com.localmind.skills

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.localmind.mcp.exchange
import com.localmind.mcp.open
import com.localmind.mcp.readStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder

/** The skills of the app and those that the user added. */
class SkillStore(private val context: Context) {
    private val folder = File(context.filesDir, "skills")
    private val _skills = MutableStateFlow<List<Skill>>(emptyList())

    val skills: StateFlow<List<Skill>> = _skills.asStateFlow()

    /** Reads all skills again. */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        val assets = context.assets
        val builtIn = assets.list(ASSETS).orEmpty().map { id ->
            parseSkill(id, assets.open("$ASSETS/$id/$MAIN_FILE").use { it.readBytes().decodeToString() }, builtIn = true)
        }
        val added = folder.listFiles { file -> !file.name.startsWith(".") }.orEmpty().mapNotNull { file ->
            try {
                parseSkill(file.name, File(file, MAIN_FILE).readText())
            } catch (_: SkillException) {
                null
            } catch (_: IOException) {
                null
            }
        }
        _skills.value = (builtIn + added).sortedBy { it.name.lowercase() }
    }

    /** Opens a file of a skill. Null when there is none, or the path leads out of the skill. */
    fun open(skill: Skill, path: String): InputStream? {
        val clean = cleanPath(path) ?: return null
        return try {
            if (skill.builtIn) context.assets.open("$ASSETS/${skill.id}/$clean") else File(folder, "${skill.id}/$clean").inputStream()
        } catch (_: IOException) {
            null
        }
    }

    /**
     * Downloads a skill from the address of its folder. A web server does not say which files there are, so this takes
     * `SKILL.md`, the scripts that it names and the files that these need.
     */
    suspend fun download(address: String): Skill {
        val base = skillAddress(address) ?: throw SkillException("This is not a valid https address")
        return add(base.trimEnd('/').substringAfterLast('/')) { target ->
            val waiting = ArrayDeque(listOf(MAIN_FILE))
            val seen = mutableSetOf(MAIN_FILE)
            var total = 0L
            while (waiting.isNotEmpty()) {
                val path = waiting.removeFirst()
                val bytes = try {
                    open("$base$path", "GET", mapOf("User-Agent" to "LocalWits"), 30_000).exchange(null) { http -> http.inputStream.use { it.readStart(MAX_BYTES + 1) } }
                } catch (e: IOException) {
                    if (path == MAIN_FILE) throw SkillException("There is no SKILL.md at this address (${e.message})", e)
                    continue // a file that the skill only seems to mention
                }
                total += bytes.size
                if (total > MAX_BYTES) throw SkillException("This skill is too large")
                File(target, path).apply { parentFile?.mkdirs() }.writeBytes(bytes)
                if (path.substringAfterLast('.').lowercase() in setOf("md", "html", "js", "mjs", "css")) {
                    for (next in filesIn(path, bytes.decodeToString())) if (seen.size < MAX_FILES && seen.add(next)) waiting += next
                }
            }
        }
    }

    /** Copies a skill from a folder that the user picked. */
    suspend fun import(tree: Uri): Skill {
        val root = DocumentsContract.getTreeDocumentId(tree)
        return add(root.trimEnd('/').substringAfterLast('/').substringAfterLast(':')) { target ->
            var files = 0
            var total = 0L
            fun copy(documentId: String, to: File) {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
                val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
                context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(1)?.takeIf { it == cleanPath(it) && '/' !in it } ?: continue
                        val file = File(to, name)
                        if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                            copy(cursor.getString(0), file.apply { mkdirs() })
                            continue
                        }
                        if (++files > MAX_FILES) throw SkillException("This folder has too many files for a skill")
                        val bytes = context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)))
                            ?.use { it.readStart(MAX_BYTES + 1) } ?: continue
                        total += bytes.size
                        if (total > MAX_BYTES) throw SkillException("This skill is too large")
                        file.writeBytes(bytes)
                    }
                }
            }
            copy(root, target)
            if (!File(target, MAIN_FILE).exists()) throw SkillException("There is no SKILL.md in this folder")
        }
    }

    /** Fills a folder on the side first, so that a failure leaves nothing behind. A skill with the same id is replaced. */
    private suspend fun add(name: String, fill: suspend (File) -> Unit): Skill = withContext(Dispatchers.IO) {
        val id = name.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-').take(60).ifEmpty { "skill" }
        if (context.assets.list(ASSETS).orEmpty().contains(id)) throw SkillException("The app already has a skill called $id")
        val part = File(folder, ".$id").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            fill(part)
            val skill = parseSkill(id, File(part, MAIN_FILE).readText())
            val target = File(folder, id)
            target.deleteRecursively()
            if (!part.renameTo(target)) throw SkillException("The skill cannot be stored")
            refresh()
            skill
        } catch (e: IOException) {
            throw SkillException("The skill cannot be read: ${e.message}", e)
        } finally {
            part.deleteRecursively()
        }
    }

    suspend fun delete(skill: Skill) {
        if (skill.builtIn) return
        withContext(Dispatchers.IO) { File(folder, skill.id).deleteRecursively() }
        refresh()
    }

    private companion object {
        const val ASSETS = "skills"
        const val MAIN_FILE = "SKILL.md"
        const val MAX_FILES = 200
        const val MAX_BYTES = 30_000_000
    }
}

/** A path within a skill, or null when it leads out of it. */
internal fun cleanPath(path: String): String? {
    val parts = mutableListOf<String>()
    for (part in path.substringBefore('?').substringBefore('#').split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
            else -> if ('\\' in part || '\u0000' in part) return null else parts += part
        }
    }
    return parts.joinToString("/").ifEmpty { null }
}

/** The address of a skill's folder with a slash at its end. Pages of GitHub become the addresses of their files. */
internal fun skillAddress(text: String): String? {
    val uri = try {
        URI(text.trim())
    } catch (_: java.net.URISyntaxException) {
        return null
    }
    if (uri.scheme != "https" || uri.host.isNullOrEmpty()) return null
    val path = uri.rawPath.orEmpty().removeSuffix("SKILL.md").trimEnd('/')
    val github = Regex("^/([^/]+)/([^/]+)/(?:tree|blob)/([^/]+)(/.*)?$").find(path)
    if (uri.host == "github.com" && github != null) {
        val (owner, repository, branch, rest) = github.destructured
        return "https://raw.githubusercontent.com/$owner/$repository/$branch$rest/"
    }
    val port = if (uri.port > 0) ":${uri.port}" else ""
    return "https://${uri.host}$port$path/"
}

/** The files that a file of a skill names, as paths within the skill. */
internal fun filesIn(path: String, text: String): List<String> {
    val parent = path.substringBeforeLast('/', "")
    val found = if (path.endsWith(".md")) {
        // The standard script counts even when the instructions do not name it.
        listOf("scripts/index.html") + Regex("""(?:scripts/|assets/)?[\w./-]+\.(?:html|js|json|css|png|jpg|webp|svg|md)\b""").findAll(text).map { it.value }
            .filter { "://" !in it && !it.startsWith("//") }.flatMap { if ('/' in it) sequenceOf(it) else sequenceOf("scripts/$it", it) }
            .filterNot { it.endsWith("SKILL.md") }
    } else {
        Regex("""["'(`]([\w./%-]+\.(?:html|m?js|json|css|png|jpe?g|webp|svg|gif|wasm|mp3|ogg|wav|woff2?|txt|csv))["')`?#]""").findAll(text)
            .map { it.groupValues[1] }.filterNot { it.startsWith("//") }
            .flatMap { sequenceOf("$parent/$it") + if (it.startsWith("/")) emptySequence() else sequenceOf("assets/$it") }.toList()
    }
    return found.mapNotNull { cleanPath(URLDecoder.decode(it, "UTF-8")) }.distinct()
}
