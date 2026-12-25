package com.localmind.app.chat

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The files were made by LibreOffice. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class OfficeFilesTest {
    private fun read(name: String) = javaClass.getResourceAsStream("/files/$name")!!.use(::readOffice)!!

    @Test
    fun `answers come from the right place of a real file`() {
        val expected = listOf(
            Triple("report.docx", "How many people work at the bakery in Tanta?", "Annual report" to "23 people"),
            Triple("report.docx", "What was the income in 2026?", "Income" to "4,310,000"),
            Triple("report.docx", "When does the branch in Alexandria open?", "Plans" to "May 2027"),
            Triple("report.docx", "أين الفرع الجديد؟", "Plans" to "الإسكندرية"),
            Triple("stock.xlsx", "What does the copper kettle cost?", "Sheet stock" to "349.99"),
            Triple("club.pptx", "How much is the fee?", "Slide 3" to "150 pounds"),
            Triple("club.pptx", "When is the spring market?", "Slide 2" to "17 April"),
        )
        for ((file, question, answer) in expected) {
            // Every place is a part of its own here, as in a long document.
            val parts = Regex("(?m)^(?=\\[|#)").split(read(file)).filter { it.isNotBlank() }.flatMap { DocumentSearch(it).parts }
            val found = DocumentSearch(parts.joinToString("") { it.text.padEnd(900) }).find(question).first()
            assertTrue("$file, $question: ${found.placed}", answer.second in found.text)
            assertTrue("$file, $question: ${found.placed}", answer.first in found.place || "[${answer.first}]" in found.text || "# ${answer.first}" in found.text)
        }
    }

    @Test
    fun `sheets keep their rows, numbers and dates`() {
        val text = read("stock.xlsx")
        assertTrue(text, text.startsWith("[Sheet stock]\nRow 1:\tItem\tPrice\tBought on\tIn stock\n"))
        assertTrue("Row 18:\tCopper kettle\t349.99\t2026-11-05\t7\n" in text)
        assertEquals(28, columnOf("AB12"))
    }

    @Test
    fun `tables in Word stay tables`() {
        assertTrue(read("report.docx"), "Tanta\t2,900,000\nMansoura\t1,410,000\n" in read("report.docx"))
    }

    @Test
    fun `other ZIP files are refused`() {
        val zip = ByteArrayOutputStream().also { bytes -> ZipOutputStream(bytes).use { it.putNextEntry(ZipEntry("photo.xml")) } }.toByteArray()
        assertNull(readOffice(zip.inputStream()))
    }

    @Test
    fun `recognized text has no hidden marks`() = assertEquals("فاتورة 5\nTotal\n\nEnd", tidy("\u200Fفاتورة\u200E 5 \n Total\n\n\n\nEnd\u000C\n"))

    @Test
    fun `the note about Arabic numbers comes with Arabic only`() {
        assertTrue(ARABIC_NOTE in recognitionNote("المبلغ ١٢٥٠ جنيه والضريبة"))
        assertTrue(ARABIC_NOTE !in recognitionNote("Total 318 euros, س"))
    }

    @Test
    fun `misread Arabic numbers are left out and others stay`() = assertEquals(
        "المجموع [unreadable number] جنيه\n[unreadable number]\nالسعر 1250 جنيه, 14.02.2027",
        withoutArabicNumbers("المجموع \u0661570 جنيه\n\u0660\u0660\u06601000.0199\nالسعر 1250 جنيه, 14.02.2027"),
    )

    @Test
    fun `parts know their page`() {
        val pages = (1..30).joinToString("\n\n") { "[Page $it]\n" + "Text about topic number$it. ".repeat(70) }
        val part = DocumentSearch(pages).find("number17").first()
        assertEquals("Page 17", part.place)
        assertTrue(part.placed.startsWith("(Page 17)") || part.text.trimStart().startsWith("[Page 17]"))
    }
}
