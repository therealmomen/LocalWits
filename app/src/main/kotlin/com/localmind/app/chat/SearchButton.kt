package com.localmind.app.chat

import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.AppTools

/** The hidden "use-search-tool" mark of a message that was sent with the search button: invisible characters before its text. */
internal const val USE_SEARCH_TOOL = "\u2063\u2062\u2063"

/** Without the button, a model in a chat has no way to search. A pasted link can still be read. */
internal fun Map<String, AgentTool>.withoutSearching(conversation: String): Map<String, AgentTool> = filterValues { tool ->
    val ofServer = "/" in tool.key && listOf("search", "tavily").any { it in tool.key.substringAfter('/').lowercase() }
    tool.key != AppTools.WEB_SEARCH && !ofServer && (tool.key != AppTools.READ_PAGE || "http" in conversation)
}
