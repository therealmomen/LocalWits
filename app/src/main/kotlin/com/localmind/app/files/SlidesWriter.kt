package com.localmind.app.files

import java.io.OutputStream

// All lengths are in EMU, the unit of PowerPoint: 12700 are one point.
private const val WIDTH = 12_192_000
private const val HEIGHT = 6_858_000
private const val LEFT = 640_000
private const val INNER = WIDTH - 2 * LEFT
private const val TOP = 1_600_000
private const val ROOM = 4_750_000
private const val POINT = 12_700

/** What stands below the title of a slide. [height] is an estimate: only the program that opens the file knows the font. */
private sealed interface Piece {
    val height: Int

    data class Words(val runs: List<Run>, val item: Block.Item? = null, val size: Int = 20, override val height: Int) : Piece
    data class Rows(val rows: List<List<List<Run>>>, override val height: Int) : Piece
}

internal data class Slide(val title: List<Run>, val blocks: List<Block>)

/** A new slide begins at each heading of the first two levels and at each line "---". */
internal fun slidesOf(markdown: String): List<Slide> {
    val slides = mutableListOf<Slide>()
    var title = emptyList<Run>()
    var blocks = mutableListOf<Block>()
    fun end() {
        if (title.isNotEmpty() || blocks.isNotEmpty()) slides += Slide(title, blocks)
        title = emptyList()
        blocks = mutableListOf()
    }
    for (block in blocksOf(markdown)) when {
        block is Block.Heading && block.level <= 2 -> {
            end()
            title = withoutNumber(block.runs)
        }
        block == Block.Line -> end()
        // Without a title so far, a smaller heading is one.
        block is Block.Heading && title.isEmpty() && blocks.isEmpty() -> title = withoutNumber(block.runs)
        else -> blocks += block
    }
    end()
    return slides
}

/** Models like to write "Slide 3: Costs". */
private fun withoutNumber(title: List<Run>): List<Run> {
    val first = title.first()
    val rest = first.text.replace(Regex("^(?i:slide|شريحة|الشريحة) ?\\d+ ?[:.–—-] ?"), "")
    return if (rest.isBlank() && title.size == 1) title else listOf(first.copy(text = rest)) + title.drop(1)
}

private fun linesOf(length: Int, size: Int, width: Int = INNER) = (length * size * POINT * 0.52 / width).toInt() + 1

private fun words(runs: List<Run>, item: Block.Item? = null, size: Int = 20): List<Piece> {
    // A paragraph that would fill a slide on its own is cut, after a sentence if possible, or else between two words.
    val most = 700
    val parts = mutableListOf<List<Run>>()
    var part = mutableListOf<Run>()
    var length = 0
    for (run in runs) {
        var rest = run.text
        while (length + rest.length > most) {
            val sentence = Regex("[.!?؟] ").findAll(rest.take(most - length)).lastOrNull()?.range?.last ?: 0
            val cut = (if (sentence > most / 2) sentence else rest.lastIndexOf(' ', most - length)).let { if (it > 0) it + 1 else if (length > 0) 0 else most }
            if (cut > 0) part += run.copy(text = rest.take(cut))
            parts += part
            part = mutableListOf()
            length = 0
            rest = rest.drop(cut)
        }
        if (rest.isNotEmpty()) part += run.copy(text = rest)
        length += rest.length
    }
    if (part.isNotEmpty() || parts.isEmpty()) parts += part
    val space = INNER - (item?.level ?: 0) * 400_000
    return parts.map { Piece.Words(it, item, size, (linesOf(it.text().length, size, space) * size * 1.2 + 8).toInt() * POINT) }
}

private fun heightOf(row: List<List<Run>>): Int = row.maxOf { linesOf(it.text().length, 16, INNER / row.size - 180_000) } * 20 * POINT + 110_000

private fun piecesOf(blocks: List<Block>): List<Piece> = blocks.flatMap { block ->
    when (block) {
        is Block.Heading -> words(block.runs.map { it.copy(bold = true) })
        is Block.Paragraph -> words(block.runs)
        is Block.Item -> words(block.runs, block)
        is Block.Code -> block.text.lines().flatMap { words(listOf(Run(it, code = true)), size = 14) }
        is Block.Table -> listOf(Piece.Rows(block.rows, block.rows.sumOf(::heightOf)))
        Block.Line -> emptyList()
    }
}

