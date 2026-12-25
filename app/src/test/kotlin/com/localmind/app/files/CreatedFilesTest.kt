package com.localmind.app.files

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.localmind.app.chat.readOffice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CreatedFilesTest {
    private val letter = """
        # Trip plan & budget

        We leave on **3 March** and *maybe* come back <soon>.
        Bring `passport.pdf`.

        ## To do

        1. Book the train
        2. Pack
           - shoes
           - hat

        Then again:

        1. Relax

        | Day | Place |
        |---|---|
        | 1 | Luxor |
        | 2 | A \| B |

        ---

        ```
        a < b
          c
        ```

        ## خطة الرحلة

        نسافر يوم **الثلاثاء** إلى أسوان.
    """.trimIndent()

    private val budget = """
        # Costs
        Item,Price,Date,Code,Share
        "Train, first class","1,250.50",2027-03-03,0123,12.5%
        Hotel,900,2027-03-04,A-1,
        Total,=SUM(B2:B3),,,

        # Costs
        | Name | Paid |
        |---|---|
        | Mona | yes |
    """.trimIndent()

    private fun bytes(write: (ByteArrayOutputStream) -> Unit) = ByteArrayOutputStream().also(write).toByteArray()

    /** With CREATED_DIR, the files are kept, so that office programs can open them. */
    private fun keep(name: String, bytes: ByteArray) = bytes.also { System.getenv("CREATED_DIR")?.let { File(it, name).writeBytes(bytes) } }

    @Test
    fun `a Word document has everything that was written`() {
        val text = readOffice(keep("letter.docx", bytes { writeWord(letter, it) }).inputStream())!!
        assertTrue(text, text.startsWith("# Trip plan & budget\nWe leave on 3 March and maybe come back <soon>. Bring passport.pdf.\n## To do\nBook the train\nPack\nshoes\nhat\n"))
        assertTrue("Day\tPlace\n1\tLuxor\n2\tA | B\n" in text)
        assertTrue("a < b\n  c\n" in text)
        assertTrue("نسافر يوم الثلاثاء إلى أسوان." in text)
        assertFalse("**" in text)
    }

    @Test
    fun `a spreadsheet has numbers, dates and formulas`() {
        val text = readOffice(keep("budget.xlsx", bytes { writeExcel(budget, it) }).inputStream())!!
        assertTrue(text, "[Sheet Costs]\nRow 1:\tItem\tPrice\tDate\tCode\tShare\nRow 2:\tTrain, first class\t1250.5\t2027-03-03\t0123\t0.125\n" in text)
        assertTrue("the same name is not taken twice", "[Sheet Costs 2]\nRow 1:\tName\tPaid\nRow 2:\tMona\tyes\n" in text)
    }

    @Test
    fun `lists keep their numbers and levels`() {
        val items = blocksOf(letter).filterIsInstance<Block.Item>()
        assertEquals(listOf(1, 2, null, null, 1), items.map { it.number })
        assertEquals(listOf(0, 0, 1, 1, 0), items.map { it.level })
        assertFalse(items[0].list == items[4].list)
    }

    @Test
    fun `a presentation has a slide for each heading and goes on when one is full`() {
        val rows = (1..25).joinToString("\n") { "| Stop $it | ${it * 10} pounds |" }
        val deck = """
            # Club & plans
            Spring 2027

            ## Slide 2: What we do
            - **Reading** on Monday
              - bring a <book>
            - Chess

            1. Come
            2. Play

            ## Costs
            Per stop:

            | Place | Price |
            |---|---|
            ROWS

            ## خطة النادي
            - نلتقي يوم **الثلاثاء**

            ## Story
            LONG

            ---

            ```
            a < b
              c
            ```

            ## Steps
            STEPS

            ## Thanks
        """.trimIndent().replace("ROWS", rows).replace("STEPS", (1..15).joinToString("\n") { "$it. Step number $it" }).replace("LONG", "One long sentence after another. ".repeat(60).trim())
        assertEquals(listOf("Club & plans", "What we do", "Costs", "خطة النادي", "Story", "", "Steps", "Thanks"), slidesOf(deck).map { it.title.text() })
        val text = readOffice(keep("club.pptx", bytes { writeSlides(deck, it) }).inputStream())!!
        assertTrue(text, "[Slide 1]\nClub & plans\nSpring 2027\n" in text)
        assertTrue(text, "What we do\nReading on Monday\nbring a <book>\nChess\nCome\nPlay\n" in text)
        assertTrue(text, (1..25).all { "Stop $it" in text && "${it * 10} pounds" in text })
        assertTrue("the first row is repeated", Regex("Place").findAll(text).count() >= 2)
        assertEquals("nothing of a long text is lost", 60, Regex("sentence").findAll(text).count())
        assertTrue("نلتقي يوم الثلاثاء" in text && "a < b" in text)
    }

    @Test
    fun `text that only looks like marks stays`() {
        assertEquals("2 * 3 * 4 and snake_case_name", runsOf("2 * 3 * 4 and snake_case_name").text())
        assertEquals("a, b", runsOf("**a**, *b*").text())
        assertEquals(listOf("A", "Z", "AA", "AB", "BA"), listOf(0, 25, 26, 27, 52).map(::columnName))
        assertEquals("a&amp;b", xml("a&b\u0001"))
        assertEquals(listOf(listOf("a;b", "2,5"), listOf("say \"hi\"", "")), csv("\"a;b\";2,5\n\"say \"\"hi\"\"\";"))
    }
}
