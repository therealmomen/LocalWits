package com.localmind.app.chat

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.zip.ZipInputStream

/** Unpacked, so that a small file cannot fill the memory. */
private const val MAX_UNPACKED = 60_000_000

/** Word, Excel and PowerPoint files are ZIP files with XML in them. Null when this is none of them. */
internal fun readOffice(input: InputStream): String? {
    val files = mutableMapOf<String, ByteArray>()
    var left = MAX_UNPACKED
    ZipInputStream(input).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (!entry.name.endsWith(".xml") && !entry.name.endsWith(".rels") || !NEEDED.containsMatchIn(entry.name)) continue
            val bytes = zip.readUpTo(left + 1)
            left -= bytes.size
            if (left < 0) throw TooLongException()
            files[entry.name] = bytes
        }
    }
    return when {
        "word/document.xml" in files -> readWord(files.getValue("word/document.xml"))
        "xl/workbook.xml" in files -> readExcel(files)
        "ppt/presentation.xml" in files -> readPowerPoint(files)
        else -> null
    }
}

internal class TooLongException : IOException()

private val NEEDED = Regex("^(word/document\\.xml|xl/(workbook|sharedStrings|styles)\\.xml|xl/worksheets/[^/]+\\.xml|(xl|ppt)/_rels/[^/]+\\.rels|ppt/presentation\\.xml|ppt/slides/[^/]+\\.xml)$")

/** Goes through all tags. Their names come without a prefix such as "w:". */
private fun parse(bytes: ByteArray, start: (XmlPullParser) -> Unit, end: (String) -> Unit = {}) {
    val parser = Xml.newPullParser()
    try {
        parser.setInput(ByteArrayInputStream(bytes), null)
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                val name = parser.name
                start(parser)
                // A tag whose text was read has ended already.
                if (parser.eventType == XmlPullParser.END_TAG && parser.name == name) end(name)
            } else if (parser.eventType == XmlPullParser.END_TAG) end(parser.name)
        }
    } catch (e: XmlPullParserException) {
        throw IOException(e)
    }
}

private fun XmlPullParser.value(name: String): String? = (0 until attributeCount).firstOrNull { getAttributeName(it).substringAfter(':') == name }?.let(::getAttributeValue)

private fun readWord(document: ByteArray): String {
    val text = StringBuilder()
    val paragraph = StringBuilder()
    var heading = 0
    var cells = 0 // how deep in tables
    parse(document, start = { tag ->
        when (tag.name) {
            "t" -> paragraph.append(tag.nextText())
            "tab" -> paragraph.append('\t')
            "br" -> paragraph.append('\n')
            // "Heading1", "Heading 1" or "Title"
            "pStyle" -> heading = tag.value("val").orEmpty().let { style -> if (style == "Title") 1 else Regex("(?i)heading ?(\\d)").find(style)?.groupValues?.get(1)?.toInt() ?: 0 }
            "outlineLvl" -> if (heading == 0) heading = (tag.value("val")?.toIntOrNull() ?: 9).let { if (it < 9) it + 1 else 0 }
            "tc" -> cells++
        }
    }, end = { name ->
        when (name) {
            "p" -> {
                if (heading > 0 && paragraph.isNotBlank()) text.append("#".repeat(heading.coerceAtMost(6))).append(' ')
                text.append(paragraph).append(if (cells > 0) ' ' else '\n')
                paragraph.clear()
                heading = 0
            }
            "tc" -> {
                cells--
                if (text.endsWith(' ')) text.setLength(text.length - 1)
                text.append('\t')
            }
            "tr" -> {
                if (text.endsWith('\t')) text.setLength(text.length - 1)
                text.append('\n')
            }
        }
    })
    return text.toString()
}

/** The files that a part refers to, by their ids. */
private fun targets(files: Map<String, ByteArray>, folder: String, part: String): Map<String, String> {
    val result = mutableMapOf<String, String>()
    parse(files["$folder/_rels/$part.rels"] ?: return result, start = { tag ->
        if (tag.name == "Relationship") {
            val target = tag.value("Target").orEmpty()
            result[tag.value("Id").orEmpty()] = if (target.startsWith("/")) target.drop(1) else "$folder/$target"
        }
    })
    return result
}

