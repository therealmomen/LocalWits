package com.localmind.app.problems

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/** Something that went wrong. */
@Serializable
data class Problem(val time: Long, val area: String, val message: String, val details: String = "", val times: Int = 1) {
    fun asText(): String = "${timeText(time)} $area" + (if (times > 1) " ($times times)" else "") + ": $message" +
        if (details.isEmpty()) "" else "\n" + details.prependIndent("    ")
}

/**
 * Keeps what goes wrong anywhere in the app, also a crash, so that it can be read and copied later. It stays on the phone.
 * It is no part of the injected classes, because it has to work when nothing else does.
 */
object Problems {
    private const val MOST = 100
    private const val MOST_DETAILS = 3_000
    private const val SAME_MILLIS = 600_000L
    private val _all = MutableStateFlow<List<Problem>>(emptyList())
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "problems").apply { isDaemon = true } }
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var file: File? = null

    /** The newest first. */
    val all: StateFlow<List<Problem>> = _all.asStateFlow()

    /** Reads the problems of earlier times from [target], and catches crashes from now on. */
    fun start(target: File) {
        file = target
        val old = try {
            if (target.exists()) json.decodeFromString<List<Problem>>(target.readText()) else emptyList()
        } catch (_: IOException) {
            emptyList()
        } catch (_: SerializationException) {
            emptyList()
        }
        _all.value = old
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            put("Crash", error.toString(), shortTrace(error))
            save() // at once, because the app is about to end
            before?.uncaughtException(thread, error)
        }
    }

    fun add(area: String, message: String, error: Throwable? = null) {
        put(area, message.ifBlank { error?.javaClass?.simpleName ?: "Unknown error" }, error?.let(::shortTrace).orEmpty())
        writer.execute(::save)
    }

    fun clear() {
        _all.value = emptyList()
        writer.execute(::save)
    }

    private fun put(area: String, message: String, details: String) {
        val new = Problem(System.currentTimeMillis(), area, withoutSecrets(message).take(1_000), withoutSecrets(details).take(MOST_DETAILS).trim())
        _all.update { all ->
            // The same thing again and again must not push out the others.
            val same = all.find { it.area == new.area && it.message == new.message && new.time - it.time < SAME_MILLIS }
            (listOf(if (same == null) new else new.copy(times = same.times + 1)) + (if (same == null) all else all - same)).take(MOST)
        }
    }

    @Synchronized
    private fun save() {
        val target = file ?: return
        try {
            val part = File(target.path + ".new")
            part.writeText(json.encodeToString(_all.value))
            part.renameTo(target)
        } catch (_: IOException) {
            // There is no better place to tell about it.
        }
    }
}

/** The causes of an error, each with the place where it arose and the way through this app. The rest is the same every time. */
internal fun shortTrace(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(6).toList()
    return causes.withIndex().joinToString("\n") { (index, cause) ->
        val places = cause.stackTrace.filterIndexed { i, place -> i < 2 || place.className.startsWith("com.localmind.") }.filterNot { "\$access$" in it.toString() }.take(10)
        (listOf((if (index == 0) "" else "Caused by ") + cause) + places.map { "  at ${it.className.removePrefix("com.localmind.")}.${it.methodName} (${it.fileName}:${it.lineNumber})" }).joinToString("\n")
    }
}

internal fun timeText(time: Long): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(time))

private val secrets = listOf(
    Regex("(?i)(bearer\\s+|basic\\s+)[A-Za-z0-9._~+/=-]{6,}") to "$1[hidden]",
    Regex("\\b(?:hf_|sk-|ghp_|gho_|github_pat_|tvly-|xox[a-z]-)[A-Za-z0-9_-]{6,}") to "[hidden]",
    Regex("(?i)([\\w-]*(?:api[_-]?key|token|secret|password|authorization|code_verifier)[\\w-]*[\"']?\\s*[=:]\\s*[\"']?)(?!\\[hidden]|bearer\\b|basic\\b)[^\\s\"'&,;}]{4,}") to "$1[hidden]",
    // Addresses can carry a key in any of their parts after the question mark, or before the @.
    Regex("(https?://[^\\s\"'?#]+)\\?[^\\s\"'<>)]*") to "$1?[hidden]",
    Regex("(https?://)[^\\s/@\"']+@") to "$1[hidden]@",
    Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]{2,}") to "[email]",
)

/** Reports are made to be sent to others, so nothing in them may open an account. */
internal fun withoutSecrets(text: String): String = secrets.fold(text) { all, (pattern, instead) -> pattern.replace(all, instead) }
