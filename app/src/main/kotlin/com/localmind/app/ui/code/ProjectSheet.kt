package com.localmind.app.ui.code

import androidx.core.view.WindowCompat
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.code.Project
import com.localmind.app.code.ProjectWebClient
import com.localmind.app.model.formatBytes
import com.localmind.app.ui.components.ErrorText
import com.localmind.skills.SkillWebClient

private enum class Asking { NAME, GITHUB }

/** Chooses the project of a chat, and shows its files. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectSheet(current: String?, onChoose: (String?) -> Unit, onOpen: (String?) -> Unit, onUndo: () -> Unit, onDismiss: () -> Unit, viewModel: ProjectViewModel = hiltViewModel()) {
    val all by viewModel.all.collectAsStateWithLifecycle()
    val files by viewModel.files.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var choosing by rememberSaveable { mutableStateOf(current == null) }
    var asking by rememberSaveable { mutableStateOf<Asking?>(null) }
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Project?>(null) }
    val project = remember(current, all) { current?.let(viewModel::open) }
    LaunchedEffect(current) { viewModel.refresh(current) }

    fun choose(chosen: Project) {
        onChoose(chosen.id)
        choosing = false
    }

    val permissionNeeded = stringResource(R.string.project_folder_permission)
    val notHere = stringResource(R.string.project_folder_unreadable)

    /** Leads to the page of Android for it when it is not allowed yet. */
    fun mayUseFolders(): Boolean {
        if (Environment.isExternalStorageManager()) return true
        viewModel.fail(permissionNeeded)
        try {
            context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${context.packageName}".toUri()))
        } catch (_: ActivityNotFoundException) {
            viewModel.fail(notHere)
        }
        return false
    }

    val zips = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { viewModel.importZip(it, ::choose) } }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> if (uri != null && project != null) viewModel.export(project, uri) }
    val folders = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) pathOf(uri)?.let { viewModel.addFolder(it, ::choose) } ?: viewModel.fail(notHere)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (choosing || project == null) stringResource(R.string.projects) else project.name, style = MaterialTheme.typography.headlineSmall)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { ErrorText(it) }
            if (choosing || project == null) {
                Text(stringResource(R.string.projects_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(R.drawable.ic_add, R.string.project_new) { asking = Asking.NAME }
                    Action(R.drawable.ic_download, R.string.project_github) { asking = Asking.GITHUB }
                    Action(R.drawable.ic_file_open, R.string.project_zip) { zips.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed")) }
                    Action(R.drawable.ic_description, R.string.project_folder) {
                        if (mayUseFolders()) folders.launch(null)
                    }
                }
                LazyColumn(Modifier.padding(bottom = 24.dp)) {
                    items(all.orEmpty(), key = { it.id }) { item ->
                        Row(Modifier.fillMaxWidth().clickable { choose(item) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.bodyLarge, color = if (item.id == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                                PathRow(item.files.root.path)
                            }
                            IconButton(onClick = { removing = item }) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.project_remove, item.name)) }
                        }
                    }
                }
            } else {
                PathRow(project.files.root.path)
                if (!project.id.startsWith("/")) Text(stringResource(R.string.project_hidden_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (files?.isNotEmpty() == true) Action(R.drawable.ic_description, R.string.canvas_open) { onOpen(null) }
                    Action(R.drawable.ic_swap_vert, R.string.project_change) { choosing = true }
                    Action(R.drawable.ic_arrow_back, R.string.undo) {
                        onUndo()
                        onDismiss()
                    }
                    Action(R.drawable.ic_file_save, R.string.project_export) { export.launch("${project.name}.zip") }
                    Action(R.drawable.ic_close, R.string.project_leave) {
                        onChoose(null)
                        onDismiss()
                    }
                }
                if (files?.isEmpty() == true) Text(stringResource(R.string.project_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.padding(bottom = 24.dp)) {
                    items(files.orEmpty(), key = { it.path }) { item ->
                        Row(Modifier.fillMaxWidth().clickable { onOpen(item.path) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                                Text(item.path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                                Text(formatBytes(context, item.sizeBytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (item.path.endsWith(".html", ignoreCase = true)) {
                                IconButton(onClick = { page = ProjectWebClient.address(project, item.path) }) { Icon(painterResource(R.drawable.ic_play_arrow), stringResource(R.string.project_run, item.path)) }
                            }
                        }
                    }
                }
            }
        }
    }

    asking?.let { what ->
        var text by rememberSaveable(what) { mutableStateOf("") }
        var visible by rememberSaveable(what) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(if (what == Asking.NAME) R.string.project_new else R.string.project_github)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (what == Asking.GITHUB) Text(stringResource(R.string.project_github_body))
                    OutlinedTextField(
                        text, { text = it }, label = { Text(stringResource(if (what == Asking.NAME) R.string.project_name else R.string.project_github_address)) },
                        placeholder = { if (what == Asking.GITHUB) Text("github.com/owner/project") }, singleLine = true,
                    )
                    if (what == Asking.NAME) Row(Modifier.fillMaxWidth().toggleable(visible, role = Role.Checkbox) { visible = it }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(visible, null, Modifier.padding(8.dp))
                        Text(stringResource(R.string.project_visible), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        // The dialog stays open while the user allows the access.
                        if (what == Asking.GITHUB) viewModel.importGitHub(text, ::choose) else if (!visible || mayUseFolders()) viewModel.create(text, visible, ::choose) else return@TextButton
                        asking = null
                    },
                    enabled = text.isNotBlank(),
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    removing?.let { target ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.project_remove, target.name)) },
            text = { Text(stringResource(if (target.id.startsWith("/")) R.string.project_remove_folder_body else R.string.project_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.remove(target) { if (target.id == current) onChoose(null) }
                    removing = null
                }) { Text(stringResource(if (target.id.startsWith("/")) R.string.project_leave else R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    val address = page
    if (address != null && project != null) PageDialog(project, address) { page = null }
}

@Composable
private fun Action(icon: Int, label: Int, onClick: () -> Unit) =
    AssistChip(onClick = onClick, label = { Text(stringResource(label)) }, leadingIcon = { Icon(painterResource(icon), null) })

/** The path of a folder that was chosen on the storage of the phone. */
private fun pathOf(uri: Uri): String? {
    val (volume, path) = DocumentsContract.getTreeDocumentId(uri).split(':', limit = 2).takeIf { it.size == 2 } ?: return null
    return when {
        volume == "primary" -> "${Environment.getExternalStorageDirectory().path}/$path".trimEnd('/')
        Regex("[0-9A-F]{4}-[0-9A-F]{4}").matches(volume) -> "/storage/$volume/$path".trimEnd('/')
        else -> null
    }
}

@Composable
internal fun FullScreen(title: String, onDismiss: () -> Unit, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // A dialog has a window of its own, which does not know how bright the page is.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val bright = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        SideEffect {
            if (window != null) WindowCompat.getInsetsController(window, window.decorView).run {
                isAppearanceLightStatusBars = bright
                isAppearanceLightNavigationBars = bright
            }
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close)) }
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    actions()
                }
                content()
            }
        }
    }
}

/** A page of a project on the whole screen. */
@Composable
internal fun PageDialog(project: Project, address: String, onDismiss: () -> Unit) = FullScreen(project.name, onDismiss) { ProjectPage(project, address, Modifier.fillMaxSize()) }

@Composable
internal fun ProjectPage(project: Project, address: String, modifier: Modifier) = AndroidView(
    factory = { context ->
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            SkillWebClient.prepare(this)
            webViewClient = object : ProjectWebClient(project) {
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail) = true
            }
            setOnTouchListener { view, _ ->
                view.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
            loadUrl(address)
        }
    },
    modifier = modifier,
    onRelease = {
        it.webViewClient = WebViewClient()
        it.destroy()
    },
)