private fun readExcel(files: Map<String, ByteArray>): String {
    val strings = mutableListOf<String>()
    val string = StringBuilder()
    var phonetic = false
    files["xl/sharedStrings.xml"]?.let { shared ->
        parse(shared, start = { tag ->
            when (tag.name) {
                "rPh" -> phonetic = true // how Japanese is pronounced
                "t" -> if (!phonetic) string.append(tag.nextText())
            }
        }, end = {
            if (it == "rPh") phonetic = false
            if (it == "si") {
                strings += string.toString()
                string.clear()
            }
        })
    }
    val dates = dateStyles(files["xl/styles.xml"])
    val paths = targets(files, "xl", "workbook.xml")
    val sheets = mutableListOf<Pair<String, String>>()
    var since1904 = false
    parse(files.getValue("xl/workbook.xml"), start = { tag ->
        if (tag.name == "sheet") sheets += tag.value("name").orEmpty() to paths[tag.value("id")].orEmpty()
        if (tag.name == "workbookPr") since1904 = tag.value("date1904").let { it == "1" || it == "true" }
    })
    return buildString {
        for ((name, path) in sheets) {
            append("[Sheet $name]\n")
            val row = sortedMapOf<Int, String>()
            var number = 0
            var column = 0
            var type = ""
            var style = 0
            val value = StringBuilder()
            parse(files[path] ?: continue, start = { tag ->
                when (tag.name) {
                    "row" -> number = tag.value("r")?.toIntOrNull() ?: (number + 1)
                    "c" -> {
                        column = tag.value("r")?.let(::columnOf) ?: (column + 1)
                        type = tag.value("t").orEmpty()
                        style = tag.value("s")?.toIntOrNull() ?: 0
                        value.clear()
                    }
                    "v", "t" -> value.append(tag.nextText())
                }
            }, end = { tag ->
                when (tag) {
                    "c" -> {
                        val shown = when (type) {
                            "s" -> strings.getOrNull(value.toString().toIntOrNull() ?: -1).orEmpty()
                            "b" -> if (value.toString() == "1") "TRUE" else "FALSE"
                            "", "n" -> if (style in dates) dateOf(value.toString(), since1904) else numberOf(value.toString())
                            else -> value.toString()
                        }.replace(Regex("\\s+"), " ").trim()
                        if (shown.isNotEmpty()) row[column] = shown
                    }
                    "row" -> {
                        if (row.isNotEmpty()) append("Row $number:\t").append((1..row.lastKey()).joinToString("\t") { row[it].orEmpty() }).append('\n')
                        row.clear()
                        column = 0
                    }
                }
            })
            append('\n')
        }
    }
}

/** "AB12" is in column 28. */
internal fun columnOf(cell: String): Int = cell.takeWhile { it.isLetter() }.uppercase().fold(0) { sum, c -> sum * 26 + (c - 'A' + 1) }

/** Excel keeps 0.1 + 0.2 as 0.30000000000000004. */
private fun numberOf(text: String): String = text.toDoubleOrNull()?.let { com.localmind.app.agent.plainNumber(it) } ?: text

/** The styles that show a number as a date. A date is only a number of days in Excel. */
private fun dateStyles(styles: ByteArray?): Set<Int> {
    if (styles == null) return emptySet()
    val own = mutableSetOf<Int>()
    val dates = mutableSetOf<Int>()
    var inCells = false
    var index = 0
    parse(styles, start = { tag ->
        when (tag.name) {
            "numFmt" -> {
                val code = tag.value("formatCode").orEmpty().replace(Regex("\"[^\"]*\"|\\[[^]]*]|\\\\."), "")
                if (Regex("(?i)[ymdh]").containsMatchIn(code)) tag.value("numFmtId")?.toIntOrNull()?.let { own += it }
            }
            "cellXfs" -> inCells = true
            "xf" -> if (inCells) {
                val format = tag.value("numFmtId")?.toIntOrNull() ?: 0
                if (format in 14..22 || format in 45..47 || format in own) dates += index
                index++
            }
        }
    }, end = { if (it == "cellXfs") inCells = false })
    return dates
}

private fun dateOf(text: String, since1904: Boolean): String {
    val days = text.toDoubleOrNull() ?: return text
    if (days < 0 || days > 2_958_465) return text // later than the year 9999
    val first = if (since1904) LocalDate.of(1904, 1, 1) else LocalDate.of(1899, 12, 30)
    val time: LocalDateTime = first.atStartOfDay().plusSeconds(Math.round(days * 86_400))
    val clock = "%02d:%02d".format(java.util.Locale.ROOT, time.hour, time.minute)
    return if (days < 1) clock else if (time.toLocalTime().toSecondOfDay() == 0) time.toLocalDate().toString() else "${time.toLocalDate()} $clock"
}

private fun readPowerPoint(files: Map<String, ByteArray>): String {
    val paths = targets(files, "ppt", "presentation.xml")
    val slides = mutableListOf<String>()
    parse(files.getValue("ppt/presentation.xml"), start = { tag ->
        // It has two ids: its own, and the one of the file with a prefix.
        if (tag.name == "sldId") (0 until tag.attributeCount).firstNotNullOfOrNull { paths[tag.getAttributeValue(it)] }?.let { slides += it }
    })
    return buildString {
        slides.forEachIndexed { index, path ->
            append("[Slide ${index + 1}]\n")
            val line = StringBuilder()
            parse(files[path] ?: return@forEachIndexed, start = { tag -> if (tag.name == "t") line.append(tag.nextText()) else if (tag.name == "br") line.append(' ') }, end = {
                if (it == "p") {
                    if (line.isNotBlank()) append(line.trim()).append('\n')
                    line.clear()
                }
            })
            append('\n')
        }
    }
}
