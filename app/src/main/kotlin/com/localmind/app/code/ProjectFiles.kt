package com.localmind.app.code

import com.localmind.app.agent.ToolException
import java.io.File
import java.io.IOException
import java.util.regex.PatternSyntaxException

/** Reads and changes the files of a project, and nothing outside of it. */
class ProjectFiles(root: File) {
    val root: File = root.canonicalFile

    /** Throws [ToolException] for a path that leads out of the project, also through a link. */
    fun file(path: String): File {
        val cleaned = path.trim().removePrefix("./").ifEmpty { "." }
        val given = File(cleaned)
        val file = (if (given.isAbsolute && !cleaned.startsWith(root.path)) File(root, cleaned.trimStart('/')) else if (given.isAbsolute) given else File(root, cleaned)).canonicalFile
        if (file != root && !file.path.startsWith(root.path + File.separator)) throw ToolException("\"$path\" is outside of the project")
        return file
    }

    fun nameOf(file: File): String = file.relativeTo(root).path

    /** All files but those that other programs made, by their paths. */
    fun all(from: File = root): Sequence<File> = from.walkTopDown()
        .onEnter { it == from || it.name !in SKIPPED && it.canonicalFile.path.startsWith(root.path + File.separator) }
        .filter { it.isFile }

    fun list(path: String): String {
        val folder = file(path)
        if (!folder.isDirectory) throw ToolException("\"$path\" is not a folder")
        val names = all(folder).take(MAX_LISTED + 1).map { "${nameOf(it)} (${size(it.length())})" }.toList()
        return if (names.isEmpty()) "The folder is empty" else names.take(MAX_LISTED).sorted().joinToString("\n") + if (names.size > MAX_LISTED) "\n[…] There are more. Ask for a single folder." else ""
    }

    /** Lines with their numbers, beginning with number [from]. */
    fun read(path: String, from: Int, count: Int): String {
        val lines = text(path).lines()
        if (from > lines.size) throw ToolException("The file has only ${lines.size} lines")
        val shown = lines.drop(from - 1).take(count)
        val rest = lines.size - (from - 1) - shown.size
        return shown.withIndex().joinToString("\n") { (i, line) -> "${from + i}: ${line.take(MAX_LINE)}" } + if (rest > 0) "\n[…] $rest more lines. Go on with from_line ${from + shown.size}." else ""
    }

    fun text(path: String): String {
        val file = file(path)
        if (!file.isFile) throw ToolException("There is no file \"$path\"." + similar(file.name))
        if (file.length() > MAX_BYTES) throw ToolException("The file is too large to read (${size(file.length())}). Use search_files or run_command.")
        val bytes = file.readBytes()
        if (bytes.take(4_000).any { it == 0.toByte() }) throw ToolException("This is not a text file")
        return bytes.decodeToString()
    }

    private fun similar(name: String): String {
        val found = all().filter { it.name.equals(name, ignoreCase = true) }.take(5).map(::nameOf).toList()
        return if (found.isEmpty()) " Use list_files to see what there is." else " Do you mean ${found.joinToString(" or ")}?"
    }

    /** Writes the whole file, and tells what that changed. */
    fun write(path: String, content: String): String {
        val file = file(path)
        if (file.isDirectory) throw ToolException("\"$path\" is a folder")
        val before = if (file.isFile) file.length() else null
        save(file, content)
        return if (before == null) "Created ${nameOf(file)} with ${content.lines().size} lines" else "Replaced ${nameOf(file)}. It has ${content.lines().size} lines now."
    }

    /** Replaces [old] by [new]. Small differences in [old], which models tend to make, are allowed when only one place fits. */
    fun edit(path: String, old: String, new: String, all: Boolean): String {
        val file = file(path)
        val text = text(path)
        if (old.isEmpty()) throw ToolException("old_text is empty. Use write_file for a new file.")
        if (old == new) throw ToolException("old_text and new_text are the same")
        val exact = places(text, old)
        val result = when {
            exact.size == 1 || exact.isNotEmpty() && all -> text.replace(old, new)
            exact.size > 1 -> throw ToolException("old_text is in the file ${exact.size} times. Give more lines around it, or set all to true.")
            else -> loosely(text, old, new)
        }
        save(file, result)
        return "Changed ${nameOf(file)}" + if (exact.size > 1) " in ${exact.size} places" else ""
    }

