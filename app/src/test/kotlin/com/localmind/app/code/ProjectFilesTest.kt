package com.localmind.app.code

import com.localmind.app.agent.ToolException
import com.localmind.app.agent.runProcess
import com.localmind.app.ui.chat.lineChanges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ProjectFilesTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val root by lazy { folder.newFolder("app") }
    private val files by lazy { ProjectFiles(root) }

    private fun refused(work: () -> Unit) = assertThrows(ToolException::class.java) { work() }.message.orEmpty()

    @Test
    fun `stays inside of the project`() {
        folder.newFile("secret").writeText("s")
        Files.createSymbolicLink(File(root, "link").toPath(), folder.root.toPath())
        for (path in listOf("../secret", "a/../../secret", folder.root.path + "/secret", "link/secret", "../app2/x")) {
            if (!path.startsWith("/")) refused { files.write(path, "x") } else assertTrue(refused { files.text(path) }.isNotEmpty())
        }
        assertEquals("s", File(folder.root, "secret").readText())
        files.write("/src/a.js", "x")
        assertTrue("a path from the root of the project", File(root, "src/a.js").exists())
    }

    @Test
    fun `reads with numbers and in parts`() {
        files.write("a.txt", (1..10).joinToString("\n") { "line $it" })
        assertEquals("3: line 3\n4: line 4\n[…] 6 more lines. Go on with from_line 5.", files.read("a.txt", 3, 2))
        assertTrue("a.txt" in refused { files.read("src/A.txt", 1, 1) })
    }

    @Test
    fun `edits one exact place`() {
        files.write("a.js", "let a = 1\nlet b = 1\n")
        assertTrue("2 times" in refused { files.edit("a.js", "= 1", "= 2", false) })
        files.edit("a.js", "b = 1", "b = 2", false)
        assertEquals("let a = 1\nlet b = 2\n", files.text("a.js"))
        files.edit("a.js", "let", "const", true)
        assertEquals("const a = 1\nconst b = 2\n", files.text("a.js"))
        assertTrue("not in the file" in refused { files.edit("a.js", "nothing", "x", false) })
    }

    @Test
    fun `forgives what models get wrong`() {
        val text = "function f() {\n    if (x) {\n        y()\n    }\n}\n"
        files.write("a.js", text)
        files.edit("a.js", "if (x) {\n    y()\n}", "if (x) {\n    z()\n}", false)
        assertEquals("the place keeps its indentation", text.replace("y()", "z()"), files.text("a.js"))
        files.edit("a.js", "3:         z()", "3:         w()", false)
        assertEquals("numbers of lines", text.replace("y()", "w()"), files.text("a.js"))
        files.write("b.txt", "one\r\ntwo\r\nthree")
        files.edit("b.txt", "one\ntwo", "1\n2", false)
        assertEquals("line ends of Windows", "1\r\n2\r\nthree", files.text("b.txt"))
    }

    @Test
    fun `searches and lists without what programs made`() {
        files.write("src/a.js", "alert(1)\nfoo[0]")
        files.write("node_modules/x/a.js", "alert(2)")
        assertEquals("src/a.js:1: alert(1)", files.search("alert\\(", ""))
        assertEquals("no expression", "src/a.js:2: foo[0]", files.search("foo[0", ""))
        assertEquals("src/a.js (15 B)", files.list(""))
    }

    @Test
    fun `undo brings everything back`() {
        files.write("a.txt", "old")
        files.write("gone/b.txt", "b")
        val copy = folder.newFolder("copy")
        files.all().forEach { it.copyTo(File(copy, files.nameOf(it))) }
        files.write("a.txt", "new")
        files.write("c.txt", "c")
        File(root, "gone").deleteRecursively()
        Projects.restore(copy, files)
        assertEquals("a.txt (3 B)\ngone/b.txt (1 B)", files.list(""))
        assertEquals("old", files.text("a.txt"))
    }

    @Test
    fun `ZIP files come in and go out`() {
        fun zip(vararg names: String) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip -> names.forEach { zip.putNextEntry(ZipEntry(it)); zip.write(it.encodeToByteArray()) } }
        }.toByteArray()
        val target = folder.newFolder("in")
        assertEquals(2, Projects.unzip(ByteArrayInputStream(zip("repo-main/a.txt", "repo-main/repo-main/b.txt")), target))
        assertEquals(listOf("a.txt", "repo-main/b.txt"), ProjectFiles(target).run { all().map(::nameOf).sorted().toList() })
        assertThrows(IOException::class.java) { Projects.unzip(ByteArrayInputStream(zip("../evil.txt")), folder.newFolder("bad")) }
        assertFalse(File(folder.root, "evil.txt").exists())
        val out = ByteArrayOutputStream().also { Projects.zip(ProjectFiles(target), it) }
        val back = folder.newFolder("back")
        assertEquals(2, Projects.unzip(ByteArrayInputStream(out.toByteArray()), back))
    }

    @Test
    fun `understands addresses of GitHub`() {
        assertEquals(Triple("a", "b.js", null), Projects.gitHubPlace("https://github.com/a/b.js.git"))
        assertEquals(Triple("a", "b", "feature/x"), Projects.gitHubPlace("github.com/a/b/tree/feature/x"))
        assertEquals(Triple("a", "b", null), Projects.gitHubPlace("a/b"))
        for (bad in listOf("https://gitlab.com/a/b", "a", "https://github.com/a")) assertEquals(bad, null, Projects.gitHubPlace(bad))
    }

    @Test
    fun `always allowing a command does not allow others`() {
        assertEquals("ls", trustedPart("ls -la src"))
        for (line in listOf("ls; rm -rf .", "ls && x", "cat a > b", "echo \$(rm a)", "rm a", "find . -delete", "cat ../../x", "cat /data/x", "ls -la ~")) assertEquals(line, trustedPart(line))
    }

    @Test
    fun `commands run in the project and can be ended`() {
        files.write("a.txt", "x")
        assertEquals(0 to "a.txt\n", runProcess("ls", root, 5))
        assertEquals(3, runProcess("exit 3", root, 5).first)
        val started = System.nanoTime()
        assertEquals(-1000, runProcess("sleep 20", root, 1).first)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
    }

    @Test
    fun `shows only the lines that change`() {
        assertEquals(listOf(false to "b", true to "B", true to "c"), lineChanges("a\nb\nd", "a\nB\nc\nd"))
        assertEquals(listOf(true to "new"), lineChanges("", "new"))
    }

    @Test
    fun `compares files by lines`() {
        val old = (1..20).joinToString("\n") { "line $it" }
        val found = diff(old, old.replace("line 10", "LINE 10").replace("line 11\n", ""), around = 1)
        val signs = mapOf(DiffLine.Kind.GAP to "~", DiffLine.Kind.SAME to " ", DiffLine.Kind.REMOVED to "-", DiffLine.Kind.ADDED to "+")
        assertEquals(listOf("~", " line 9", "-line 10", "-line 11", "+LINE 10", " line 12", "~"), found.map { signs[it.kind] + it.text })
        assertEquals(9, found.first { it.kind == DiffLine.Kind.SAME }.new)
        assertEquals(emptyList<DiffLine>(), diff(old, old))
        assertEquals(listOf(1, 2), diff("", "a\nb").map { it.new })
    }

    @Test
    fun `finds changed, new and deleted files`() {
        files.write("same.txt", "s")
        files.write("a.txt", "old")
        files.write("gone.txt", "g")
        val copy = folder.newFolder("copy2")
        files.all().forEach { it.copyTo(File(copy, files.nameOf(it))) }
        files.write("a.txt", "new")
        files.write("b.txt", "b")
        File(root, "gone.txt").delete()
        assertEquals(listOf(FileChange("a.txt", "old", "new"), FileChange("b.txt", null, "b"), FileChange("gone.txt", "g", null)), Projects.changes(copy, files))
    }

    @Test
    fun `colours code`() {
        fun parts(text: String, kind: String) = highlight(text, kind).map { it.token to text.substring(it.start, it.end) }
        assertEquals(
            listOf(Token.KEYWORD to "const", Token.STRING to "\"https://x\"", Token.COMMENT to "// if 1", Token.NUMBER to "42"),
            parts("const a = \"https://x\" // if 1\n42", "js"),
        )
        assertEquals(listOf(Token.TAG to "<a", Token.STRING to "'b'", Token.TAG to "</a"), parts("<a href='b'>https://c</a>", "html"))
        assertEquals(listOf(Token.COMMENT to "# x"), parts("# x", "py"))
        assertEquals("a long text without an end", 1, highlight("`" + "a\\".repeat(50_000) + "\n/*" + "x".repeat(100_000), "js").size)
    }
}
