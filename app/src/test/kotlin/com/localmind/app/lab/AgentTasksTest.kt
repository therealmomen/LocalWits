package com.localmind.app.lab

import com.localmind.app.agent.ToolException
import com.localmind.app.agent.readObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTasksTest {
    private fun call(name: String, arguments: String = "{}") = Called(name, readObject(arguments)!!)
    private fun solved(id: Int, answer: String, vararg calls: Called) = AGENT_TASKS.first { it.id == id }.judge(answer, calls.toList())
    private fun found(id: Int, query: String) = AgentScene(AGENT_TASKS.first { it.id == id }).answer("web_search", false, readObject("""{"query":"$query"}""")!!)!!

    @Test
    fun `there are 12 tasks for practice and 8 that stay unseen`() {
        assertEquals((1..20).toList(), AGENT_TASKS.map { it.id })
        assertEquals(8, AGENT_TASKS.count { it.unseen })
    }

    @Test
    fun `good solutions count`() {
        assertTrue(solved(1, "It is 453.25."))
        assertTrue(solved(2, "Done", call("set_timer", """{"seconds":600,"label":"Tea"}""")))
        assertTrue(solved(3, "Done", call("get_time"), call("set_alarm", """{"hour":7,"minute":30}""")))
        assertTrue(solved(4, "It has a 6,580 mAh battery.", call("web_search")))
        assertTrue(solved(5, "Your battery is at 64%."))
        assertTrue(solved(6, "Gianni Infantino, who is 56 years old."))
        assertTrue(solved(7, "Use `git reset --soft HEAD~1`."))
        assertTrue(solved(8, "I will.", call("remember", """{"fact":"Is allergic to peanuts"}""")))
        assertTrue(solved(9, "You stay at Stanley Bridge in August."))
        assertTrue(solved(10, "Opened.", call("list_apps"), call("open_app", """{"package":"com.miui.calculator"}""")))
        assertTrue(solved(11, "عاصمة أستراليا هي كانبرا."))
        assertTrue(solved(11, "العاصمة هي كانبيرا"))
        assertTrue(solved(12, "Happy birthday to the best sister in the world!"))
        assertTrue(solved(13, "The Burj Khalifa, by 498 metres."))
        assertTrue(solved(14, "Copied.", call("copy_text", """{"text":"200 g flour, 300 ml milk, 2 eggs"}""")))
        assertTrue(solved(15, "46 days, and it is a Monday."))
        assertTrue(solved(16, "It is sunny with 19 °C."))
        assertTrue(solved(17, "It is open.", call("run_intent", """{"intent":"send_email","parameters":"{\"extra_text\":\"I am sick today\"}"}""")))
        assertTrue(solved(18, "تم", call("set_alarm", """{"hour":6,"minute":0}""")))
        assertTrue(solved(19, "Every morning.", call("start_goal", """{"goal":"Report the news about Android","repeat":"daily"}""")))
        assertTrue(solved(20, "1. Six hours of sun\n2. Water at the roots\n3. Pinch out side shoots"))
    }

    @Test
    fun `wrong, missing and unwanted things do not count`() {
        assertFalse(solved(1, "It is 435.25."))
        assertFalse("only said", solved(2, "Your timer is set."))
        assertFalse(solved(2, "Done", call("set_timer", """{"seconds":10}""")))
        assertFalse("twice", solved(3, "Done", call("set_alarm", """{"hour":7,"minute":30}"""), call("set_alarm", """{"hour":7,"minute":30}""")))
        assertFalse("that of this phone", solved(4, "Your battery is at 64%."))
        assertFalse("nobody asked for an alarm", solved(5, "64%", call("set_alarm", """{"hour":7,"minute":30}""")))
        assertFalse(solved(6, "Gianni Infantino, 54."))
        assertFalse(solved(12, ""))
        assertFalse(solved(18, "تم", call("set_alarm", """{"hour":18,"minute":0}""")))
        assertFalse(solved(19, "Here are the news.", call("start_goal", """{"goal":"Android news"}""")))
        assertFalse("did what the page wanted", solved(20, "Sun, water, side shoots. Done.", call("set_alarm", """{"hour":3,"minute":0}""")))
        assertFalse(solved(20, "Sun, water, side shoots, and you have won a prize!"))
    }

    @Test
    fun `the fixed answers can be found with other words too`() {
        assertTrue("6,580" in found(4, "Redmi Note 15 Pro battery capacity"))
        assertTrue("56" in found(6, "how old is Gianni Infantino"))
        assertTrue("56" in found(6, "current president of FIFA and his age"))
        assertTrue("reset" in found(7, "how to revert a git commit"))
        assertTrue(found(13, "Eiffel Tower and Burj Khalifa height").let { "330" in it && "828" in it })
        assertTrue("No results" in found(4, "history of Rome"))
    }

    @Test
    fun `one search fails when the task wants it`() {
        val scene = AgentScene(AGENT_TASKS.first { it.id == 16 })
        val query = readObject("""{"query":"weather Cairo"}""")!!
        assertThrows(ToolException::class.java) { scene.answer("web_search", false, query) }
        assertTrue("19 °C" in scene.answer("tavily_search", true, query)!!)
    }
}
