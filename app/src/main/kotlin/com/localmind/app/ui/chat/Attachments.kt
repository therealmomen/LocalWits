package com.localmind.app.ui.chat

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.font.FontFamily
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.ui.code.ProjectViewModel
import com.localmind.app.chat.DraftTokens
import com.localmind.app.chat.FileTokens
import com.localmind.app.chat.TokenCount
import com.localmind.app.model.RunnerState
import com.localmind.app.ui.models.dollars
import com.localmind.data.chat.Attachment
import java.text.NumberFormat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private class MenuEntry(@param:DrawableRes val icon: Int, @param:StringRes val title: Int, val enabled: Boolean = true, val path: String? = null, val onClick: () -> Unit)

/** The + menu: what the model can take in, always in the same places, and below that what it can do. */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("MissingPermission") // the launcher and the check below make sure of it
@Composable
internal fun AttachMenu(visible: Boolean, onDismiss: () -> Unit, viewModel: ChatViewModel, onModelSettings: (Long?) -> Unit, onCommand: (String) -> Unit) {
    val context = LocalContext.current
    val model by viewModel.currentModel.collectAsStateWithLifecycle()
    val state by viewModel.runnerState.collectAsStateWithLifecycle()

    // The pickers outlive the menu, and the camera may even outlive the app.
    var photo by rememberSaveable { mutableStateOf<Uri?>(null) }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES)) {
        viewModel.attach(Attachment.Kind.IMAGE, it)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        photo?.takeIf { taken }?.let { viewModel.attach(Attachment.Kind.IMAGE, listOf(it)) }
    }
    val videos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { if (it != null) viewModel.attachVideo(it) }
    val sound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        viewModel.attach(Attachment.Kind.AUDIO, listOfNotNull(it))
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        viewModel.attach(Attachment.Kind.DOCUMENT, it)
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.startRecording()
    }
    val project by viewModel.project.collectAsStateWithLifecycle()
    if (!visible) return

    val ready = state as? RunnerState.Ready
    val sees = ready?.info?.senses?.vision ?: model?.sees ?: false
    val hears = ready?.info?.senses?.audio ?: model?.hears ?: false
    val attach = listOf(
        MenuEntry(R.drawable.ic_photo_library, R.string.add_photos, model != null) { images.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
        MenuEntry(R.drawable.ic_movie, R.string.add_video, sees || hears) { videos.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) },
        MenuEntry(R.drawable.ic_photo_camera, R.string.take_photo, model != null) {
            val target = viewModel.newPhoto()
            photo = target
            camera.launch(target)
        },
        MenuEntry(R.drawable.ic_mic, R.string.record_voice, hears) {
            val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            if (allowed == PackageManager.PERMISSION_GRANTED) viewModel.startRecording() else microphone.launch(Manifest.permission.RECORD_AUDIO)
        },
        MenuEntry(R.drawable.ic_audio_file, R.string.add_sound, hears) { sound.launch(arrayOf("audio/*", "video/*")) },
        MenuEntry(R.drawable.ic_description, R.string.add_document) { documents.launch(arrayOf("*/*")) },
    )
    val projects: ProjectViewModel = hiltViewModel()
    val folder = project?.let { remember(it) { projects.pathOf(it) } }
    val actions = listOf(
        // The folder that this chat works in, once there is one.
        if (folder == null) MenuEntry(R.drawable.ic_code, R.string.write_code) { viewModel.showProjects(true) }
        else MenuEntry(R.drawable.ic_folder, R.string.chat_folder, path = folder) { viewModel.showProjects(true) },
        MenuEntry(R.drawable.ic_call_split, R.string.sub_agents) { onCommand("/agents ") },
        MenuEntry(R.drawable.ic_command, R.string.commands) { onCommand("/") },
        MenuEntry(R.drawable.ic_tune, R.string.model_settings) { onModelSettings(model?.id) },
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                for (entry in attach) AttachButton(entry, Modifier.weight(1f), onDismiss)
            }
            if (model != null && !sees && !hears) {
                Text(
                    stringResource(R.string.text_only),
                    Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            actions.forEachIndexed { index, entry ->
                SegmentedListItem(
                    onClick = {
                        entry.onClick()
                        onDismiss()
                    },
                    shapes = ListItemDefaults.segmentedShapes(index, actions.size),
                    // One step lighter than on a page, because the sheet is lighter than a page too.
                    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                    leadingContent = { Icon(painterResource(entry.icon), null) },
                    supportingContent = entry.path?.let { path ->
                        { Text(path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    },
                    trailingContent = entry.path?.let { path -> { CopyButton(path) } },
                ) { Text(stringResource(entry.title)) }
            }
        }
    }
}

/** A round button with its name below. */
@Composable
private fun AttachButton(entry: MenuEntry, modifier: Modifier, onDismiss: () -> Unit) {
    Column(
        modifier
            .clip(MaterialTheme.shapes.large)
            .clickable(enabled = entry.enabled, role = Role.Button) {
                entry.onClick()
                onDismiss()
            }
            .alpha(if (entry.enabled) 1f else 0.38f)
            .padding(vertical = 4.dp),
        Arrangement.spacedBy(6.dp),
        Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(52.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), Alignment.Center) {
            Icon(painterResource(entry.icon), null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Text(stringResource(entry.title), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Files that will go with the next message; a tap removes one. */
@Composable
internal fun DraftAttachments(
    files: List<Attachment>,
    preparing: Int,
    tokens: DraftTokens?,
    loadThumbnail: suspend (Attachment, Int) -> Bitmap?,
    onRemove: (Attachment) -> Unit,
) {
    if (files.isEmpty() && preparing == 0) return
    Row(
        Modifier
            .widthIn(max = ContentWidth)
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (file in files) {
            InputChip(
                selected = false,
                onClick = { onRemove(file) },
                label = {
                    Column(Modifier.widthIn(max = 220.dp).padding(vertical = 6.dp)) {
                        Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        tokens?.files?.get(file)?.let { FileSize(it, tokens) }
                    }
                },
                avatar = {
                    if (file.kind == Attachment.Kind.IMAGE) {
                        Thumbnail(file, loadThumbnail, Modifier.size(24.dp).clip(MaterialTheme.shapes.extraSmall))
                    } else {
                        Icon(painterResource(file.icon), null, Modifier.size(24.dp))
                    }
                },
                trailingIcon = { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove), Modifier.size(18.dp)) },
            )
        }
        if (preparing > 0) CircularProgressIndicator(Modifier.size(24.dp))
    }
    if (tokens != null && files.isNotEmpty()) DraftTotal(tokens, files.size)
}

/** What one file takes, and how much of it will be sent. */
@Composable
private fun FileSize(file: FileTokens, all: DraftTokens) {
    val style = MaterialTheme.typography.bodySmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val size = when {
        !file.usable -> stringResource(R.string.file_unusable)
        file.count == null -> stringResource(R.string.file_size_unknown)
        else -> sizeText(file.count, all)
    }
    Text(size, style = style, color = if (file.usable) color else MaterialTheme.colorScheme.error)
    if (file.part < 1) Text(stringResource(R.string.file_part, percent(file.part)), style = style, color = MaterialTheme.colorScheme.tertiary)
}

/** For example "about 1,200 tokens (estimate) · 15% of the context · $0.0006". */
@Composable
private fun sizeText(count: TokenCount, all: DraftTokens): String = listOfNotNull(
    stringResource(if (count.exact) R.string.tokens_exact else R.string.tokens_estimate, NumberFormat.getIntegerInstance().format(count.tokens)),
    stringResource(R.string.share_of_context, percent(all.share(count))),
    all.cost(count)?.let { if (it == 0.0) stringResource(R.string.free) else stringResource(R.string.about_value, dollars(it)) },
).joinToString(" · ")

private fun percent(part: Float): String = when {
    part <= 0 -> "0%"
    part < 0.01f -> "<1%"
    else -> "${(part * 100).roundToInt()}%"
}

/** All files together, and a warning when they do not fit beside the chat. */
@Composable
private fun DraftTotal(tokens: DraftTokens, files: Int) {
    val total = tokens.total
    val number = NumberFormat.getIntegerInstance()
    Column(Modifier.widthIn(max = ContentWidth).fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (files > 1 && total != null) {
            val text = stringResource(R.string.files_together, sizeText(total, tokens))
            Text(if (tokens.incomplete) "$text · ${stringResource(R.string.without_unknown)}" else text, style = MaterialTheme.typography.bodySmall)
        }
        val warning = when (tokens.fit) {
            DraftTokens.Fit.FITS -> return@Column
            DraftTokens.Fit.TOO_LARGE -> R.string.files_too_large
            DraftTokens.Fit.LOSES_OLD_MESSAGES -> if (tokens.cloud) R.string.chat_too_large_cloud else R.string.chat_too_large
        }
        Text(
            stringResource(warning, number.format(tokens.needed), number.format(tokens.contextSize)), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** The files of a message that was sent. */
@Composable
internal fun Attachments(files: List<Attachment>, loadThumbnail: suspend (Attachment, Int) -> Bitmap?) {
    for (file in files) {
        if (file.kind == Attachment.Kind.IMAGE) {
            Thumbnail(
                file, loadThumbnail,
                Modifier
                    .padding(bottom = 8.dp)
                    .size(200.dp)
                    .clip(MaterialTheme.shapes.extraLarge),
            )
        } else if (file.kind == Attachment.Kind.FILE) {
            CreatedFileCard(file)
        } else {
            Surface(Modifier.padding(start = 48.dp, bottom = 8.dp), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Icon(painterResource(file.icon), null)
                    Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun Thumbnail(file: Attachment, load: suspend (Attachment, Int) -> Bitmap?, modifier: Modifier) {
    val bitmap by produceState<Bitmap?>(null, file) { value = load(file, THUMBNAIL_PIXELS) }
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        bitmap?.let { Image(it.asImageBitmap(), file.name, contentScale = ContentScale.Crop) }
    }
}

private val Attachment.icon: Int
    get() = when (kind) {
        Attachment.Kind.IMAGE -> R.drawable.ic_photo_library
        Attachment.Kind.AUDIO -> R.drawable.ic_mic
        Attachment.Kind.DOCUMENT, Attachment.Kind.FILE -> R.drawable.ic_description
    }

/** Takes the place of the text field while the microphone is on. */
@Composable
internal fun RecordingBar(since: Long, onDiscard: () -> Unit, onDone: () -> Unit) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(since) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    Row(
        Modifier
            .widthIn(max = ContentWidth)
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_mic), null, tint = MaterialTheme.colorScheme.error)
        Text(
            stringResource(R.string.recording_time, DateUtils.formatElapsedTime(((now - since) / 1000).coerceAtLeast(0))),
            Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        )
        IconButton(onClick = onDiscard) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.discard_recording)) }
        TextButton(onClick = onDone) { Text(stringResource(R.string.done)) }
    }
}

private const val MAX_IMAGES = 5
private const val THUMBNAIL_PIXELS = 600
