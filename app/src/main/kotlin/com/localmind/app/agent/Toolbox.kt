package com.localmind.app.agent

import com.localmind.data.agent.AgentSettings
import com.localmind.data.agent.Autonomy
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Takes the place of the user's settings and of what the tools do, so that agents can be measured without changing anything. */
interface Stage {
    val settings: AgentSettings
    val today: LocalDate

    /** Others than [TOOL_INSTRUCTIONS], to find out which ones work best. */
    val instructions: String? get() = null
    fun play(name: String, tool: AgentTool): AgentTool
}

/** All tools that a model may use at the moment. */
@Singleton
class Toolbox @Inject constructor(
    private val settings: SettingsRepository,
    private val app: AppTools,
    private val phone: PhoneTools,
    private val personal: PersonalTools,
    private val servers: McpServers,
    private val skills: SkillTools,
    private val own: OwnTools,
    private val troubleshoot: TroubleshootTool,
) {
    /** Only set while agents are tested. */
    @Volatile
    var stage: Stage? = null

    suspend fun agentSettings(): AgentSettings = stage?.settings ?: settings.agent.first()

    val appTools: List<AgentTool> get() = app.all + own.all + troubleshoot
    val phoneTools: List<AgentTool> get() = phone.all

    /**
     * By the names that the model knows them by. A [private] chat has no access to what the app knows about the user. A model
     * that works [alone] cannot start goals. The names of the [first] tools are not changed.
     */
    suspend fun tools(chatId: Long? = null, private: Boolean = false, alone: Boolean = false, first: List<AgentTool> = emptyList(), cloud: Boolean = false): Map<String, AgentTool> {
        val options = settings.options.first()
        val privacy = options.privacy
        val searchable = options.search.any && !(cloud && privacy.cloudWithoutMemory)
        // Without the memory, a model of a service cannot change it either.
        val current = agentSettings().let { if (cloud && privacy.cloudWithoutMemory) it.copy(useMemory = false) else it }
        val own = if (stage != null || cloud && privacy.cloudWithoutMemory) emptyList() else personal.tools(current.personal)
        val builtIn = app.all + own + if (current.shizuku) phone.all else emptyList()
        val allowed = current.withoutWeb(privacy.localOnly)
        val all = named(first + (builtIn + this.own.tools(current, chatId, private && stage == null, alone, cloud, searchable) + troubleshoot).filter { it.key !in allowed.disabledTools } + skills.tools(allowed) + servers.tools())
        return stage?.let { stage -> all.mapValues { (name, tool) -> stage.play(name, tool) } } ?: all
    }

    /** What the model has to know about its tools. Without [withSkills], skills are not mentioned. */
    suspend fun instructions(withSkills: Boolean, contextSize: Int, withOwn: Boolean = false): String =
        listOf((stage?.instructions ?: TOOL_INSTRUCTIONS) + (if (withOwn) OWN_INSTRUCTIONS else "") + facts() + today(), if (withSkills) skills.instructions(agentSettings().withoutWeb(settings.options.first().privacy.localOnly), if (contextSize > 4_096) 300 else 80) else "").filter { it.isNotEmpty() }.joinToString("\n\n")

    /** How far the model may trust its memory. */
    suspend fun facts(): String =
        if (AppTools.WEB_SEARCH in agentSettings().withoutWeb(settings.options.first().privacy.localOnly).disabledTools) FACTS_WITHOUT_WEB else FACTS

    /** Without the time, so that the engine does not have to read everything again with each message. */
    fun today() = " Today is ${(stage?.today ?: LocalDate.now()).format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH))}."

    fun mayRunAtOnce(tool: AgentTool, arguments: JsonObject, settings: AgentSettings) =
        stage != null || !tool.alwaysAsk && (settings.mayRunAtOnce(tool.keyFor(arguments)) || tool.harmless && settings.autonomy != Autonomy.ASK)
}

/** Small models say that they know nothing about the user, instead of looking. */
private const val OWN_INSTRUCTIONS = " When the user asks about their own life, plans, notes or what they said before, look with $SEARCH_MY_DATA before you say that you do not know."

private fun AgentSettings.withoutWeb(localOnly: Boolean) = if (localOnly) copy(disabledTools = disabledTools + AppTools.WEB_SEARCH + AppTools.READ_PAGE) else this

/** Tools of different servers may have the same name; the later ones get a number. */
internal fun named(tools: List<AgentTool>): Map<String, AgentTool> {
    val result = linkedMapOf<String, AgentTool>()
    for (tool in tools) {
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) tool.spec.name else "${tool.spec.name.take(60)}_$it" }.first { it !in result }
        result[name] = tool
    }
    return result
}
