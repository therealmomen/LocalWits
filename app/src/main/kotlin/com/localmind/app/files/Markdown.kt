package com.localmind.app.files

/** A piece of text with one look. */
internal data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

internal sealed interface Block {
    data class Heading(val level: Int, val runs: List<Run>) : Block
    data class Paragraph(val runs: List<Run>) : Block
    /** [number] is null for a bullet. [list] tells which items belong together. */
    data class Item(val level: Int, val number: Int?, val list: Int, val runs: List<Run>) : Block
    data class Table(val rows: List<List<List<Run>>>) : Block
    data class Code(val text: String) : Block
    data object Line : Block
}

/** The parts of Markdown that documents need. Whatever is not understood stays as text, so nothing gets lost. */
internal fun blocksOf(markdown: String): List<Block> {
    val blocks = mutableListOf<Block>()
    val lines = markdown.replace("\r\n", "\n").lines()
    val paragraph = mutableListOf<String>()
    var list = 0
    var inList = false
    fun endParagraph() {
        if (paragraph.isNotEmpty()) blocks += Block.Paragraph(runsOf(paragraph.joinToString(" ")))
        paragraph.clear()
    }
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val text = line.trim()
        val heading = HEADING.matchEntire(text)
        val item = ITEM.matchEntire(line)
        when {
            text.startsWith("```") -> {
                endParagraph()
                val code = lines.drop(i + 1).takeWhile { !it.trim().startsWith("```") }
                blocks += Block.Code(code.joinToString("\n"))
                i += code.size + 1
            }
            text.isEmpty() -> endParagraph()
            heading != null -> {
                endParagraph()
                blocks += Block.Heading(heading.groupValues[1].length, runsOf(heading.groupValues[2]))
            }
            RULE.matches(text) -> {
                endParagraph()
                blocks += Block.Line
            }
            '|' in text && TABLE_LINE.matches(lines.getOrNull(i + 1).orEmpty().trim()) -> {
                endParagraph()
                val rows = listOf(text) + lines.drop(i + 2).map { it.trim() }.takeWhile { '|' in it && it.isNotEmpty() }
                val cells = rows.map(::cellsOf)
                val columns = cells.maxOf { it.size }
                blocks += Block.Table(cells.map { row -> List(columns) { runsOf(row.getOrNull(it).orEmpty()) } })
                i += rows.size
            }
            item != null -> {
                endParagraph()
                if (!inList) list++
                val (space, mark, rest) = item.destructured
                blocks += Block.Item((space.replace("\t", "    ").length / 2).coerceAtMost(4), mark.dropLast(1).toIntOrNull(), list, runsOf(rest))
            }
            else -> paragraph += text
        }
        inList = item != null || inList && text.isEmpty()
        i++
    }
    endParagraph()
    return blocks
}

private val HEADING = Regex("(#{1,6})\\s+(.*?)\\s*#*")
private val ITEM = Regex("^(\\s*)([-*+•]|\\d{1,3}[.)])\\s+(.*)$")
private val RULE = Regex("(-{3,}|\\*{3,}|_{3,})")
private val TABLE_LINE = Regex("\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?")

internal fun cellsOf(row: String): List<String> =
    row.trim().removePrefix("|").removeSuffix("|").split(Regex("(?<!\\\\)\\|")).map { it.replace("\\|", "|").trim() }

private val MARKS = Regex("`([^`]+)`|\\*\\*\\*(.+?)\\*\\*\\*|\\*\\*(.+?)\\*\\*|__(.+?)__|(?<![\\w*])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![\\w*])|(?<!\\w)_(?!\\s)(.+?)(?<!\\s)_(?!\\w)|\\[([^]]+)]\\(([^)\\s]+)\\)")

internal fun runsOf(text: String): List<Run> {
    val runs = mutableListOf<Run>()
    var at = 0
    for (mark in MARKS.findAll(text)) {
        if (mark.range.first > at) runs += Run(text.substring(at, mark.range.first))
        val (code, both, bold, bold2, italic, italic2, label, link) = mark.destructured
        runs += when {
            code.isNotEmpty() -> Run(code, code = true)
            both.isNotEmpty() -> Run(both, bold = true, italic = true)
            bold.isNotEmpty() || bold2.isNotEmpty() -> Run(bold + bold2, bold = true)
            italic.isNotEmpty() || italic2.isNotEmpty() -> Run(italic + italic2, italic = true)
            else -> Run(if (label == link) link else "$label ($link)")
        }
        at = mark.range.last + 1
    }
    if (at < text.length) runs += Run(text.substring(at))
    return runs.ifEmpty { listOf(Run("")) }
}

/** Whether a text is written from right to left. */
internal fun isRightToLeft(text: String): Boolean {
    for (c in text) when (Character.getDirectionality(c)) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
        Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
        else -> Unit
    }
    return false
}

internal fun List<Run>.text() = joinToString("") { it.text }

/** The sheets of a spreadsheet, written as CSV or as a Markdown table. A line such as "# Costs" begins a new sheet with this name. */
internal fun sheetsOf(source: String): List<Pair<String, List<List<String>>>> {
    val sheets = mutableListOf<Pair<String, MutableList<String>>>()
    for (line in source.replace("\r\n", "\n").lines()) {
        val name = Regex("#{1,6}\\s+(.+)").matchEntire(line.trim())?.groupValues?.get(1)
        if (name != null) sheets += name to mutableListOf() else {
            if (sheets.isEmpty()) sheets += "" to mutableListOf()
            sheets.last().second += line
        }
    }
    return sheets.map { (name, lines) ->
        val text = lines.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.filterNot { it.trim().startsWith("```") }
        name to if (text.size > 1 && TABLE_LINE.matches(text[1].trim()) && '|' in text[0]) (text.take(1) + text.drop(2)).map(::cellsOf) else csv(text.joinToString("\n"))
    }.filter { it.second.isNotEmpty() }
}

/** With the separator that the first line has most of. */
internal fun csv(text: String): List<List<String>> {
    if (text.isBlank()) return emptyList()
    val first = text.lineSequence().first().replace(Regex("\"[^\"]*\""), "")
    val separator = listOf(';', '\t', ',').maxBy { mark -> first.count { it == mark } }
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
            c == '"' && (quoted || cell.isBlank()) -> { quoted = !quoted; if (quoted) cell.clear() }
            quoted -> cell.append(c)
            c == separator -> { row += cell.toString().trim(); cell.clear() }
            c == '\n' -> { row += cell.toString().trim(); cell.clear(); rows += row; row = mutableListOf() }
            else -> cell.append(c)
        }
        i++
    }
    row += cell.toString().trim()
    rows += row
    return rows.filter { cells -> cells.any { it.isNotEmpty() } }
}
