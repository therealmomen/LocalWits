package com.localmind.app.agent

import android.content.Context
import com.localmind.app.R
import com.localmind.app.problems.Diagnostics
import com.localmind.app.problems.Repairs
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.ToolSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

const val TROUBLESHOOT = "fix_localwits"

/** The permission to change something, apart from that to read what is wrong. */
const val TROUBLESHOOT_CHANGE = "$TROUBLESHOOT/change"

/** Lets a model find out what is wrong with the app it runs in, and repair some of it. */
@Singleton
class TroubleshootTool @Inject constructor(
    @ApplicationContext context: Context,
    private val diagnostics: Diagnostics,
    private val repairs: Repairs,
    private val settings: SettingsRepository,
) : AgentTool {
    override val key = TROUBLESHOOT
    override val title: String = context.getString(R.string.tool_troubleshoot)
    override val spec = ToolSpec(
        TROUBLESHOOT, "Find and repair problems of LocalWits, the app that you run in. Begin with read_problems. Then change only what the problem calls for, and tell the user what you did.",
        """{"type":"object","properties":{"action":{"type":"string","enum":["read_problems","set","reload_model","reconnect_servers"]},""" +
            """"setting":{"type":"string","description":"For set, for example contextSize, processor, threads, temperature or maxTokens"},""" +
            """"value":{"type":"string","description":"For set. default takes the change back."}},"required":["action"]}""",
    )

    override fun keyFor(arguments: JsonObject) = if (arguments.text("action") == READ) key else TROUBLESHOOT_CHANGE

    override suspend fun run(arguments: JsonObject): ToolOutput {
        val action = arguments.text("action")
        if (action != READ && TROUBLESHOOT_CHANGE in settings.agent.first().disabledTools) {
            throw ToolException("The user does not allow changes. Tell them what they could change themselves.")
        }
        return ToolOutput(
            when (action) {
                READ -> diagnostics.report(withLog = false)
                "set" -> repairs.set(arguments.text("setting"), arguments.text("value"))
                "reload_model" -> repairs.reloadModel()
                "reconnect_servers" -> repairs.reconnectServers()
                else -> throw ToolException("There is no action \"$action\"")
            },
        )
    }

    private companion object {
        const val READ = "read_problems"
    }
}
