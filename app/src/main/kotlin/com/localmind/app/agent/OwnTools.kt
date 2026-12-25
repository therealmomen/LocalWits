package com.localmind.app.agent

import com.localmind.data.memory.Memory
import android.content.Context
import com.localmind.app.R
import com.localmind.app.goal.Goals
import com.localmind.data.agent.AgentSettings
import com.localmind.data.search.LocalSearch
import com.localmind.data.search.asText
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.GenerationRequest
import com.localmind.engine.PromptMessage
import com.localmind.engine.ToolSpec
import com.localmind.app.chat.withInstructions
import com.localmind.data.chat.AgentStep
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

const val REMEMBER = "remember"
const val SEARCH_MY_DATA = "search_my_data"

/** Tools for what the app itself keeps: memory, goals, chats and documents. */
@Singleton
class OwnTools @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val goals: Goals,
    private val search: LocalSearch,
    private val memory: Memory,
) {
    private fun memoryTools(ask: Boolean) = listOf(
        BuiltInTool(
            REMEMBER, context.getString(R.string.tool_remember),
            "Remember a lasting fact about the user or their wishes for all later chats. Call this when the user tells you such a fact, tells you that one has changed, or asks you to remember something. Never for passwords.",
            parameters(Triple("fact", "string", "One short sentence that says whom it is about")), harmless = true, once = true, alwaysAsk = ask,
        ) {
            val fact = it.text("fact")
            if (fact.isBlank()) throw ToolException("There is no fact")
            val done = memory.remember(fact)
            listOfNotNull(
                "Remembered",
                done.replaced.takeIf { old -> old.isNotEmpty() }?.let { old -> "It replaces: ${old.joinToString("; ")}" },
                done.similar.takeIf { old -> old.isNotEmpty() }?.let { old -> "Also known: ${old.joinToString("; ")}. Use forget for what is no longer true." },
            ).joinToString(". ")
        },
        BuiltInTool(
            "forget", context.getString(R.string.tool_forget), "Forget what you remember about something.",
            parameters(Triple("words", "string", "Words that the fact contains")), harmless = true, alwaysAsk = ask,
        ) {
            val words = it.text("words")
            if (words.isBlank()) throw ToolException("There are no words")
            val gone = memory.forget(words)
            if (gone.isEmpty()) "Nothing with these words is remembered" else "Forgotten: ${gone.joinToString("; ")}"
        },
    )

    private fun startGoal(cloud: Boolean) = BuiltInTool(
        "start_goal", context.getString(R.string.tool_start_goal),
        "Hand over a larger or repeated task. You then work on it in the background, step by step, and the user gets a notification with the result.",
        parameters(
            Triple("goal", "string", "The complete task, with everything that matters from this chat"),
            Triple("repeat?", "string", "hourly, daily or weekly. Leave out for once."),
            Triple("start_in_minutes?", "integer", "When to begin. Leave out for now."),
        ),
        once = true,
    ) {
        val goal = it.text("goal")
        if (goal.isBlank()) throw ToolException("There is no goal")
        val repeat = when (val word = it.text("repeat").lowercase()) {
            "", "once", "no", "none", "never" -> null
            "hourly" -> 60L
            "daily" -> 24 * 60L
            "weekly" -> 7 * 24 * 60L
            else -> throw ToolException("\"$word\" is not hourly, daily or weekly")
        }
        goals.add(goal, repeat, (it.number("start_in_minutes") ?: 0.0).toLong().coerceIn(0, 60L * 24 * 365), cloud)
        "The goal is saved and begins on its own after this answer. Tell the user that its progress is on the Agents page."
    }

    private fun searchTool(chatId: Long?) = BuiltInTool(
        SEARCH_MY_DATA, context.getString(R.string.tool_search_my_data),
        "Search the user's own documents and earlier chats on this phone. Use it when they ask about something of theirs that is not in this chat.",
        parameters(Triple("words", "string", "The important words, or a few words that say what it is about")),
    ) {
        val words = it.text("words")
        val facts = if (settings.agent.first().useMemory) memory.find(words, RESULTS).joinToString("\n") { fact -> "Remembered about the user: ${fact.text}" } else ""
        listOf(facts, search.find(words, chatId, RESULTS).asText()).filter { text -> text.isNotEmpty() }.joinToString("\n\n").ifEmpty { "Nothing was found" }
    }

    /** For the settings. */
    val all: List<AgentTool> = memoryTools(ask = false) + startGoal(cloud = false) + searchTool(null)

    fun tools(settings: AgentSettings, chatId: Long?, private: Boolean, alone: Boolean, cloud: Boolean, searchable: Boolean = true): List<AgentTool> = buildList {
        if (!private) {
            if (settings.useMemory) addAll(memoryTools(settings.askToRemember))
            if (searchable) add(searchTool(chatId))
        }
        // There could be more and more of them.
        if (!alone) add(startGoal(cloud))
    }

    private companion object {
        const val RESULTS = 5
    }
}