/** What fits on one slide each. Of a table that goes on, the first row is repeated. */
private fun pagesOf(pieces: List<Piece>): List<List<Piece>> {
    val pages = mutableListOf(mutableListOf<Piece>())
    var left = ROOM
    fun next() {
        pages += mutableListOf<Piece>()
        left = ROOM
    }
    for (piece in pieces) when (piece) {
        is Piece.Words -> {
            if (piece.height > left && pages.last().isNotEmpty()) next()
            pages.last() += piece
            left -= piece.height
        }
        is Piece.Rows -> {
            val head = piece.rows.first()
            var rest = piece.rows.drop(1)
            do {
                if (heightOf(head) + (rest.firstOrNull()?.let(::heightOf) ?: 0) > left && pages.last().isNotEmpty()) next()
                var room = left - heightOf(head)
                val fitting = rest.takeWhile { row -> heightOf(row).let { room -= it; room >= 0 } }.ifEmpty { rest.take(1) }
                rest = rest.drop(fitting.size)
                val rows = listOf(head) + fitting
                pages.last() += Piece.Rows(rows, rows.sumOf(::heightOf))
                left -= rows.sumOf(::heightOf) + 200_000
            } while (rest.isNotEmpty())
        }
    }
    return pages
}

private fun runs(runs: List<Run>, look: String = "", color: String = "", font: String = "+mn") = runs.joinToString("") { run ->
    val marks = (if (run.bold) " b=\"1\"" else "") + if (run.italic) " i=\"1\"" else ""
    "<a:r><a:rPr$look$marks dirty=\"0\">$color${if (run.code) "<a:latin typeface=\"Courier New\"/><a:cs typeface=\"Courier New\"/>" else "<a:latin typeface=\"$font-lt\"/><a:cs typeface=\"$font-cs\"/>"}</a:rPr><a:t>${xml(run.text)}</a:t></a:r>"
}

private fun paragraph(runs: List<Run>, look: String = "", more: String = "", inside: String = "", centered: Boolean = false): String {
    val direction = if (isRightToLeft(runs.text())) (if (centered) " rtl=\"1\"" else " algn=\"r\" rtl=\"1\"") else ""
    return "<a:p><a:pPr$more$direction>$inside</a:pPr>${runs(runs, look)}</a:p>"
}

private fun place(y: Int, height: Int, tag: String = "a") = "<$tag:xfrm><a:off x=\"$LEFT\" y=\"$y\"/><a:ext cx=\"$INNER\" cy=\"$height\"/></$tag:xfrm>"

/** A field of the layout, filled with [paragraphs]. */
private fun field(id: Int, name: String, kind: String, paragraphs: String, place: String = "") =
    "<p:sp><p:nvSpPr><p:cNvPr id=\"$id\" name=\"$name\"/><p:cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr><p:nvPr><p:ph $kind/></p:nvPr></p:nvSpPr><p:spPr>$place</p:spPr>" +
        "<p:txBody><a:bodyPr><a:normAutofit/></a:bodyPr><a:lstStyle/>$paragraphs</p:txBody></p:sp>"