    private fun loosely(text: String, old: String, new: String): String {
        val end = if ("\r\n" in text) "\r\n" else "\n"
        val lines = text.split(end)
        // The numbers from read_file are no part of the file.
        val numbered = old.lines().filter { it.isNotBlank() }.all { NUMBER.containsMatchIn(it) }
        fun clean(part: String) = part.lines().map { if (numbered) it.replace(NUMBER, "") else it }
        val wanted = clean(old).dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.map { it.trim() }
        if (wanted.isEmpty()) throw ToolException("old_text has only empty lines")
        val starts = (0..lines.size - wanted.size).filter { at -> wanted.indices.all { lines[at + it].trim() == wanted[it] } }
        if (starts.isEmpty()) throw ToolException("old_text is not in the file. Read the file again and copy the lines exactly, without their numbers.")
        if (starts.size > 1) throw ToolException("old_text fits ${starts.size} places. Give more lines around it.")
        val at = starts.single()
        var replacement = clean(new).dropLastWhile { it.isBlank() }
        // When the model forgot the indentation of the place, the new lines get it too.
        val first = clean(old).first { it.isNotBlank() }
        val missing = lines[at].takeWhile { it.isWhitespace() }.removeSuffix(first.takeWhile { it.isWhitespace() })
        if (missing.isNotEmpty()) replacement = replacement.map { if (it.isBlank()) it else missing + it }
        return (lines.take(at) + replacement + lines.drop(at + wanted.size)).joinToString(end)
    }

    private fun places(text: String, part: String) = generateSequence(text.indexOf(part).takeIf { it >= 0 }) { text.indexOf(part, it + part.length).takeIf { next -> next >= 0 } }.toList()

    private fun save(file: File, content: String) {
        try {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeText(content)
            if (!part.renameTo(file)) throw IOException("cannot replace the file")
        } catch (e: IOException) {
            throw ToolException("The file could not be written: ${e.message}")
        }
    }

    /** Lines that contain [pattern], which is a regular expression or else plain text. */
    fun search(pattern: String, path: String): String {
        if (pattern.isEmpty()) throw ToolException("There is nothing to search for")
        val expression = try {
            Regex(pattern)
        } catch (_: PatternSyntaxException) {
            Regex(Regex.escape(pattern))
        }
        val from = file(path)
        val found = (if (from.isFile) sequenceOf(from) else all(from)).filter { it.length() < MAX_BYTES }.flatMap { file ->
            val text = file.readBytes().decodeToString()
            if ('\u0000' in text) emptySequence() else text.lineSequence().withIndex()
                .filter { expression.containsMatchIn(it.value) }.map { "${nameOf(file)}:${it.index + 1}: ${it.value.trim().take(200)}" }
        }.take(MAX_FOUND + 1).toList()
        return if (found.isEmpty()) "Nothing found" else found.take(MAX_FOUND).joinToString("\n") + if (found.size > MAX_FOUND) "\n[…] There is more. Search for something more exact." else ""
    }

    private fun size(bytes: Long) = if (bytes < 1_000) "$bytes B" else "${bytes / 1_000} kB"

    companion object {
        /** Folders with things that programs made or fetched. */
        val SKIPPED = setOf(".git", "node_modules", ".gradle", "build", "dist", "__pycache__", ".venv", ".idea")
        private val NUMBER = Regex("""^\s*\d+: ?""")
        private const val MAX_LISTED = 300
        private const val MAX_FOUND = 80
        private const val MAX_LINE = 1_000
        private const val MAX_BYTES = 2_000_000L
    }
}