/** The same request in the language itself, which small models follow better. */
private val ANSWER_IN = mapOf(
    "Arabic" to "أجب باللغة العربية فقط.", "Russian" to "Отвечай по-русски.", "Ukrainian" to "Відповідай українською.", "Chinese" to "请用中文回答。", "Japanese" to "日本語で答えてください。",
    "Korean" to "한국어로 대답하세요.", "Hindi" to "हिंदी में उत्तर दें।", "Hebrew" to "ענה בעברית.", "Greek" to "Απάντησε στα ελληνικά.", "Thai" to "ตอบเป็นภาษาไทย",
)

/** The language of a [text] whose letters tell it; null for Latin letters, which many languages share. */
internal fun languageOf(text: String): String? {
    val scripts = text.filter { it.isLetter() }.map { Character.UnicodeScript.of(it.code) }
    val (script, count) = scripts.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return null
    if (count * 2 < scripts.size) return null
    return when (script) {
        Character.UnicodeScript.ARABIC -> "Arabic"
        Character.UnicodeScript.CYRILLIC -> if (text.any { it in "іїєґІЇЄҐ" }) "Ukrainian" else "Russian"
        Character.UnicodeScript.HAN -> "Chinese"
        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> "Japanese"
        Character.UnicodeScript.HANGUL -> "Korean"
        Character.UnicodeScript.DEVANAGARI -> "Hindi"
        Character.UnicodeScript.HEBREW -> "Hebrew"
        Character.UnicodeScript.GREEK -> "Greek"
        Character.UnicodeScript.THAI -> "Thai"
        else -> null
    }
}

/** What the model is told about the user. */
internal fun memoryText(known: Memory.Known): String = if (known.facts.isEmpty()) "" else {
    (if (known.always) "What you remember about the user:\n" else "What you remember about the user and may matter now (search_my_data finds more):\n") + known.facts.joinToString("\n") { "- $it" }
}

/** The next request after [steps]. Models whose template [knowsTools] get them there, the others as text. */
internal fun GenerationRequest.round(steps: List<AgentStep>, specs: List<ToolSpec>, mustCall: Boolean, knowsTools: Boolean, contextSize: Int): GenerationRequest {
    // After results in English, small models go on in English, whatever they were told at the beginning.
    val language = languageOf(messages.lastOrNull { it.role == PromptMessage.Role.USER }?.content.orEmpty())
    val rounds = steps.withRoom(contextSize * 4 / 5).toPrompt().map { if (language != null && it.role == PromptMessage.Role.TOOL) it.copy(content = "${it.content}\n\n[Answer in $language. ${ANSWER_IN[language].orEmpty()}]") else it }
    val all = messages + rounds
    return if (knowsTools) {
        copy(messages = all, tools = specs, mustCallTool = mustCall)
    } else {
        copy(messages = all.withoutToolRoles().withInstructions(if (specs.isEmpty()) "" else toolsAsText(specs, mustCall)))
    }
}
