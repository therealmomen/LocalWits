package com.localmind.app.ui.code

import com.localmind.app.code.FileChange
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.agent.ToolException
import com.localmind.app.code.Project
import com.localmind.app.code.Projects
import com.localmind.app.problems.Problems
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

/** A file as the list shows it. */
data class ProjectFile(val path: String, val sizeBytes: Long)

@HiltViewModel
class ProjectViewModel @Inject constructor(@param:ApplicationContext private val context: Context, private val projects: Projects) : ViewModel() {
    private val _all = MutableStateFlow<List<Project>?>(null)
    val all: StateFlow<List<Project>?> = _all.asStateFlow()

    private val _files = MutableStateFlow<List<ProjectFile>?>(null)
    val files: StateFlow<List<ProjectFile>?> = _files.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _changes = MutableStateFlow<List<FileChange>?>(null)

    /** Since before the last reply that changed something. */
    val changes: StateFlow<List<FileChange>?> = _changes.asStateFlow()

    fun open(id: String): Project? = projects.open(id)

    fun pathOf(id: String): String = projects.folderOf(id).path

    fun refresh(current: String?) = work {
        _all.value = projects.all()
        _files.value = current?.let(projects::open)?.let { project ->
            withContext(Dispatchers.IO) { project.files.all().take(MAX_FILES).map { ProjectFile(project.files.nameOf(it), it.length()) }.toList().sortedBy { it.path.lowercase() } }
        }
        _changes.value = current?.let(projects::open)?.let { projects.changes(it) }
    }

    fun restore(project: Project, change: FileChange, then: () -> Unit) = work {
        projects.restore(project, change)
        then()
    }

    fun create(name: String, visible: Boolean, then: (Project) -> Unit) = work { then(projects.create(name, visible)) }

    fun importZip(uri: Uri, then: (Project) -> Unit) = work { then(projects.importZip(uri, nameOf(uri))) }

    fun importGitHub(address: String, then: (Project) -> Unit) = work { then(projects.importGitHub(address)) }

    fun addFolder(path: String, then: (Project) -> Unit) = work { then(projects.addFolder(path)) }

    fun export(project: Project, target: Uri) = work { projects.exportZip(project, target) }

    fun remove(project: Project, then: () -> Unit) = work {
        projects.remove(project)
        then()
        _all.value = projects.all()
    }

    suspend fun read(project: Project, path: String): String = withContext(Dispatchers.IO) { project.files.text(path) }

    fun save(project: Project, path: String, text: String, then: () -> Unit) = work {
        withContext(Dispatchers.IO) { project.files.write(path, text) }
        then()
    }

    fun fail(message: String) {
        _error.value = message
    }

    private fun work(action: suspend () -> Unit) {
        viewModelScope.launch {
            _busy.value = true
            _error.value = null
            try {
                action()
            } catch (e: IOException) {
                Problems.add("Project", e.message.orEmpty(), e)
                _error.value = e.message ?: context.getString(R.string.project_failed)
            } catch (e: ToolException) {
                _error.value = e.message
            } finally {
                _busy.value = false
            }
        }
    }

    private fun nameOf(uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?.removeSuffix(".zip") ?: "project"

    private companion object {
        const val MAX_FILES = 2_000
    }
}
