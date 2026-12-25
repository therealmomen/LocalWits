package com.localmind.app.remote

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Services whose models can be used with a key. They all speak the language of OpenAI's chat API. */
enum class Provider(val label: String, val url: String, /** Where the user gets a key. */ val keyPage: String, /** Other words that people look for. */ val words: String = "") {
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "https://openrouter.ai/settings/keys"),
    GROQ("Groq", "https://api.groq.com/openai/v1", "https://console.groq.com/keys"),
    NVIDIA("NVIDIA NIM", "https://integrate.api.nvidia.com/v1", "https://build.nvidia.com/settings/api-keys", "nemotron"),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "https://aistudio.google.com/apikey", "gemma ai studio"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "https://platform.openai.com/api-keys", "gpt chatgpt codex"),
    ANTHROPIC("Anthropic", "https://api.anthropic.com/v1", "https://platform.claude.com/keys/api-keys", "claude"),
    OPENCODE("OpenCode Zen", "https://opencode.ai/zen/v1", "https://opencode.ai/auth", "open code"),
    CEREBRAS("Cerebras", "https://api.cerebras.ai/v1", "https://cloud.cerebras.ai"),
    MISTRAL("Mistral", "https://api.mistral.ai/v1", "https://console.mistral.ai/api-keys", "devstral codestral"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", "https://platform.deepseek.com/api_keys"),
    XAI("xAI", "https://api.x.ai/v1", "https://console.x.ai", "grok"),
    TOGETHER("Together AI", "https://api.together.xyz/v1", "https://api.together.ai/settings/api-keys", "togetherai"),
    FIREWORKS("Fireworks", "https://api.fireworks.ai/inference/v1", "https://app.fireworks.ai/settings/users/api-keys"),
    HUGGING_FACE("Hugging Face", "https://router.huggingface.co/v1", "https://huggingface.co/settings/tokens", "huggingface hf"),
    SAMBANOVA("SambaNova", "https://api.sambanova.ai/v1", "https://cloud.sambanova.ai/apis"),
    MOONSHOT("Moonshot (Kimi)", "https://api.moonshot.ai/v1", "https://platform.moonshot.ai/console/api-keys", "kimi"),
    ZAI("Z.ai (GLM)", "https://api.z.ai/api/paas/v4", "https://z.ai/manage-apikey/apikey-list", "glm zhipu"),
    OLLAMA("Ollama Cloud", "https://ollama.com/v1", "https://ollama.com/settings/keys"),
    ;

    /** Whether this is what the user looks for. */
    fun matches(search: String): Boolean {
        val about = "$label $url $words".lowercase()
        return search.lowercase().split(' ').all { it in about }
    }
}

/** A model in the list of a server, with what the server tells about it. */
data class RemoteInfo(val id: String, val contextSize: Int? = null, val sees: Boolean = false, val tools: Boolean = true, val free: Boolean = false,
    /** In US dollars for one token. */
    val promptPrice: Double? = null, val replyPrice: Double? = null,
)

/** Every service has its own words for the same things. */
internal fun remoteInfo(model: JsonObject): RemoteInfo? {
    val id = model.text("id") ?: return null
    fun has(list: Any?, word: String) = (list as? JsonArray)?.any { (it as? JsonPrimitive)?.contentOrNull == word }
    val names = listOf("context_length", "context_window", "max_context_length", "max_model_len", "max_input_tokens")
    fun context(of: JsonObject) = names.firstNotNullOfOrNull { of.int(it) }?.takeIf { it > 0 }
    val capabilities = model["capabilities"] as? JsonObject
    val pricing = model["pricing"] as? JsonObject
    // OpenRouter gives the price of one token, Together that of a million. A price below zero means "it depends".
    fun costs(one: String, million: String) = (pricing?.text(one)?.toDoubleOrNull() ?: pricing?.text(million)?.toDoubleOrNull()?.div(1_000_000))?.takeIf { it >= 0 }
    val (promptPrice, replyPrice) = costs("prompt", "input") to costs("completion", "output")
    return RemoteInfo(
        id = id,
        contextSize = context(model) ?: (model["providers"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::context) }?.maxOrNull()
            ?: (model["meta"] as? JsonObject)?.int("n_ctx")?.takeIf { it > 0 }, // llama.cpp
        sees = has((model["architecture"] as? JsonObject)?.get("input_modalities"), "image") ?: (capabilities?.get("vision") as? JsonPrimitive)?.booleanOrNull ?: has(model["capabilities"], "multimodal") ?: false,
        tools = has(model["supported_parameters"], "tools") ?: true,
        free = id.endsWith(":free") || id.endsWith("-free") || promptPrice == 0.0 && replyPrice == 0.0,
        promptPrice = promptPrice, replyPrice = replyPrice,
    )
}

/** llama.cpp tells the abilities of its models in a second list beside the usual one. */
internal fun modelsIn(answer: JsonObject): List<JsonElement> {
    val abilities = (answer["models"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().associate { it.text("name") to it["capabilities"] }
    return (answer["data"] as? JsonArray).orEmpty().map { model ->
        val more = (model as? JsonObject)?.let { abilities[it.text("id")] }
        if (more == null || "capabilities" in model) model else JsonObject(model + ("capabilities" to more))
    }
}
