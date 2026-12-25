package com.localmind.app.code

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.localmind.app.R
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** A folder with code. [id] is its name in the storage of the app, or the whole path of a folder elsewhere. */
data class Project(val id: String, val folder: File) {
    val name: String get() = folder.name
    val files by lazy { ProjectFiles(folder) }

    /** A server of its own for its pages. Nobody can own .invalid. */
    val host: String get() = "p${Integer.toHexString(id.hashCode())}.project.invalid"
}

/** The projects that models write code in. */
@Singleton
class Projects @Inject constructor(@param:ApplicationContext private val context: Context, private val settings: SettingsRepository) {
    private val home = File(context.filesDir, "projects")
    private val checkpoints = File(context.filesDir, "checkpoints")

    fun folderOf(id: String): File = if (id.startsWith("/")) File(id) else File(home, id)

    /** Null when the folder is gone or may not be read. */
    fun open(id: String): Project? {
        val folder = folderOf(id)
        return Project(id, folder).takeIf { folder.isDirectory && folder.canRead() }
    }

    suspend fun all(): List<Project> = withContext(Dispatchers.IO) {
        val own = home.listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.sortedBy { it.lowercase() }
        (own + settings.options.first().projectFolders).mapNotNull(::open)
    }

    /** With [visible], the folder is where other apps can see it. That needs the access to all files. */
    suspend fun create(name: String, visible: Boolean): Project = withContext(Dispatchers.IO) {
        val folder = freeFolder(name, if (visible) File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "LocalWits") else home)
        if (!folder.mkdirs()) throw IOException(context.getString(R.string.project_not_created))
        if (visible) addFolder(folder.path) else Project(folder.name, folder)
    }

    private fun freeFolder(name: String, home: File = this.home): File {
        val clean = name.trim().replace(Regex("""[^\p{L}\p{N}._ -]"""), "-").trim('.', ' ').take(60).ifEmpty { "project" }
        return generateSequence(1) { it + 1 }.map { File(home, if (it == 1) clean else "$clean $it") }.first { !it.exists() }
    }

    /** A folder outside of the app. */
    suspend fun addFolder(path: String): Project {
        val project = open(path)?.takeIf { it.folder.canWrite() } ?: throw IOException(context.getString(R.string.project_folder_unreadable))
        settings.changeOptions { it.copy(projectFolders = it.projectFolders - path + path) }
        return project
    }

    /** Deletes a project. Folders outside of the app are only taken off the list. */
    suspend fun remove(project: Project) = withContext(Dispatchers.IO) {
        if (project.id.startsWith("/")) settings.changeOptions { it.copy(projectFolders = it.projectFolders - project.id) } else project.folder.deleteRecursively()
        checkpointsOf(project).deleteRecursively()
        Unit
    }

    suspend fun importZip(uri: Uri, name: String): Project = withContext(Dispatchers.IO) {
        (context.contentResolver.openInputStream(uri) ?: throw IOException(context.getString(R.string.project_no_zip))).use { unpack(it, name) }
    }

    /** Fetches the files of a public repository, without its history. */
    suspend fun importGitHub(address: String): Project {
        val (owner, repo, branch) = gitHubPlace(address) ?: throw IOException(context.getString(R.string.project_no_github))
        return runInterruptible(Dispatchers.IO) {
            val connection = URL("https://codeload.github.com/$owner/$repo/zip/${branch ?: "HEAD"}").openConnection() as HttpURLConnection
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "LocalWits")
            try {
                if (connection.responseCode == 404) throw IOException(context.getString(R.string.project_github_gone))
                if (connection.responseCode != 200) throw IOException("GitHub: HTTP ${connection.responseCode}")
                connection.inputStream.use { unpack(it, repo) }
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun unpack(input: InputStream, name: String): Project {
        val folder = freeFolder(name)
        try {
            folder.mkdirs()
            if (unzip(input, folder) == 0) throw IOException(context.getString(R.string.project_no_zip))
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw e
        }
        return Project(folder.name, folder)
    }

    suspend fun exportZip(project: Project, target: Uri) = withContext(Dispatchers.IO) {
        (context.contentResolver.openOutputStream(target, "wt") ?: throw IOException()).use { zip(project.files, it) }
    }

    private fun checkpointsOf(project: Project) = File(checkpoints, project.host)

    /** Keeps a copy of all files, for [undo]. Returns false when the project is too large for that. */
    fun keep(project: Project): Boolean {
        val files = project.files.all().take(MAX_FILES + 1).toList()
        if (files.size > MAX_FILES || files.sumOf { it.length() } > MAX_BYTES) return false
        val folder = File(checkpointsOf(project), System.currentTimeMillis().toString())
        copy(files, project.files, folder)
        // The oldest go first.
        checkpointsOf(project).listFiles().orEmpty().sortedBy { it.name.toLongOrNull() ?: 0 }.dropLast(MAX_CHECKPOINTS).forEach { it.deleteRecursively() }
        return true
    }

    /** Brings back the files as they were before the last reply that changed some. Returns false when there is nothing to go back to. */
    suspend fun undo(project: Project): Boolean = withContext(Dispatchers.IO) {
        val last = checkpointsOf(project).listFiles().orEmpty().maxByOrNull { it.name.toLongOrNull() ?: 0 } ?: return@withContext false
        restore(last, project.files)
        last.deleteRecursively()
    }

    private fun last(project: Project): File? = checkpointsOf(project).listFiles().orEmpty().maxByOrNull { it.name.toLongOrNull() ?: 0 }

    /** What is different from before the last reply that changed something. */
    suspend fun changes(project: Project): List<FileChange> = withContext(Dispatchers.IO) { last(project)?.let { changes(it, project.files) }.orEmpty() }

    /** Takes back the changes of one file. */
    suspend fun restore(project: Project, change: FileChange) = withContext(Dispatchers.IO) {
        val file = project.files.file(change.path)
        val old = last(project)?.let { File(it, change.path) }?.takeIf { it.isFile }
        if (old != null) old.copyTo(file, overwrite = true) else if (change.before == null) file.delete()
        Unit
    }

    fun canUndo(project: Project): Boolean = !checkpointsOf(project).list().isNullOrEmpty()

    companion object {
        private const val MAX_FILES = 3_000
        private const val MAX_BYTES = 50_000_000L
        private const val MAX_CHECKPOINTS = 10
        private const val MAX_UNPACKED = 500_000_000L

        private fun copy(files: List<File>, from: ProjectFiles, to: File) {
            to.mkdirs()
            for (file in files) file.copyTo(File(to, from.nameOf(file)), overwrite = true)
        }

        internal fun changes(checkpoint: File, project: ProjectFiles): List<FileChange> {
            val old = checkpoint.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(checkpoint).path }
            val new = project.all().associateBy(project::nameOf)
            fun text(file: File?) = file?.takeIf { it.length() < 1_000_000 }?.readBytes()?.takeIf { bytes -> bytes.none { it == 0.toByte() } }?.decodeToString()
            return (old.keys + new.keys).sorted().mapNotNull { path ->
                val (before, after) = old[path] to new[path]
                if (before != null && after != null && before.length() == after.length() && before.readBytes().contentEquals(after.readBytes())) return@mapNotNull null
                val texts = text(before) to text(after)
                // Pictures and the like cannot be compared by lines.
                if (before != null && texts.first == null || after != null && texts.second == null) null else FileChange(path, texts.first, texts.second)
            }
        }

        internal fun restore(checkpoint: File, project: ProjectFiles) {
            val old = checkpoint.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(checkpoint).path }
            project.all().toList().filter { project.nameOf(it) !in old }.forEach { it.delete() }
            for ((name, file) in old) file.copyTo(File(project.root, name), overwrite = true)
        }

        /** Owner, repository and branch of an address such as github.com/owner/repo/tree/branch, or of owner/repo. */
        internal fun gitHubPlace(address: String): Triple<String, String, String?>? =
            Regex("""^(?:https?://)?(?:www\.)?(?:github\.com/)?([\w.-]+)/([\w.-]+?)(?:\.git)?(?:/tree/([\w./-]+))?/?$""").find(address.trim())
                ?.destructured?.let { (owner, repo, branch) -> Triple(owner, repo, branch.ifEmpty { null }).takeIf { "github.com" !in owner } }

        /** Returns the number of files. A folder that holds everything else is left out. */
        internal fun unzip(input: InputStream, target: File): Int {
            var count = 0
            var left = MAX_UNPACKED
            val root = target.canonicalPath + File.separator
            try {
                val zip = ZipInputStream(input)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val file = File(target, entry.name).canonicalFile
                    if (!file.path.startsWith(root)) throw IOException("The ZIP file wants to write outside of its folder")
                    if (entry.isDirectory) continue
                    file.parentFile?.mkdirs()
                    file.outputStream().use { out ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            val size = zip.read(buffer)
                            if (size < 0) break
                            left -= size
                            if (left < 0) throw IOException("The ZIP file is too large")
                            out.write(buffer, 0, size)
                        }
                    }
                    count++
                }
            } catch (e: ZipException) {
                throw IOException("The ZIP file is damaged", e)
            }
            val only = target.listFiles().orEmpty().singleOrNull()?.takeIf { it.isDirectory } ?: return count
            // Under another name first, because the folder may hold one of its own name.
            val moved = File(target.parentFile, ".${target.name}.tmp")
            if (only.renameTo(moved)) {
                target.delete()
                moved.renameTo(target)
            }
            return count
        }

        internal fun zip(files: ProjectFiles, output: OutputStream) = ZipOutputStream(output).use { zip ->
            for (file in files.all()) {
                zip.putNextEntry(ZipEntry(files.nameOf(file)))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}
