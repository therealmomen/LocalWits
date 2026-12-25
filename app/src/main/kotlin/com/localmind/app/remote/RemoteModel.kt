package com.localmind.app.remote

import com.localmind.data.model.InstalledModel
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI
import java.net.URISyntaxException

/** A model on another computer. It is kept as a small file among the models, so that it can be used like one. */
@Serializable
data class RemoteModel(
    /** Of the key in the SecretStore. */
    val id: String,
    /** The address of the API, up to `/v1`. */
    val url: String,
    val model: String,
    val contextSize: Int = 8192,
    val sees: Boolean = false,
    val tools: Boolean = true,
    /** The key in the SecretStore that all models of a server share. Older models have one of their own. */
    val sharedKey: String? = null,
    /** In US dollars for one token, when the service told. */
    val promptPrice: Double? = null,
    val replyPrice: Double? = null,
) {
    /** The name of the service, or of the computer. */
    val service: String get() = Provider.entries.find { it.url == url }?.label ?: runCatching { URI(url).host }.getOrNull() ?: url

    val secret get() = sharedKey ?: "remote:$id"

    fun toJson() = Json.encodeToString(this)

    companion object {
        fun sharedKey(url: String) = "api:$url"

        const val EXTENSION = "remote"
        private val json = Json { ignoreUnknownKeys = true }

        fun read(file: File): RemoteModel? = try {
            json.decodeFromString<RemoteModel>(file.readText())
        } catch (_: SerializationException) {
            null
        } catch (_: java.io.IOException) {
            null
        }
    }
}

/** Whether this model runs at a service or on another computer. */
val InstalledModel.isRemote: Boolean get() = fileName.endsWith(".${RemoteModel.EXTENSION}")

/** The address of an API as the user means it; most leave out `/v1`. Null for anything that is not an address. */
internal fun apiAddress(text: String): String? {
    val trimmed = text.trim().trimEnd('/').removeSuffix("/chat/completions").removeSuffix("/models")
    val uri = try {
        URI(trimmed)
    } catch (_: URISyntaxException) {
        return null
    }
    if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrEmpty()) return null
    return if (uri.path.isNullOrEmpty()) "$trimmed/v1" else trimmed
}
