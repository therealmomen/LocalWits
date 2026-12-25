package com.localmind.skills

/** Instructions for a task, with scripts if it needs any. In the format of Google AI Edge Gallery. */
data class Skill(
    /** The name of its folder. */
    val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val needsSecret: Boolean = false,
    val secretDescription: String = "",
    val homepage: String? = null,
    /** Part of the app; cannot be deleted. */
    val builtIn: Boolean = false,
    /** Whether its numbered list is a plan, which the app carries out step by step in the background. */
    val isWorkflow: Boolean = false,
    /** Null for once. */
    val repeatMinutes: Long? = null,
    /** The time of its first run, such as 07:30; null for at once. */
    val at: String? = null,
) {
    /** What the app does one after the other. "{input}" stands for what the user has written after the name. */
    fun steps(input: String): List<String> = if (!isWorkflow) emptyList() else {
        val steps = mutableListOf<String>()
        for (line in instructions.lines()) {
            val step = STEP.find(line)
            if (step != null) steps += step.groupValues[1].trim()
            // Lines that are further in belong to the step above.
            else if (steps.isNotEmpty() && line.startsWith("  ") && line.isNotBlank()) steps[steps.size - 1] += " " + line.trim()
        }
        steps.map { it.replace("{input}", input.ifBlank { "(nothing given)" }) }
    }

    /** The name of its secret in the store of the app. */
    val secret get() = "skill:$id"
}

class SkillException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Reads a `SKILL.md`. Throws [SkillException]. */
fun parseSkill(id: String, text: String, builtIn: Boolean = false): Skill {
    val lines = text.removePrefix("\uFEFF").trimStart().lines()
    val end = lines.drop(1).indexOfFirst { it.trimEnd() == "---" } + 1
    if (lines.first().trimEnd() != "---" || end == 0) throw SkillException("SKILL.md has to begin with a block between two lines of ---")
    val head = frontMatter(lines.subList(1, end))
    return Skill(
        id = id,
        name = head["name"].orEmpty().ifBlank { id },
        description = head["description"].orEmpty().ifBlank { throw SkillException("SKILL.md has no description") },
        instructions = lines.drop(end + 1).joinToString("\n").trim(),
        needsSecret = head["require-secret"].toBoolean(),
        secretDescription = head["require-secret-description"].orEmpty(),
        homepage = head["homepage"]?.takeIf { it.startsWith("https://") },
        builtIn = builtIn,
        isWorkflow = head["workflow"].toBoolean(),
        repeatMinutes = head["repeat"]?.lowercase()?.let { word ->
            when (word) {
                "hourly" -> 60L
                "daily" -> 1_440L
                "weekly" -> 10_080L
                else -> word.toLongOrNull()?.takeIf { it > 0 } ?: throw SkillException("repeat has to be hourly, daily, weekly or a number of minutes")
            }
        },
        at = head["at"]?.also { if (!TIME.matches(it)) throw SkillException("at has to be a time such as 07:30") },
    ).also { if (it.isWorkflow && it.steps("").isEmpty()) throw SkillException("A workflow needs a numbered list with its steps") }
}

private val STEP = Regex("""^\d+[.)]\s+(.+)$""")
private val TIME = Regex("""([01]?\d|2[0-3]):[0-5]\d""")

/** The part of YAML that skills use: names with values, also below another name, and long texts over several lines. */
private fun frontMatter(lines: List<String>): Map<String, String> {
    val result = mutableMapOf<String, String>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i++]
        val match = Regex("""^(\s*)([\w-]+):(?:\s+(.*))?$""").find(line) ?: continue
        val indent = match.groupValues[1].length
        val value = match.groupValues[3].trim()
        val more = mutableListOf<String>()
        val isBlock = value.matches(Regex("[|>][+-]?"))
        // Lines that are further in belong to the text, unless they are entries below an empty name.
        if (isBlock || value.isNotEmpty()) {
            while (i < lines.size && (lines[i].isBlank() || lines[i].takeWhile { it == ' ' }.length > indent)) more += lines[i++].trim()
        }
        result[match.groupValues[2]] = when {
            value.startsWith("|") && isBlock -> more.joinToString("\n").trim()
            isBlock -> more.joinToString(" ").trim()
            else -> unquoted((listOf(value) + more).joinToString(" ").trim())
        }
    }
    return result
}

private fun unquoted(text: String): String = when {
    text.length >= 2 && text.first() == '"' && text.last() == '"' -> text.substring(1, text.length - 1).replace("\\\"", "\"").replace("\\n", "\n").replace("\\\\", "\\")
    text.length >= 2 && text.first() == '\'' && text.last() == '\'' -> text.substring(1, text.length - 1).replace("''", "'")
    else -> text.substringBefore(" #").trim()
}