private fun textBox(id: Int, words: List<Piece.Words>, y: Int, height: Int, first: Boolean): String {
    // The first number of each list here, as it can have begun on the slide before. LibreOffice begins again at every "startAt".
    val starts = mutableMapOf<Pair<Int, Int>, Int>()
    val paragraphs = words.withIndex().joinToString("") { (index, piece) ->
        val item = piece.item
        val space = "<a:spcBef><a:spcPts val=\"${if (piece.size < 20) 0 else 800}\"/></a:spcBef>"
        val goesOn = item != null && words.getOrNull(index - 1)?.item === item
        when {
            item == null || goesOn -> paragraph(piece.runs, " sz=\"${piece.size * 100}\"", " marL=\"${if (item == null) 0 else 360_000 + item.level * 400_000}\" indent=\"0\"", "$space<a:buNone/>")
            else -> paragraph(
                piece.runs, " sz=\"${if (item.level == 0) 2000 else 1800}\"", " marL=\"${360_000 + item.level * 400_000}\" indent=\"-360000\"",
                space + if (item.number == null) "<a:buFont typeface=\"Arial\"/><a:buChar char=\"${if (item.level % 2 == 0) "•" else "–"}\"/>"
                else "<a:buFont typeface=\"+mj-lt\"/><a:buAutoNum type=\"arabicPeriod\"${if (starts.getOrPut(item.list to item.level) { item.number } <= 1) "" else " startAt=\"${item.number.coerceAtLeast(1)}\""}/>",
            )
        }
    }
    return if (first) field(id, "Content", "idx=\"1\"", paragraphs, place(y, height))
    else "<p:sp><p:nvSpPr><p:cNvPr id=\"$id\" name=\"Text $id\"/><p:cNvSpPr txBox=\"1\"/><p:nvPr/></p:nvSpPr><p:spPr>${place(y, height)}<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom><a:noFill/></p:spPr>" +
        "<p:txBody><a:bodyPr wrap=\"square\"><a:normAutofit/></a:bodyPr><a:lstStyle/>$paragraphs</p:txBody></p:sp>"
}

private fun table(id: Int, table: Piece.Rows, y: Int): String {
    val columns = table.rows.first().size
    val rightToLeft = if (isRightToLeft(table.rows.first().joinToString(" ") { it.text() })) " rtl=\"1\"" else ""
    val sides = listOf("lnL", "lnR", "lnT", "lnB").joinToString("") { "<a:$it w=\"9525\"><a:solidFill><a:srgbClr val=\"BFC7D1\"/></a:solidFill></a:$it>" }
    return "<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id=\"$id\" name=\"Table $id\"/><p:cNvGraphicFramePr><a:graphicFrameLocks noGrp=\"1\"/></p:cNvGraphicFramePr><p:nvPr/></p:nvGraphicFramePr>${place(y, table.height, "p")}" +
        "<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/table\"><a:tbl><a:tblPr firstRow=\"1\"$rightToLeft/><a:tblGrid>" + "<a:gridCol w=\"${INNER / columns}\"/>".repeat(columns) + "</a:tblGrid>" +
        table.rows.withIndex().joinToString("") { (index, row) ->
            val head = index == 0
            "<a:tr h=\"${heightOf(row)}\">" + row.joinToString("") { cell ->
                val text = runs(if (head) cell.map { it.copy(bold = true) } else cell, " sz=\"1600\"", if (head) "<a:solidFill><a:schemeClr val=\"bg1\"/></a:solidFill>" else "")
                "<a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr${if (isRightToLeft(cell.text())) " algn=\"r\" rtl=\"1\"" else ""}/>$text</a:p></a:txBody><a:tcPr anchor=\"ctr\">$sides<a:solidFill><a:schemeClr val=\"${if (head) "accent1" else "bg1"}\"/></a:solidFill></a:tcPr></a:tc>"
            } + "</a:tr>"
        } + "</a:tbl></a:graphicData></a:graphic></p:graphicFrame>"
}

private const val SPACES = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:r=\"$OFFICE\" xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""

private fun tree(shapes: String) = "<p:spTree><p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>$shapes</p:spTree>"

private const val OWN_COLORS = "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>"

