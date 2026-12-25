package com.localmind.app.files

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import java.io.OutputStream

/** Writes Markdown as a PDF of A4 pages. Android itself puts letters together, so Arabic and other scripts are right. */
internal fun writePdf(markdown: String, out: OutputStream) {
    val document = PdfDocument()
    try {
        PdfPages(document).run {
            blocksOf(markdown).forEach(::add)
            finish()
        }
        document.writeTo(out)
    } finally {
        document.close()
    }
}

private class PdfPages(private val document: PdfDocument) {
    private var page = newPage()
    private var y = MARGIN
    private val canvas: Canvas get() = page.canvas

    private fun newPage() = document.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, document.pages.size + 1).create())

    private fun turn() {
        number()
        document.finishPage(page)
        page = newPage()
        y = MARGIN
    }

    fun finish() {
        number()
        document.finishPage(page)
    }

    private fun number() {
        val paint = paint(9f).apply { textAlign = Paint.Align.CENTER; color = Color.GRAY }
        canvas.drawText(page.info.pageNumber.toString(), WIDTH / 2f, HEIGHT - MARGIN / 2f, paint)
    }

    fun add(block: Block) {
        when (block) {
            is Block.Heading -> {
                val layout = layout(block.runs.map { it.copy(bold = true) }, HEADING_SIZES[block.level.coerceIn(1, HEADING_SIZES.size) - 1], TEXT_WIDTH)
                // A heading at the end of a page would be alone.
                if (y > MARGIN) {
                    y += 10
                    if (y + layout.height + 40 > BOTTOM) turn()
                }
                text(layout, MARGIN)
                y += 6
            }
            is Block.Paragraph -> {
                text(layout(block.runs, SIZE, TEXT_WIDTH), MARGIN)
                y += 8
            }
            is Block.Item -> {
                val indent = 18 * (block.level + 1)
                val rightToLeft = isRightToLeft(block.runs.text())
                val body = layout(block.runs, SIZE, TEXT_WIDTH - indent)
                if (y + body.getLineBottom(0) > BOTTOM) turn()
                val mark = block.number?.let { "$it." } ?: "•"
                val paint = paint(SIZE).apply { textAlign = if (rightToLeft) Paint.Align.LEFT else Paint.Align.RIGHT }
                canvas.drawText(mark, if (rightToLeft) WIDTH - MARGIN - indent + 6 else MARGIN + indent - 6, y + body.getLineBaseline(0), paint)
                text(body, if (rightToLeft) MARGIN else MARGIN + indent)
                y += 3
            }
            is Block.Code -> {
                text(layout(listOf(Run(block.text, code = true)), 9.5f, TEXT_WIDTH - 16), MARGIN + 8)
                y += 8
            }
            is Block.Table -> table(block)
            Block.Line -> {
                y += 6
                if (y > BOTTOM) turn()
                canvas.drawLine(MARGIN, y, WIDTH - MARGIN, y, LINE)
                y += 10
            }
        }
    }

    /** Line by line, so that a long paragraph goes on on the next page. */
    private fun text(layout: StaticLayout, x: Float) {
        var line = 0
        while (line < layout.lineCount) {
            val top = layout.getLineTop(line)
            var end = line
            while (end < layout.lineCount && y + layout.getLineBottom(end) - top <= BOTTOM) end++
            if (end == line) {
                if (y > MARGIN) { turn(); continue }
                end = line + 1 // a line that is higher than a page
            }
            val height = layout.getLineTop(end) - top
            canvas.save()
            canvas.translate(x, y - top)
            canvas.clipRect(0, top, layout.width, top + height)
            layout.draw(canvas)
            canvas.restore()
            y += height
            line = end
        }
    }

    private fun table(table: Block.Table) {
        val columns = table.rows.first().size
        // As wide as what is in them, within limits.
        val wanted = (0 until columns).map { column -> table.rows.maxOf { it[column].text().length }.coerceIn(4, 40) }
        val widths = wanted.map { TEXT_WIDTH * it / wanted.sum() }
        val rightToLeft = isRightToLeft(table.rows.first().joinToString(" ") { it.text() })
        for ((index, row) in table.rows.withIndex()) {
            val cells = row.mapIndexed { column, runs -> layout(if (index == 0) runs.map { it.copy(bold = true) } else runs, 10f, (widths[column] - 2 * PADDING).coerceAtLeast(10)) }
            val height = cells.maxOf { it.height } + 2 * PADDING
            if (y + height > BOTTOM && y > MARGIN) turn()
            var x = if (rightToLeft) WIDTH - MARGIN else MARGIN
            for ((column, cell) in cells.withIndex()) {
                val left = if (rightToLeft) x - widths[column] else x
                canvas.drawRect(left, y, left + widths[column], y + height, LINE)
                canvas.save()
                canvas.clipRect(left, y, left + widths[column], minOf(y + height, BOTTOM + 0f))
                canvas.translate(left + PADDING, y + PADDING)
                cell.draw(canvas)
                canvas.restore()
                x = if (rightToLeft) left else left + widths[column]
            }
            y += height
        }
        y += 12
    }

    private fun paint(size: Float) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = Color.BLACK }

    private fun layout(runs: List<Run>, size: Float, width: Int): StaticLayout {
        val text = SpannableStringBuilder()
        for (run in runs) {
            val start = text.length
            text.append(run.text)
            fun mark(span: Any) = text.setSpan(span, start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (run.bold || run.italic) mark(StyleSpan(if (run.bold && run.italic) Typeface.BOLD_ITALIC else if (run.bold) Typeface.BOLD else Typeface.ITALIC))
            if (run.code) {
                mark(TypefaceSpan("monospace"))
                mark(BackgroundColorSpan(0xFFF0F0F0.toInt()))
            }
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint(size), width).setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR).setLineSpacing(0f, 1.25f).setIncludePad(false).build()
    }

    private companion object {
        const val WIDTH = 595
        const val HEIGHT = 842
        const val MARGIN = 56f
        const val BOTTOM = HEIGHT - 64
        const val TEXT_WIDTH = WIDTH - 112
        const val SIZE = 11f
        const val PADDING = 5
        val HEADING_SIZES = listOf(20f, 16f, 13.5f, 12f)
        val LINE = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 0.6f; color = Color.GRAY }
    }
}
