package com.localmind.app.files

import com.localmind.app.files.Block.Code
import com.localmind.app.files.Block.Heading
import com.localmind.app.files.Block.Item
import com.localmind.app.files.Block.Line
import com.localmind.app.files.Block.Paragraph
import com.localmind.app.files.Block.Table
import java.io.OutputStream
import java.time.DateTimeException
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal const val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
private const val RELATIONS = "http://schemas.openxmlformats.org/package/2006/relationships"
internal const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

/** Characters that XML cannot hold would make the whole file unreadable. */
internal fun xml(text: String): String = buildString {
    for (c in text) when {
        c == '&' -> append("&amp;")
        c == '<' -> append("&lt;")
        c == '>' -> append("&gt;")
        c == '"' -> append("&quot;")
        c == '\t' || c == '\n' || c >= ' ' && c != '\uFFFE' && c != '\uFFFF' -> append(c)
    }
}

internal fun writeParts(out: OutputStream, files: List<Pair<String, String>>) = ZipOutputStream(out).use { zip ->
    for ((name, content) in files) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.encodeToByteArray())
        zip.closeEntry()
    }
}

internal fun types(vararg parts: Pair<String, String>) = HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
    "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
    parts.joinToString("") { (part, type) -> "<Override PartName=\"/$part\" ContentType=\"application/vnd.openxmlformats-officedocument.$type+xml\"/>" } + "</Types>"

internal fun relations(vararg targets: Pair<String, String>) = HEAD + "<Relationships xmlns=\"$RELATIONS\">" +
    targets.withIndex().joinToString("") { (i, it) -> "<Relationship Id=\"rId${i + 1}\" Type=\"$OFFICE/${it.first}\" Target=\"${it.second}\"/>" } + "</Relationships>"

