package com.localmind.app.agent

import android.content.Intent
import android.net.Uri
import com.localmind.data.SecretStore
import com.localmind.data.agent.AgentSettings
import com.localmind.data.chat.ToolPage
import com.localmind.engine.ToolSpec
import com.localmind.skills.Skill
import com.localmind.skills.SkillException
import com.localmind.skills.SkillRunner
import com.localmind.skills.SkillStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** The tools that a model needs for skills. They have the names that skills of Edge Gallery expect. */
@Singleton
class SkillTools @Inject constructor(
    private val store: SkillStore,
    private val runner: SkillRunner,
    private val secrets: SecretStore,
    private val app: AppTools,
) {
    /** Models tend to leave out the skill when they run its script right after loading it. */
    @Volatile
    private var lastLoaded: String? = null

    private suspend fun enabled(settings: AgentSettings): List<Skill> {
        if (store.skills.value.isEmpty()) store.refresh()
        return store.skills.first().filter { it.id !in settings.disabledSkills && (it.id != USE_PHONE || settings.shizuku) && (it.id != WEB || AppTools.WEB_SEARCH !in settings.disabledTools) }
    }

    suspend fun instructions(settings: AgentSettings, descriptionLimit: Int): String {
        val skills = enabled(settings)
        if (skills.isEmpty()) return ""
        return "You also have skills. When one fits the task, call load_skill with its name first and follow what it says.\n" +
            skills.joinToString("\n") { "- ${it.id}: ${it.description.take(descriptionLimit)}" }
    }

    suspend fun tools(settings: AgentSettings): List<AgentTool> {
        val skills = enabled(settings)
        if (skills.isEmpty()) return emptyList()
        return listOf(
            BuiltInTool(
                "load_skill", "Load a skill", "Get the instructions of a skill. Call this before you use a skill.",
                parameters(Triple("skill", "string", "Name of the skill")), harmless = true,
            ) { arguments ->
                val skill = find(arguments.text("skill"), skills)
                lastLoaded = skill.id
                skill.instructions
            },
            RunScript(skills),
            BuiltInTool(
                "run_intent", "Open a message", "Open an email or text message for the user to send.",
                parameters(Triple("intent", "string", "send_email or send_sms"), Triple("parameters", "string", "JSON string with the fields that the skill names")),
            ) { openMessage(it.text("intent"), readObject(it.text("parameters")) ?: throw ToolException("parameters has to be a JSON object")) },
        )
    }

    private fun find(name: String, skills: List<Skill>): Skill =
        findTool(name, skills.associateBy { it.id }) ?: findTool(name, skills.associateBy { it.name })
            ?: throw ToolException("There is no skill \"$name\". The skills are: ${skills.joinToString { it.id }}")

    private inner class RunScript(private val skills: List<Skill>) : AgentTool {
        override val key = "run_js"
        override val title = "Script of a skill"
        override val spec = ToolSpec(
            "run_js", "Run a script of a skill, as its instructions say.",
            parameters(
                Triple("skill?", "string", "Name of the skill"), Triple("script?", "string", "Name of the script, normally index.html"),
                Triple("data", "string", "The data for the script, a JSON string"),
            ),
        )

        private fun skillOf(arguments: JsonObject) = find(arguments.text("skill").ifBlank { lastLoaded.orEmpty() }, skills)

        /** Trust in one skill is no trust in all of them. */
        override fun keyFor(arguments: JsonObject) = "run_js/${skillOf(arguments).id}"

        override suspend fun run(arguments: JsonObject): ToolOutput {
            val skill = skillOf(arguments)
            val secret = secrets[skill.secret].orEmpty()
            if (skill.needsSecret && secret.isEmpty()) {
                throw ToolException("The skill ${skill.id} needs a key. The user can enter it on the Agents page, under Skills.")
            }
            val result = try {
                withTimeoutOrNull(SCRIPT_TIMEOUT_MILLIS) { runner.run(skill, arguments.text("script"), arguments.text("data"), secret) }
            } catch (e: SkillException) {
                throw ToolException(e.message.orEmpty())
            } ?: throw ToolException("The script did not finish in time")
            return ToolOutput(result.text, result.image, result.page?.let { ToolPage(skill.id, it, result.pageRatio) })
        }
    }

    private suspend fun openMessage(intent: String, values: JsonObject): String = when (intent) {
        "send_email" -> app.show(
            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                .putExtra(Intent.EXTRA_EMAIL, values.text("extra_email").split(',').map { it.trim() }.filter { it.isNotEmpty() }.toTypedArray())
                .putExtra(Intent.EXTRA_SUBJECT, values.text("extra_subject")).putExtra(Intent.EXTRA_TEXT, values.text("extra_text")),
            "The email is open. The user still has to send it.",
        )
        "send_sms" -> app.show(
            Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", values.text("phone_number"), null)).putExtra("sms_body", values.text("sms_body")),
            "The message is open. The user still has to send it.",
        )
        else -> throw ToolException("The intent has to be send_email or send_sms")
    }

    private companion object {
        const val USE_PHONE = "use-phone"
        const val WEB = "web-search"
        const val SCRIPT_TIMEOUT_MILLIS = 90_000L
    }
}
