package com.localmind.data.hub

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonNames

enum class ModelFormat { LITERT, GGUF }

/** A model on Hugging Face, as its page describes it. */
@Serializable
data class HubModel(
    val id: String,
    /** The newest commit. */
    val sha: String,
    val downloads: Long = 0,
    val likes: Long = 0,
    /** Whether the files are only for people who are logged in and have accepted the terms. */
    val needsLogin: Boolean = false,
    val tags: List<String> = emptyList(),
    val task: String? = null,
    /** Like 2026-12-18T20:50:13.000Z. */
    val updated: String = "",
    /** The model files that may run on a phone like this; empty for GGUF, where only a closer look shows them. */
    val files: List<String> = emptyList(),
    val format: ModelFormat = ModelFormat.LITERT,
    /** For GGUF models, whose page tells what is in the file. */
    val facts: FileFacts? = null,
    // The next ones are only told by the pages of GGUF models.
    val architecture: String? = null,
    val contextLength: Int? = null,
    /** How many parameters the page states, see also [parameters]. */
    val statedParameters: Long? = null,
    /** Comes with the search results. It is long, so it is not stored. */
    @Transient val chatTemplate: String? = null,
) {
    /** From the page, or else from the name, where it is rounded. Null when neither tells. */
    val parameters: Long? get() = if (parametersFromPage) statedParameters else named

    /** Some pages count the parameters of a small helper instead. The name gives that away. */
    val parametersFromPage: Boolean get() = statedParameters != null && named.let { it == null || statedParameters >= it / 3 }

    private val named: Long? get() = parametersIn(id.substringAfter('/'))

    /** The models this one was made from. */
    val baseModels: List<String>
        get() = tags.filter { it.startsWith("base_model:") }.map { it.substringAfterLast(':') }.filter { '/' in it }.distinct()

    val author: String get() = id.substringBefore('/')

    /** Without the additions that only tell the format. */
    val name: String get() = id.substringAfter('/').replace(FORMAT, "")

    val licence: String? get() = tags.find { it.startsWith("license:") }?.substringAfter(':')

    /** What the author says with the name and the tags; nobody checks that. */
    val uncensored: Boolean get() = (tags + id).any { UNCENSORED.containsMatchIn(it) }

    val family: Family? get() = Family.entries.find { it.pattern.containsMatchIn(id.substringAfter('/')) }

    private companion object {
        /** Like 0.6B, 270m, E2B or 8x7B. */
        val PARAMETERS = Regex("""(?<![A-Za-z0-9.])(?:(\d+)x)?e?(\d+(?:\.\d+)?)([bm])(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)

        fun parametersIn(name: String): Long? = PARAMETERS.find(name)?.destructured?.let { (times, number, unit) ->
            ((times.toLongOrNull() ?: 1) * number.toDouble() * if (unit.lowercase() == "b") 1e9 else 1e6).toLong()
        }

        val FORMAT = Regex("[-_.](lite-?rt([-_]?lm)?|gguf)$", RegexOption.IGNORE_CASE)
        val UNCENSORED = Regex("uncensored|abliterat|heretic|unfiltered|decensor|unbound", RegexOption.IGNORE_CASE)
    }
}

enum class Family(val label: String, pattern: String) {
    GEMMA("Gemma", "gemma"),
    QWEN("Qwen", "qwen|qwq"),
    LFM("LFM", "lfm"),
    LLAMA("Llama", "llama(?!va)"),
    PHI("Phi", """\bphi[-_ ]?\d"""),
    DEEPSEEK("DeepSeek", "deepseek"),
    GRANITE("Granite", "granite"),
    MISTRAL("Mistral", "mistral|ministral|mixtral"),
    SMOLLM("SmolLM", "smol"),
    MINICPM("MiniCPM", "minicpm"),
    ;

    internal val pattern = Regex(pattern, RegexOption.IGNORE_CASE)
}

/** One file of a model. */
@Serializable
data class HubFile(val path: String, val sizeBytes: Long, val sha256: String? = null) {
    /** As the name tells it, like Q4_K_M or int4. */
    val quantization: String? get() = QUANTIZATION.findAll(path.substringAfterLast('/')).lastOrNull()?.value?.uppercase()?.replace(WEIGHTS, "int$1")

    /** Bits per weight, roughly. */
    val bits: Int? get() = quantization?.let { name -> name.dropWhile { !it.isDigit() }.takeWhile { it.isDigit() }.toIntOrNull() }

    private companion object {
        /** int4 and wi4b32 (weights of 4 bits, in blocks of 32) mean the same here. */
        val WEIGHTS = Regex("""(?:INT|WI)(\d+)(?:B\d+)?""")
        val QUANTIZATION = Regex("""(?<![A-Za-z0-9])(i?q\d{1,2}(_(k|[01])(_(xxs|xs|s|m|l|xl))?|_(xxs|xs|s|m|l))?|t?q[12]_0|int(2|4|8|16)|wi(2|4|8)(b\d+)?|b?f16|f32)(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)
    }
}

enum class ParameterRange(val from: Long, val below: Long) {
    TINY(0, 1_000_000_000),
    SMALL(1_000_000_000, 3_000_000_000),
    MIDDLE(3_000_000_000, 8_000_000_000),
    LARGE(8_000_000_000, Long.MAX_VALUE),
}

/** What is only known after a closer look at a model. */
@Serializable
data class HubDetails(
    val files: List<HubFile>,
    /** Null when the files could not be read, for example because they need a login. */
    val facts: FileFacts? = null,
    /** Vision and audio parts of GGUF models, the smallest first. */
    val projectors: List<HubFile> = emptyList(),
    /** Whether every file was looked at, and not only the first one. */
    val complete: Boolean = false,
    val gguf: Boolean = false,
)

/** What the model file says about itself. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class FileFacts(
    val chats: Boolean,
    val sees: Boolean = false,
    val hears: Boolean = false,
    val thinks: Boolean = false,
    val usesTools: Boolean = false,
    val runsOnGpu: Boolean = false,
    /** Has an MTP drafter, a small second model that makes writing on the graphics processor faster. */
    @JsonNames("guessesAhead") // the name in lists that were stored by older versions
    val speculativeDecoding: Boolean = false,
    /** 0 when the file does not say, null when nobody looked. */
    val contextLength: Int? = null,
)