/** Writes Markdown as a Word document. */
internal fun writeWord(markdown: String, out: OutputStream) {
    val blocks = blocksOf(markdown)
    val numbered = blocks.filterIsInstance<Item>().filter { it.number != null }.map { it.list }.distinct()

    fun runs(runs: List<Run>, rightToLeft: Boolean) = runs.joinToString("") { run ->
        val look = (if (run.code) "<w:rFonts w:ascii=\"Courier New\" w:hAnsi=\"Courier New\" w:cs=\"Courier New\"/>" else "") + (if (run.bold) "<w:b/><w:bCs/>" else "") +
            (if (run.italic) "<w:i/><w:iCs/>" else "") + (if (rightToLeft) "<w:rtl/>" else "")
        "<w:r>${if (look.isEmpty()) "" else "<w:rPr>$look</w:rPr>"}<w:t xml:space=\"preserve\">${xml(run.text)}</w:t></w:r>"
    }

    /** The order of these properties is fixed. */
    fun paragraph(runs: List<Run>, style: String = "", numbering: String = "", rest: String = ""): String {
        val rightToLeft = isRightToLeft(runs.text())
        val look = (if (style.isEmpty()) "" else "<w:pStyle w:val=\"$style\"/>") + numbering + rest + if (rightToLeft) "<w:bidi/>" else ""
        return "<w:p>${if (look.isEmpty()) "" else "<w:pPr>$look</w:pPr>"}${runs(runs, rightToLeft)}</w:p>"
    }

    fun table(table: Table): String {
        val columns = table.rows.first().size
        val sides = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { "<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"999999\"/>" }
        val rightToLeft = isRightToLeft(table.rows.first().joinToString(" ") { it.text() })
        return "<w:tbl><w:tblPr>${if (rightToLeft) "<w:bidiVisual/>" else ""}<w:tblW w:w=\"5000\" w:type=\"pct\"/><w:tblBorders>$sides</w:tblBorders></w:tblPr><w:tblGrid>" +
            "<w:gridCol w:w=\"${9000 / columns}\"/>".repeat(columns) + "</w:tblGrid>" +
            table.rows.withIndex().joinToString("") { (index, row) ->
                "<w:tr>" + row.joinToString("") { cell -> "<w:tc><w:tcPr><w:tcW w:w=\"${9000 / columns}\" w:type=\"dxa\"/></w:tcPr>${paragraph(if (index == 0) cell.map { it.copy(bold = true) } else cell, rest = "<w:spacing w:after=\"40\"/>")}</w:tc>" } + "</w:tr>"
            } + "</w:tbl><w:p/>"
    }

    val body = blocks.joinToString("") { block ->
        when (block) {
            is Heading -> paragraph(block.runs, "Heading${block.level.coerceAtMost(4)}")
            is Paragraph -> paragraph(block.runs)
            is Item -> paragraph(block.runs, "ListParagraph", "<w:numPr><w:ilvl w:val=\"${block.level}\"/><w:numId w:val=\"${if (block.number == null) 1 else numbered.indexOf(block.list) + 2}\"/></w:numPr>")
            is Code -> block.text.lines().joinToString("") { paragraph(listOf(Run(it, code = true)), rest = "<w:spacing w:after=\"0\"/>") } + "<w:p/>"
            is Table -> table(block)
            Line -> "<w:p><w:pPr><w:pBdr><w:bottom w:val=\"single\" w:sz=\"6\" w:space=\"1\" w:color=\"999999\"/></w:pBdr></w:pPr></w:p>"
        }
    }
    val space = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
    val sizes = listOf(36, 30, 26, 24)
    val styles = HEAD + "<w:styles $space><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Arial\"/><w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/></w:rPr></w:rPrDefault>" +
        "<w:pPrDefault><w:pPr><w:spacing w:after=\"140\" w:line=\"276\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/></w:style>" +
        sizes.withIndex().joinToString("") { (i, size) ->
            "<w:style w:type=\"paragraph\" w:styleId=\"Heading${i + 1}\"><w:name w:val=\"heading ${i + 1}\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"100\"/><w:outlineLvl w:val=\"$i\"/></w:pPr>" +
                "<w:rPr><w:b/><w:bCs/><w:sz w:val=\"$size\"/><w:szCs w:val=\"$size\"/></w:rPr></w:style>"
        } + "<w:style w:type=\"paragraph\" w:styleId=\"ListParagraph\"><w:name w:val=\"List Paragraph\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:spacing w:after=\"60\"/></w:pPr></w:style></w:styles>"
    fun levels(format: String, mark: (Int) -> String) = (0..4).joinToString("") {
        "<w:lvl w:ilvl=\"$it\"><w:start w:val=\"1\"/><w:numFmt w:val=\"$format\"/><w:lvlText w:val=\"${mark(it)}\"/><w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"${(it + 1) * 500}\" w:hanging=\"360\"/></w:pPr></w:lvl>"
    }
    val numbering = HEAD + "<w:numbering $space><w:abstractNum w:abstractNumId=\"0\"><w:multiLevelType w:val=\"hybridMultilevel\"/>${levels("bullet") { "•" }}</w:abstractNum>" +
        "<w:abstractNum w:abstractNumId=\"1\"><w:multiLevelType w:val=\"hybridMultilevel\"/>${levels("decimal") { "%${it + 1}." }}</w:abstractNum><w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num>" +
        // Each list begins at 1 again.
        numbered.indices.joinToString("") { "<w:num w:numId=\"${it + 2}\"><w:abstractNumId w:val=\"1\"/><w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"1\"/></w:lvlOverride></w:num>" } + "</w:numbering>"
    writeParts(
        out,
        listOf(
            "[Content_Types].xml" to types("word/document.xml" to "wordprocessingml.document.main", "word/styles.xml" to "wordprocessingml.styles", "word/numbering.xml" to "wordprocessingml.numbering"),
            "_rels/.rels" to relations("officeDocument" to "word/document.xml"),
            "word/_rels/document.xml.rels" to relations("styles" to "styles.xml", "numbering" to "numbering.xml"),
            "word/document.xml" to HEAD + "<w:document $space><w:body>$body<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1300\" w:right=\"1300\" w:bottom=\"1300\" w:left=\"1300\" w:header=\"700\" w:footer=\"700\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>",
            "word/styles.xml" to styles,
            "word/numbering.xml" to numbering,
        ),
    )
}

