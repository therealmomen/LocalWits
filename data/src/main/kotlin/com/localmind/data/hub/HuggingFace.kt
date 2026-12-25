package com.localmind.data.hub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/** The server answered, but not with what was asked for. */
class HubException(val status: Int) : IOException("Hugging Face answered with error $status")

class GgufPage(val models: List<HubModel>, val next: String?)

/** Reads from huggingface.co, with the account of the user if there is one. */
@Singleton
class HuggingFace @Inject constructor(private val account: HubAccount) {

    /** Whose token this is. Throws a [HubException] with status 401 when Hugging Face does not know it. */
    suspend fun userOf(token: String): String = runInterruptible(Dispatchers.IO) {
        val connection = open("$HOST/api/whoami-v2", token = token)
        try {
            decode<UserAnswer>(connection.inputStream.use { it.readBytes() }.decodeToString()).name
        } finally {
            connection.disconnect()
        }
    }

    /** Finds GGUF models. [next] continues an earlier answer. */
    suspend fun searchGguf(filter: HubFilter, word: String?, next: String?): GgufPage = runInterruptible(Dispatchers.IO) {
        val connection = open(next ?: ggufUrl(filter, word))
        try {
            val models = parseGguf(connection.inputStream.use { it.readBytes() }.decodeToString())
            GgufPage(models, nextPage(connection))
        } finally {
            connection.disconnect()
        }
    }

    private fun nextPage(connection: HttpURLConnection): String? =
        connection.getHeaderField("Link")?.let(NEXT_PAGE::find)?.groupValues?.get(1)?.takeIf { it.startsWith("$HOST/") }

    /** All models for LiteRT-LM. There are fewer than a thousand, so they are loaded together. */
    suspend fun models(): List<HubModel> = runInterruptible(Dispatchers.IO) {
        buildList {
            val fields = listOf("siblings", "tags", "downloads", "likes", "gated", "lastModified", "pipeline_tag", "sha")
            var next: String? = "$HOST/api/models?filter=litert-lm&sort=downloads&limit=100" + fields.joinToString("") { "&expand=$it" }
            var pages = 0
            while (next != null && pages++ < MAX_PAGES) {
                val connection = open(next)
                try {
                    addAll(parseModels(connection.inputStream.use { it.readBytes() }.decodeToString()))
                    next = nextPage(connection)
                } finally {
                    connection.disconnect()
                }
            }
        }
    }

    /** The files of a model with their sizes, without a look into them. */
    suspend fun files(model: HubModel): HubDetails = runInterruptible(Dispatchers.IO) {
        val connection = open("$HOST/api/models/${model.id}/revision/${model.sha}?blobs=true")
        try {
            parseFiles(connection.inputStream.use { it.readBytes() }.decodeToString(), model.format)
        } finally {
            connection.disconnect()
        }
    }

    /** The first [size] bytes of a file, or all of a smaller one. */
    suspend fun head(repo: String, revision: String, path: String, size: Int): ByteArray = runInterruptible(Dispatchers.IO) {
        val connection = open(fileUrl(repo, revision, path), from = 0, to = size - 1L)
        try {
            connection.inputStream.use { input ->
                val bytes = ByteArray(size)
                var count = 0
                while (count < size) {
                    val read = input.read(bytes, count, size - count)
                    if (read < 0) break
                    count += read
                }
                bytes.copyOf(count)
            }
        } finally {
            connection.disconnect()
        }
    }

    fun file(repo: String, revision: String, path: String) = RemoteFile(fileUrl(repo, revision, path))

    /** A file that is read in parts. It remembers the server that has the file, instead of asking Hugging Face for every part. */
    inner class RemoteFile internal constructor(private val url: String) {
        @Volatile
        private var place: String? = null

        /** Opens the bytes [from] to [to], both included. The caller has to disconnect. */
        fun open(from: Long, to: Long): HttpURLConnection {
            place?.let { known ->
                try {
                    return this@HuggingFace.open(known, from, to, token = null)
                } catch (e: HubException) {
                    // Such addresses are valid for a while only.
                    if (e.status !in EXPIRED) throw e
                    place = null
                }
            }
            return this@HuggingFace.open(url, from, to).also { if (it.url.host != HOST_NAME) place = it.url.toString() }
        }
    }