/** Writes Markdown as a PowerPoint file. */
internal fun writeSlides(markdown: String, out: OutputStream) {
    // Each with whether it shows only a title, large and in the middle.
    val slides = slidesOf(markdown).withIndex().flatMap { (index, slide) ->
        val onlyTitle = slide.title.isNotEmpty() && (slide.blocks.isEmpty() || index == 0 && slide.blocks.size <= 3 && slide.blocks.all { it is Block.Paragraph && it.runs.text().length <= 150 })
        if (onlyTitle) {
            val below = slide.blocks.filterIsInstance<Block.Paragraph>()
            listOf(true to field(2, "Title", "type=\"ctrTitle\"", paragraph(slide.title, centered = true)) + if (below.isEmpty()) "" else field(3, "Subtitle", "type=\"subTitle\" idx=\"1\"", below.joinToString("") { paragraph(it.runs, centered = true) }))
        } else pagesOf(piecesOf(slide.blocks)).map { page ->
            var id = 3
            var y = TOP
            var shapes = if (slide.title.isEmpty()) "" else field(2, "Title", "type=\"title\"", paragraph(slide.title))
            var at = 0
            while (at < page.size) {
                val piece = page[at]
                if (piece is Piece.Rows) {
                    shapes += table(id, piece, y)
                    y += piece.height + 200_000
                    at++
                } else {
                    val words = page.drop(at).takeWhile { it is Piece.Words }.map { it as Piece.Words }
                    at += words.size
                    // The last text may use all that is left.
                    val height = if (at == page.size) (TOP + ROOM - y).coerceAtLeast(words.sumOf { it.height }) else words.sumOf { it.height } + 100_000
                    shapes += textBox(id, words, y, height, first = id == 3)
                    y += height
                }
                id++
            }
            false to shapes
        }
    }
    require(slides.isNotEmpty())

    val parts = slides.indices.map { "ppt/slides/slide${it + 1}.xml" }
    val levels = (1..9).joinToString("") { "<a:lvl${it}pPr marL=\"${it * 360_000}\" indent=\"-360000\"><a:buFont typeface=\"Arial\"/><a:buChar char=\"•\"/><a:defRPr sz=\"${if (it == 1) 2000 else 1800}\"><a:solidFill><a:schemeClr val=\"tx1\"/></a:solidFill><a:latin typeface=\"+mn-lt\"/><a:cs typeface=\"+mn-cs\"/></a:defRPr></a:lvl${it}pPr>" }
    val empty = "<a:p><a:endParaRPr/></a:p>"
    val titleField = field(2, "Title", "type=\"title\"", empty, place(420_000, 960_000)).replace("<a:bodyPr>", "<a:bodyPr anchor=\"ctr\">")
    val master = HEAD + "<p:sldMaster $SPACES><p:cSld><p:bg><p:bgPr><a:solidFill><a:schemeClr val=\"bg1\"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>" +
        tree(titleField + field(3, "Content", "type=\"body\" idx=\"1\"", empty, place(TOP, ROOM))) + "</p:cSld>" +
        "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/>" +
        "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/><p:sldLayoutId id=\"2147483650\" r:id=\"rId2\"/></p:sldLayoutIdLst><p:txStyles><p:titleStyle><a:lvl1pPr><a:buNone/><a:defRPr sz=\"3200\" b=\"1\"><a:solidFill><a:schemeClr val=\"accent1\"/></a:solidFill>" +
        "<a:latin typeface=\"+mj-lt\"/><a:cs typeface=\"+mj-cs\"/></a:defRPr></a:lvl1pPr></p:titleStyle><p:bodyStyle>$levels</p:bodyStyle><p:otherStyle/></p:txStyles></p:sldMaster>"
    fun large(field: String, size: Int, anchor: String) = field.replace("<a:bodyPr>", "<a:bodyPr anchor=\"$anchor\">")
        .replace("<a:lstStyle/>", "<a:lstStyle><a:lvl1pPr marL=\"0\" indent=\"0\" algn=\"ctr\"><a:buNone/><a:defRPr sz=\"$size\"><a:solidFill><a:schemeClr val=\"bg1\"/></a:solidFill></a:defRPr></a:lvl1pPr></a:lstStyle>")
    val titleLayout = HEAD + "<p:sldLayout $SPACES type=\"title\" preserve=\"1\"><p:cSld name=\"Title\"><p:bg><p:bgPr><a:solidFill><a:schemeClr val=\"accent1\"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>" +
        tree(large(field(2, "Title", "type=\"ctrTitle\"", empty, place(1_500_000, 2_000_000)), 4400, "b") + large(field(3, "Subtitle", "type=\"subTitle\" idx=\"1\"", empty, place(3_650_000, 1_600_000)), 2200, "t")) + "</p:cSld>$OWN_COLORS</p:sldLayout>"
    val contentLayout = HEAD + "<p:sldLayout $SPACES type=\"obj\" preserve=\"1\"><p:cSld name=\"Title and content\">" +
        tree(titleField + field(3, "Content", "idx=\"1\"", empty, place(TOP, ROOM))) + "</p:cSld>$OWN_COLORS</p:sldLayout>"
    writeParts(
        out,
        listOf(
            "[Content_Types].xml" to types(
                "ppt/presentation.xml" to "presentationml.presentation.main", "ppt/slideMasters/slideMaster1.xml" to "presentationml.slideMaster", "ppt/slideLayouts/slideLayout1.xml" to "presentationml.slideLayout",
                "ppt/slideLayouts/slideLayout2.xml" to "presentationml.slideLayout", "ppt/theme/theme1.xml" to "theme", *parts.map { it to "presentationml.slide" }.toTypedArray(),
            ),
            "_rels/.rels" to relations("officeDocument" to "ppt/presentation.xml"),
            "ppt/_rels/presentation.xml.rels" to relations("slideMaster" to "slideMasters/slideMaster1.xml", *parts.map { "slide" to it.removePrefix("ppt/") }.toTypedArray(), "theme" to "theme/theme1.xml"),
            "ppt/presentation.xml" to HEAD + "<p:presentation $SPACES><p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst><p:sldIdLst>" +
                slides.indices.joinToString("") { "<p:sldId id=\"${256 + it}\" r:id=\"rId${it + 2}\"/>" } + "</p:sldIdLst><p:sldSz cx=\"$WIDTH\" cy=\"$HEIGHT\"/><p:notesSz cx=\"$HEIGHT\" cy=\"9144000\"/></p:presentation>",
            "ppt/slideMasters/slideMaster1.xml" to master,
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to relations("slideLayout" to "../slideLayouts/slideLayout1.xml", "slideLayout" to "../slideLayouts/slideLayout2.xml", "theme" to "../theme/theme1.xml"),
            "ppt/slideLayouts/slideLayout1.xml" to titleLayout,
            "ppt/slideLayouts/slideLayout2.xml" to contentLayout,
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to relations("slideMaster" to "../slideMasters/slideMaster1.xml"),
            "ppt/slideLayouts/_rels/slideLayout2.xml.rels" to relations("slideMaster" to "../slideMasters/slideMaster1.xml"),
            "ppt/theme/theme1.xml" to THEME,
        ) + slides.withIndex().flatMap { (index, slide) ->
            listOf(
                parts[index] to HEAD + "<p:sld $SPACES><p:cSld>${tree(slide.second)}</p:cSld>$OWN_COLORS</p:sld>",
                "ppt/slides/_rels/slide${index + 1}.xml.rels" to relations("slideLayout" to "../slideLayouts/slideLayout${if (slide.first) 1 else 2}.xml"),
            )
        },
    )
}

