package com.localmind.app.code

import android.content.Context
import com.localmind.app.R
import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.ShellService
import com.localmind.app.agent.ToolException
import com.localmind.app.agent.ToolOutput
import com.localmind.app.agent.number
import com.localmind.app.agent.parameters
import com.localmind.app.agent.runProcess
import com.localmind.app.agent.text
import com.localmind.data.chat.ToolPage
import com.localmind.engine.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** Messages that begin like this only bring a plan. */
internal const val PLAN = "/plan "

private class CodeTool(
    name: String, override val title: String, description: String, parameters: String, override val harmless: Boolean = false,
    private val trust: (JsonObject) -> String = { "" }, private val action: suspend (JsonObject) -> ToolOutput,
) : AgentTool {
    override val key = KEY + name
    override val spec = ToolSpec(name, description, parameters)
    override fun keyFor(arguments: JsonObject) = key + trust(arguments)
    override suspend fun run(arguments: JsonObject) = action(arguments)

    companion object {
        const val KEY = "code/"
    }
}

/** What the user trusts when they always allow a command: its program, or only this very line when it does more than one thing or looks outside of the project. */
internal fun trustedPart(command: String): String {
    val line = command.trim()
    // Programs that can run others or delete are no harmless beginnings.
    val program = line.substringBefore(' ')
    return if (line.any { it in ";|&`$><\n(" } || ".." in line || " /" in line || " ~" in line || program in setOf("rm", "sh", "find", "xargs", "env", "awk", "mv", "dd")) line else program
}

/** The tools for one reply in [project]. Before the first change, the files are kept for "undo". */
internal fun codeTools(context: Context, projects: Projects, project: Project): List<AgentTool> {
    var kept: Boolean? = null
    suspend fun change(work: () -> String): String = withContext(Dispatchers.IO) {
        if (kept == null) kept = projects.keep(project)
        work()
    }
    // Trust in one project is no trust in all of them.
    val here: (JsonObject) -> String = { "@${project.id}" }
    val path = Triple("path", "string", "Path in the project, for example src/main.js")
    fun text(id: Int) = context.getString(id)
    return listOf(
        CodeTool(
            "list_files", text(R.string.tool_list_files), "List the files of the project, or of one of its folders.",
            parameters(Triple("path?", "string", "A folder. Leave out for the whole project.")), harmless = true,
        ) { ToolOutput(withContext(Dispatchers.IO) { project.files.list(it.text("path")) }) },
        CodeTool(
            "read_file", text(R.string.tool_read_file), "Read a text file of the project. Every line begins with its number, which is no part of the file.",
            parameters(path, Triple("from_line?", "integer", "Normally 1"), Triple("lines?", "integer", "How many, normally 400")), harmless = true,
        ) {
            ToolOutput(withContext(Dispatchers.IO) { project.files.read(it.text("path"), (it.number("from_line") ?: 1).toInt().coerceAtLeast(1), (it.number("lines") ?: 400).toInt().coerceIn(1, 2_000)) })
        },
        CodeTool(
            "search_files", text(R.string.tool_search_files), "Find lines in the files of the project.",
            parameters(Triple("pattern", "string", "Text or regular expression"), Triple("path?", "string", "Only in this folder or file")), harmless = true,
        ) { ToolOutput(withContext(Dispatchers.IO) { project.files.search(it.text("pattern"), it.text("path")) }) },
        CodeTool(
            "edit_file", text(R.string.tool_edit_file), "Change a part of a file: old_text is replaced by new_text. Read the file first. old_text has to be exact and to fit only one place.",
            parameters(path, Triple("old_text", "string", "The lines to replace, without line numbers"), Triple("new_text", "string", "What takes their place"), Triple("all?", "boolean", "Replace it everywhere in the file")),
            trust = here,
        ) { ToolOutput(change { project.files.edit(it.text("path"), it.text("old_text"), it.text("new_text"), it.text("all") == "true") }) },
        CodeTool(
            "write_file", text(R.string.tool_write_file), "Create a file, or replace all of its content. Use edit_file for small changes.",
            parameters(path, Triple("content", "string", "The complete content of the file")), trust = here,
        ) { ToolOutput(change { project.files.write(it.text("path"), it.text("content")) }) },
        CodeTool(
            "run_code", text(R.string.tool_run_code),
            "Run an HTML page or a JavaScript file of the project in a browser. Returns the console, errors and the text on the page, and shows the page to the user. Use it to test what you wrote.",
            parameters(path, Triple("seconds?", "integer", "How long to watch after loading, normally 2, at most 30")), trust = here,
        ) {
            val file = it.text("path")
            if (!ProjectWebClient.canRun(file)) throw ToolException("Only HTML and JavaScript run on this phone")
            if (!project.files.file(file).isFile) project.files.text(file) // tells what is wrong
            val result = runCode(context, project, file, (it.number("seconds") ?: 2).toInt().coerceIn(1, 30))
            ToolOutput(result, page = if (file.endsWith("js")) null else ToolPage(PROJECT_PAGE + project.id, ProjectWebClient.address(project, file), 3 / 4f))
        },
        CodeTool(
            "run_command", text(R.string.tool_run_command),
            "Run a command in the folder of the project, in the shell of Android. There are ls, cat, grep, sed, awk, find, diff, mv, rm, tar and the like, but no git, node, python or compilers.",
            parameters(Triple("command", "string", ""), Triple("timeout_seconds?", "integer", "At most 300, normally 30")),
            trust = { "/" + trustedPart(it.text("command")) },
        ) {
            val seconds = (it.number("timeout_seconds") ?: 30).toInt().coerceIn(1, 300)
            change { "" }
            val (code, output) = runInterruptible(Dispatchers.IO) { runProcess(it.text("command"), project.folder, seconds) }
            when (code) {
                0 -> ToolOutput(output.trimEnd().ifEmpty { "Done, without any output" })
                ShellService.TIMED_OUT -> throw ToolException("The command took longer than $seconds seconds and was ended. Output: $output")
                else -> throw ToolException("Exit code $code: ${output.trimEnd()}")
            }
        },
    )
}

/** Marks a [ToolPage] of a project. The id of the project follows. */
internal const val PROJECT_PAGE = "project:"

/** What the model has to know to work in [project], with at most [room] characters of the rules of the project. */
internal fun codeInstructions(project: Project, planning: Boolean, room: Int): String = buildString {
    append("You are a coding agent on this Android phone and work in the project \"${project.name}\" in the folder ${project.files.root.path}. Paths are relative to it.\n")
    if (planning) {
        append("Now only make a plan: look at the files that matter, then say step by step what you would change and why. Change nothing yet.")
    } else {
        append(
            "Do the work with your tools instead of showing code in your answer. Look at a file before you change it, and follow its style. " +
                "Make small changes with edit_file. Test pages and scripts with run_code, read the errors, and repair them until it works. " +
                "Go on until the task is done. Then say briefly what you changed. " +
                "This phone runs HTML, CSS and JavaScript. Write other languages when asked, and say that they cannot be run here.",
        )
    }
    val top = project.folder.listFiles().orEmpty().filter { it.name !in ProjectFiles.SKIPPED }.sortedBy { it.name }.take(40)
    append("\n\nIn the project folder: " + if (top.isEmpty()) "nothing yet" else top.joinToString { if (it.isDirectory) "${it.name}/" else it.name })
    val rules = listOf("AGENTS.md", "CLAUDE.md").map { java.io.File(project.folder, it) }.firstOrNull { it.isFile && it.length() < 200_000 }
    if (rules != null) append("\n\nRules of this project, from ${rules.name}:\n" + rules.readText().take(room))
}