enum class HubSort { DOWNLOADS, LIKES, UPDATED }

data class HubFilter(
    val format: ModelFormat = ModelFormat.LITERT,
    val query: String = "",
    val sort: HubSort = HubSort.DOWNLOADS,
    val uncensored: Boolean = false,
    val noLogin: Boolean = false,
    val family: Family? = null,
    val licence: String? = null,
    // These need the details.
    val fits: Boolean = false,
    val gpu: Boolean = false,
    val thinks: Boolean = false,
    val sees: Boolean = false,
    val hears: Boolean = false,
    val usesTools: Boolean = false,
    val speculativeDecoding: Boolean = false,
    val maxBytes: Long? = null,
    val parameters: ParameterRange? = null,
    val minContext: Int? = null,
    /** Bits per weight, see [HubFile.bits]. */
    val bits: Int? = null,
) {
    /** Only what Hugging Face itself filters by. Changing the rest needs no new search. */
    val search: HubFilter
        get() = HubFilter(format, query, sort, uncensored, noLogin, family, licence, sees = sees)

    /** Whether a closer look is worth it, by what is known without one. */
    fun mayAccept(model: HubModel): Boolean =
        (parameters == null || model.parameters?.let { it >= parameters.from && it < parameters.below } == true) &&
            (minContext == null || model.format == ModelFormat.LITERT || (model.contextLength ?: 0) >= minContext)

    /** The models worth a closer look, in the order to show them. */
    fun candidates(models: List<HubModel>): List<HubModel> {
        val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
        return models
            .filter { model ->
                val text = "${model.id} ${model.tags.joinToString(" ")}".lowercase()
                words.all { it in text } &&
                    model.task !in OTHER_TASKS &&
                    mayAccept(model) &&
                    (!uncensored || model.uncensored) &&
                    (!noLogin || !model.needsLogin) &&
                    (family == null || model.family == family) &&
                    (licence == null || model.licence == licence)
            }
            .sortedWith(
                when (sort) {
                    HubSort.DOWNLOADS -> compareByDescending { it.downloads }
                    HubSort.LIKES -> compareByDescending { it.likes }
                    HubSort.UPDATED -> compareByDescending { it.updated }
                },
            )
    }

    /** Whether a model with these details is what the user looks for. What nobody knows does not count as a yes. */
    fun accepts(details: HubDetails, maxFittingBytes: Long, model: HubModel? = null): Boolean {
        val facts = details.facts
        if (facts?.chats == false) return false
        val limit = minOf(maxBytes ?: Long.MAX_VALUE, if (fits) maxFittingBytes else Long.MAX_VALUE)
        return details.files.any { it.sizeBytes <= limit && (bits == null || it.bits == bits) } &&
            (minContext == null || (model?.contextLength ?: facts?.contextLength ?: 0) >= minContext) &&
            (!gpu || facts?.runsOnGpu == true) &&
            (!thinks || facts?.thinks == true) &&
            (!sees || facts?.sees == true) &&
            (!hears || facts?.hears == true) &&
            (!usesTools || facts?.usesTools == true) &&
            (!speculativeDecoding || facts?.speculativeDecoding == true)
    }

    private companion object {
        /** These models do not chat. */
        val OTHER_TASKS = setOf(
            "automatic-speech-recognition", "feature-extraction", "text-to-speech", "audio-to-audio", "sentence-similarity",
            "image-feature-extraction", "text-classification", "text-to-image", "text-ranking",
        )
    }
}