    /** Follows redirects itself, so that the token goes to Hugging Face alone and not to the servers with the files. */
    private fun open(url: String, from: Long = 0, to: Long? = null, token: String? = account.token): HttpURLConnection {
        var address = URL(url)
        repeat(MAX_REDIRECTS) {
            if (address.protocol != "https") throw IOException("Not a safe address")
            val connection = address.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            // The default names the phone.
            connection.setRequestProperty("User-Agent", "LocalWits")
            if (token != null && address.host == HOST_NAME) connection.setRequestProperty("Authorization", "Bearer $token")
            if (from > 0 || to != null) {
                connection.setRequestProperty("Range", "bytes=$from-${to ?: ""}")
                connection.setRequestProperty("Accept-Encoding", "identity")
            }
            val status = connection.responseCode
            if (status in 200..299) return connection
            val target = connection.getHeaderField("Location")
            connection.disconnect()
            if (status !in 300..399 || target == null) throw HubException(status)
            address = URL(address, target)
        }
        throw IOException("Too many redirects")
    }

    companion object {
        private const val HOST_NAME = "huggingface.co"
        const val HOST = "https://$HOST_NAME"
        private const val MAX_REDIRECTS = 5
        private val EXPIRED = setOf(400, 401, 403, 404, 410)
        private const val GGUF_PAGE = 20
        private const val MAX_PAGES = 30
        private val NEXT_PAGE = Regex("""<([^>]+)>;\s*rel="next"""")
        private val json = Json { ignoreUnknownKeys = true }

        /** Files for other chips, for browsers and for other systems. */
        private val FOR_OTHERS = Regex(
            "tensor|qualcomm|snapdragon|sm\\d{4}|qcs\\d|mediatek|mt\\d{4}|exynos|intel|npu|core_?ai|[-_.]web\\b|[-_](ios|macos|ane)\\b",
            RegexOption.IGNORE_CASE,
        )

        fun fileUrl(repo: String, revision: String, path: String): String {
            val encoded = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            return "$HOST/$repo/resolve/$revision/$encoded"
        }

        fun isUsable(path: String) = path.endsWith(".litertlm", ignoreCase = true) && !FOR_OTHERS.containsMatchIn(path)

        internal fun parseModels(text: String): List<HubModel> = decode<List<ModelAnswer>>(text).mapNotNull { answer ->
            val files = answer.siblings.map { it.rfilename }.filter(::isUsable)
            if (files.isEmpty() || answer.sha == null) return@mapNotNull null
            HubModel(
                id = answer.id,
                sha = answer.sha,
                downloads = answer.downloads,
                likes = answer.likes,
                needsLogin = answer.gated != null && answer.gated.booleanOrNull != false, // false, "auto" or "manual"
                tags = answer.tags,
                task = answer.pipeline_tag,
                updated = answer.lastModified.orEmpty(),
                files = files,
            )
        }

        internal fun parseFiles(text: String, format: ModelFormat = ModelFormat.LITERT): HubDetails {
            val files = decode<ModelAnswer>(text).siblings
                .mapNotNull { file -> file.size?.let { HubFile(file.rfilename, it, file.lfs?.sha256) } }
                .sortedBy { it.sizeBytes }
            if (format == ModelFormat.LITERT) return HubDetails(files.filter { isUsable(it.path) })
            val (projectors, models) = files
                .filter { isGguf(it.path) }
                .partition { it.path.contains("mmproj", ignoreCase = true) }
            return HubDetails(models, projectors = projectors, complete = true)
        }

        /** Whether this is a whole GGUF model or a vision part, and no helper. */
        fun isGguf(path: String): Boolean = path.endsWith(".gguf", ignoreCase = true) && !NOT_A_MODEL.containsMatchIn(path)

        internal fun ggufUrl(filter: HubFilter, word: String?): String {
            fun encode(text: String) = URLEncoder.encode(text, "UTF-8")
            val search = listOfNotNull(filter.query.ifBlank { null }, filter.family?.label, word).joinToString(" ")
            val sort = when (filter.sort) {
                HubSort.DOWNLOADS -> "downloads"
                HubSort.LIKES -> "likes"
                HubSort.UPDATED -> "lastModified"
            }
            return buildString {
                append("$HOST/api/models?filter=gguf&sort=$sort&limit=$GGUF_PAGE")
                if (search.isNotEmpty()) append("&search=${encode(search)}")
                filter.licence?.let { append("&filter=${encode("license:$it")}") }
                if (filter.sees) append("&pipeline_tag=image-text-to-text")
                if (filter.noLogin) append("&gated=false")
                for (field in listOf("gguf", "tags", "downloads", "likes", "gated", "lastModified", "pipeline_tag", "sha")) append("&expand=$field")
            }
        }

        internal fun parseGguf(text: String): List<HubModel> = decode<List<ModelAnswer>>(text).mapNotNull { answer ->
            // Some pages describe a helper that lies beside the model.
            val gguf = answer.gguf?.takeIf { it.architecture !in HELPERS }
            val template = gguf?.chat_template.orEmpty()
            HubModel(
                id = answer.id,
                sha = answer.sha ?: return@mapNotNull null,
                downloads = answer.downloads,
                likes = answer.likes,
                needsLogin = answer.gated != null && answer.gated.booleanOrNull != false,
                tags = answer.tags,
                task = answer.pipeline_tag,
                updated = answer.lastModified.orEmpty(),
                format = ModelFormat.GGUF,
                facts = FileFacts(
                    chats = !NO_CHAT.containsMatchIn(gguf?.architecture ?: answer.id.substringAfter('/')),
                    thinks = "enable_thinking" in template || "<think>" in template || "reasoning_effort" in template,
                    usesTools = TOOLS.containsMatchIn(template),
                ),
                architecture = gguf?.architecture,
                contextLength = gguf?.context_length?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                statedParameters = gguf?.total?.takeIf { it > 0 },
                chatTemplate = gguf?.chat_template,
            )
        }

        /** Parts of split models, drafting helpers and patches, which are no models of their own. */
        private val NOT_A_MODEL = Regex("""-\d{5}-of-\d{5}|imatrix|(^|/)(mtp|dflash|dspark|draft|eagle\d?)[-_/]|[-_]lora[-_.]""", RegexOption.IGNORE_CASE)
        private val HELPERS = setOf("clip", "dflash")
        private val NO_CHAT = Regex("bert|clip|encoder|embed|whisper|wavtokenizer|flux|^sd", RegexOption.IGNORE_CASE)
        private val TOOLS = Regex("""\btools\b""")

        private inline fun <reified T> decode(text: String): T = try {
            json.decodeFromString(text)
        } catch (e: SerializationException) {
            throw IOException("Hugging Face sent something unexpected", e)
        }
    }
}

@Suppress("PropertyName")
@Serializable
private class ModelAnswer(
    val id: String,
    val sha: String? = null,
    val downloads: Long = 0,
    val likes: Long = 0,
    val gated: JsonPrimitive? = null,
    val tags: List<String> = emptyList(),
    val pipeline_tag: String? = null,
    val lastModified: String? = null,
    val siblings: List<FileAnswer> = emptyList(),
    val gguf: GgufAnswer? = null,
)

@Suppress("PropertyName")
@Serializable
private class GgufAnswer(
    val architecture: String? = null,
    val chat_template: String? = null,
    val context_length: Long? = null,
    /** The number of parameters. */
    val total: Long? = null,
)

@Serializable
private class UserAnswer(val name: String)

@Serializable
private class FileAnswer(val rfilename: String, val size: Long? = null, val lfs: LfsAnswer? = null)

@Serializable
private class LfsAnswer(val sha256: String? = null)