/** PowerPoint asks for three of each fill, line and effect. */
private val THEME = run {
    val colors = listOf("dk1" to "1F2933", "lt1" to "FFFFFF", "dk2" to "243B53", "lt2" to "F0F4F8", "accent1" to "24527A", "accent2" to "D9822B", "accent3" to "3E8E7E", "accent4" to "8A5A9E", "accent5" to "C2483F", "accent6" to "7B8794", "hlink" to "2B6CB0", "folHlink" to "6B46C1")
    val fill = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
    val font = "<a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs typeface=\"Arial\"/>"
    HEAD + "<a:theme xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" name=\"LocalWits\"><a:themeElements><a:clrScheme name=\"LocalWits\">" +
        colors.joinToString("") { (name, color) -> "<a:$name><a:srgbClr val=\"$color\"/></a:$name>" } + "</a:clrScheme><a:fontScheme name=\"LocalWits\"><a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme>" +
        "<a:fmtScheme name=\"LocalWits\"><a:fillStyleLst>${fill.repeat(3)}</a:fillStyleLst><a:lnStyleLst>${"<a:ln w=\"9525\">$fill</a:ln>".repeat(3)}</a:lnStyleLst>" +
        "<a:effectStyleLst>${"<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)}</a:effectStyleLst><a:bgFillStyleLst>${fill.repeat(3)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"
}
