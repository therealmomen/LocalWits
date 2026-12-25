package com.localmind.skills

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SkillTest {
    @Test
    fun `a skill of Edge Gallery is understood`() {
        val skill = parseSkill(
            "my-skill",
            "---\nname: my-skill\ndescription: \"Does: \\\"things\\\"\"\nmetadata:\n  require-secret: true\n  require-secret-description: >\n    Get a key\n    from there.\n  homepage: https://example.com\n---\n\n# Title\n\nCall `run_js`.\n---\nEnd\n",
        )
        assertEquals("Does: \"things\"", skill.description)
        assertTrue(skill.needsSecret)
        assertEquals("Get a key from there.", skill.secretDescription)
        assertEquals("https://example.com", skill.homepage)
        assertEquals("# Title\n\nCall `run_js`.\n---\nEnd", skill.instructions)
    }

    @Test
    fun `a workflow has steps, a time and a rhythm`() {
        val text = "---\nname: brief\ndescription: A brief\nworkflow: true\nrepeat: daily\nat: 07:30\n---\n# Brief\n\nText\n\n1. Read {input}.\n   Slowly.\n2) Write it.\n\nEnd"
        val skill = parseSkill("brief", text)
        assertEquals(listOf("Read the news. Slowly.", "Write it."), skill.steps("the news"))
        assertEquals(1_440L, skill.repeatMinutes)
        assertEquals("07:30", skill.at)
        assertTrue(parseSkill("a", text.replace("workflow: true", "")).steps("x").isEmpty())
        for ((good, bad) in listOf("daily" to "often", "07:30" to "25:00", "1. Read" to "- Read", "daily" to "0")) {
            assertThrows(SkillException::class.java) { parseSkill("a", text.replace(good, bad).let { if (bad == "- Read") it.replace("2) ", "") else it }) }
        }
        val example = parseSkill("compare", File("src/main/assets/skills/compare/SKILL.md").readText())
        assertEquals(4, example.steps("tea and coffee").size)
        assertTrue("tea and coffee" in example.steps("tea and coffee")[0])
    }

    @Test
    fun `long descriptions may go over several lines`() =
        assertEquals("One two three", parseSkill("a", "---\nname: a\ndescription: One\n  two\n  three\n---\nx").description)

    @Test
    fun `files that are no skill are refused`() {
        for (text in listOf("", "# Hello", "---\nname: a\n", "---\nname: a\n---\nNo description")) {
            assertThrows(SkillException::class.java) { parseSkill("a", text) }
        }
    }

    @Test
    fun `paths stay within the skill`() {
        assertEquals("scripts/a.js", cleanPath("/scripts/./b/../a.js?x=1"))
        assertNull(cleanPath("../other/SKILL.md"))
        assertNull(cleanPath("scripts/../../x"))
        assertNull(cleanPath("/"))
    }

    @Test
    fun `addresses of GitHub lead to the files`() {
        val raw = "https://raw.githubusercontent.com/google/gallery/main/skills/x/"
        assertEquals(raw, skillAddress("https://github.com/google/gallery/tree/main/skills/x"))
        assertEquals(raw, skillAddress("https://github.com/google/gallery/blob/main/skills/x/SKILL.md"))
        assertEquals("https://a.b/c/", skillAddress(" https://a.b/c/SKILL.md "))
        assertNull(skillAddress("http://a.b/c"))
        assertNull(skillAddress("not an address"))
    }

    @Test
    fun `the files of a skill are found`() {
        assertEquals(listOf("scripts/index.html", "scripts/hash.html", "hash.html"), filesIn("SKILL.md", "Run `hash.html` from https://x.y"))
        val inPage = filesIn("scripts/index.html", """<script src="lib/a.js"></script><img src='../assets/b.png'><script src="https://x.y/z.js">""")
        assertTrue(inPage.toString(), inPage.containsAll(listOf("scripts/lib/a.js", "assets/b.png")))
        assertTrue(inPage.none { "z.js" in it })
    }

    @Test
    fun `results of scripts are read`() {
        val skill = Skill("s", "s", "", "")
        assertEquals("5", readResult(skill, """{"result":5}""").text)
        assertEquals("plain", readResult(skill, "plain").text)
        assertEquals("AAA", readResult(skill, """{"image":{"base64":"data:image/png;base64,AAA"}}""").image)
        val page = readResult(skill, """{"result":"ok","webview":{"url":"ui.html?x=1","aspectRatio":1.5}}""")
        assertEquals("https://s.skill.invalid/assets/ui.html?x=1", page.page)
        assertEquals(1.5f, page.pageRatio)
        assertEquals("no", assertThrows(SkillException::class.java) { readResult(skill, """{"error":"no"}""") }.message)
    }

    @Test
    fun `the skills of the app are complete`() {
        val folders = File("src/main/assets/skills").listFiles().orEmpty()
        assertTrue(folders.size >= 5)
        for (folder in folders) {
            val skill = parseSkill(folder.name, File(folder, "SKILL.md").readText())
            assertEquals(folder.name, skill.name)
            if ("run_js" in skill.instructions) assertTrue(folder.name, File(folder, "scripts/index.html").exists())
        }
    }

    @Test
    fun `all skills of the app can be read`() {
        val folders = java.io.File("src/main/assets/skills").listFiles { file -> file.isDirectory }.orEmpty()
        assertEquals(9, folders.size)
        for (folder in folders) {
            val skill = parseSkill(folder.name, folder.resolve("SKILL.md").readText(), builtIn = true)
            assertEquals(folder.name, skill.name)
            // Models with a short context see only this much of it.
            assertEquals(skill.id, true, skill.description.length <= 110 && skill.instructions.isNotEmpty())
        }
    }
}