/** Writes CSV or Markdown tables as an Excel file. Numbers, dates and formulas are what they are, not texts. */
internal fun writeExcel(source: String, out: OutputStream) {
    val sheets = sheetsOf(source)
    require(sheets.isNotEmpty())
    val names = mutableListOf<String>()
    for ((index, sheet) in sheets.withIndex()) {
        // Excel refuses these characters, more than 31 of them, and the same name twice.
        val plain = sheet.first.replace(Regex("[\\\\/?*\\[\\]:]"), " ").trim().trim('\'').take(28).ifEmpty { "Sheet${index + 1}" }
        names += generateSequence(1) { it + 1 }.map { if (it == 1) plain else "$plain $it" }.first { name -> names.none { it.equals(name, ignoreCase = true) } }
    }
    val space = "xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\""
    val parts = names.indices.map { "xl/worksheets/sheet${it + 1}.xml" }
    fun cell(text: String, row: Int, column: Int): String {
        val place = columnName(column) + (row + 1)
        val header = if (row == 0) " s=\"1\"" else ""
        val number = NUMBER.matchEntire(text)
        val date = dateNumber(text)
        return when {
            text.isEmpty() -> ""
            row > 0 && text.length > 1 && text.startsWith("=") -> "<c r=\"$place\"><f>${xml(text.drop(1))}</f></c>"
            row > 0 && date != null -> "<c r=\"$place\" s=\"2\"><v>$date</v></c>"
            // "0123" is a code or a phone number and would lose its zero.
            row > 0 && number != null -> text.replace(",", "").let { if (it.endsWith("%")) "<c r=\"$place\" s=\"3\"><v>${it.dropLast(1).toBigDecimal().movePointLeft(2).toPlainString()}</v></c>" else "<c r=\"$place\"><v>$it</v></c>" }
            else -> "<c r=\"$place\" t=\"inlineStr\"$header><is><t xml:space=\"preserve\">${xml(text)}</t></is></c>"
        }
    }
    val files = sheets.map { (_, rows) ->
        val widths = (0 until rows.maxOf { it.size }).map { column -> rows.maxOf { it.getOrNull(column).orEmpty().let { text -> if (text.startsWith("=")) 10 else text.length } }.coerceIn(8, 60) + 2 }
        val rightToLeft = if (isRightToLeft(rows.first().joinToString(" "))) " rightToLeft=\"1\"" else ""
        HEAD + "<worksheet $space><sheetViews><sheetView$rightToLeft workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews><cols>" +
            widths.withIndex().joinToString("") { (i, width) -> "<col min=\"${i + 1}\" max=\"${i + 1}\" width=\"$width\" customWidth=\"1\"/>" } + "</cols><sheetData>" +
            rows.withIndex().joinToString("") { (y, row) -> "<row r=\"${y + 1}\">" + row.withIndex().joinToString("") { (x, text) -> cell(text, y, x) } + "</row>" } + "</sheetData></worksheet>"
    }
    val styles = HEAD + "<styleSheet $space><fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>" +
        "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills><borders count=\"1\"><border/></borders><cellStyleXfs count=\"1\"><xf/></cellStyleXfs>" +
        "<cellXfs count=\"4\"><xf/><xf fontId=\"1\" applyFont=\"1\"/><xf numFmtId=\"14\" applyNumberFormat=\"1\"/><xf numFmtId=\"10\" applyNumberFormat=\"1\"/></cellXfs></styleSheet>"
    writeParts(
        out,
        listOf(
            "[Content_Types].xml" to types("xl/workbook.xml" to "spreadsheetml.sheet.main", "xl/styles.xml" to "spreadsheetml.styles", *parts.map { it to "spreadsheetml.worksheet" }.toTypedArray()),
            "_rels/.rels" to relations("officeDocument" to "xl/workbook.xml"),
            "xl/_rels/workbook.xml.rels" to relations(*parts.map { "worksheet" to it.removePrefix("xl/") }.toTypedArray(), "styles" to "styles.xml"),
            "xl/workbook.xml" to HEAD + "<workbook $space xmlns:r=\"$OFFICE\"><sheets>" + names.withIndex().joinToString("") { (i, name) -> "<sheet name=\"${xml(name)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>" } + "</sheets><calcPr fullCalcOnLoad=\"1\"/></workbook>",
            "xl/styles.xml" to styles,
        ) + parts.zip(files),
    )
}

private val NUMBER = Regex("-?(0|[1-9]\\d{0,14}|[1-9]\\d{0,2}(,\\d{3})+)(\\.\\d+)?%?")

/** 0 is "A", 27 is "AB". */
internal fun columnName(column: Int): String = generateSequence(column) { it / 26 - 1 }.takeWhile { it >= 0 }.map { 'A' + it % 26 }.joinToString("").reversed()

private fun dateNumber(text: String): Long? = if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(text)) null else try {
    ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), LocalDate.parse(text)).takeIf { it > 60 } // before March 1900, Excel counts wrongly
} catch (_: DateTimeException) {
    null
}
