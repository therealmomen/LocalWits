package com.localmind.app.files

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.localmind.app.R
import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.BuiltInTool
import com.localmind.app.agent.ToolException
import com.localmind.app.agent.parameters
import com.localmind.app.agent.text
import com.localmind.app.chat.AttachmentStore
import com.localmind.data.chat.Attachment
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

const val CREATE_FILE = "create_file"

/** What kinds of files the app can make, and from which text. */
enum class FileType(val extension: String, val mime: String, val isTable: Boolean = false) {
    PDF("pdf", "application/pdf"),
    WORD("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    EXCEL("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", isTable = true),
    POWERPOINT("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    CSV("csv", "text/csv", isTable = true),
    MARKDOWN("md", "text/markdown"),
    TEXT("txt", "text/plain"),
    HTML("html", "text/html"),
    ;

    fun write(source: String, out: OutputStream) = when (this) {
        PDF -> writePdf(source, out)
        WORD -> writeWord(source, out)
        EXCEL -> writeExcel(source, out)
        POWERPOINT -> writeSlides(source, out)
        else -> out.write(source.encodeToByteArray())
    }

    companion object {
        fun of(name: String) = entries.find { name.endsWith(".${it.extension}", ignoreCase = true) }
    }
}

/**
 * Files that a model makes. Only their text is kept, as Markdown or CSV: from that the file is made whenever it is needed. So the
 * user and the model can both go on changing it.
 */
@Singleton
class CreatedFiles @Inject constructor(@param:ApplicationContext private val context: Context, private val attachments: AttachmentStore) {
    private val folder = File(context.cacheDir, "created")

    /** [onFile] gets each file; one with the same name takes the place of the earlier one. */
    fun tool(onFile: (Attachment) -> Unit): AgentTool = BuiltInTool(
        CREATE_FILE, context.getString(R.string.tool_create_file),
        "Make a file for the user. The end of its name decides what it becomes: .pptx for a presentation or slides, .docx or .pdf for a document, .xlsx for a spreadsheet, or .csv, .md, .txt, .html. Use the same name again to change a file.",
        parameters(
            Triple("name", "string", "With its ending, for example Packing list.pdf or My trip.pptx"),
            Triple("content", "string", "The complete content. For .pdf and .docx: Markdown. For .xlsx: CSV lines with a header; formulas begin with =, and a line \"# Name\" begins another sheet. For .pptx: Markdown, \"# Title\" first, then each slide begins with \"## Its title\", followed by a few short bullet points or a table."),
        ),
        harmless = true,
    ) {
        val name = it.text("name").trim().replace(Regex("[\\\\/:*?\"<>|\\n]"), " ").takeLast(100)
        val content = it.text("content").trim()
        val type = FileType.of(name) ?: throw ToolException("The name has to end with ${FileType.entries.joinToString { type -> ".${type.extension}" }}")
        if (content.isEmpty()) throw ToolException("The content is empty")
        if (type == FileType.EXCEL && sheetsOf(content).isEmpty()) throw ToolException("There are no rows in the content")
        // Better to find out now than when the user opens it.
        try {
            withContext(Dispatchers.IO) { type.write(content, Nowhere) }
        } catch (e: IOException) {
            throw ToolException("The file could not be made: ${e.message}")
        }
        onFile(attachments.addCreated(name, content))
        "The file \"$name\" is ready below your answer. The user can look at it, change it, save it and share it there. Do not repeat its content."
    }

    /** The finished file, for other apps. */
    suspend fun uriOf(file: Attachment): Uri = withContext(Dispatchers.IO) {
        // Each in a folder of its own, because the name is seen by the other app.
        val target = File(File(folder, file.file.substringBefore('.')).apply { mkdirs() }, file.name)
        target.outputStream().use { write(file, it) }
        FileProvider.getUriForFile(context, "${context.packageName}.files", target)
    }

    suspend fun save(file: Attachment, to: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(to, "wt")?.use { write(file, it) } ?: throw IOException(to.toString())
    }

    private suspend fun write(file: Attachment, out: OutputStream) = (FileType.of(file.name) ?: FileType.TEXT).write(attachments.textOf(file), out)

    /** Copies for other apps are not needed for long. */
    fun cleanUp() {
        folder.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 24 * 60 * 60 * 1_000L }?.forEach { it.deleteRecursively() }
    }
}

/** Forgets what is written. Java has this as well, but Android only since version 13. */
private object Nowhere : OutputStream() {
    override fun write(byte: Int) = Unit
    override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
}
