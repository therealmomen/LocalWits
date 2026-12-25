package com.localmind.app.ui.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.di.AppScope
import com.localmind.app.ui.components.cardItemColors
import com.localmind.data.chat.InvalidExportException
import com.localmind.data.memory.Backup
import com.localmind.data.memory.WrongPasswordException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import javax.inject.Inject

@HiltViewModel
class BackupViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope, // half a backup would be worse than none
    private val backup: Backup,
) : ViewModel() {
    /** What came out of it, or null while it works; at first empty. */
    private val _result = MutableStateFlow<String?>("")
    val result: StateFlow<String?> = _result.asStateFlow()

    fun save(target: Uri, password: String) = work {
        val file = backup.create(password)
        withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(target, "wt")?.use { it.write(file) } ?: throw IOException() }
        context.getString(R.string.backup_saved)
    }

    fun restore(source: Uri, password: String) = work {
        val file = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(source)?.use { it.readBytes() } ?: throw IOException() }
        val restored = backup.restore(file, password)
        context.getString(R.string.backup_restored, restored.chats, restored.facts)
    }

    private fun work(work: suspend () -> String) {
        if (_result.value == null) return
        _result.value = null
        scope.launch {
            _result.value = try {
                work()
            } catch (_: WrongPasswordException) {
                context.getString(R.string.backup_wrong_password)
            } catch (_: InvalidExportException) {
                context.getString(R.string.import_invalid)
            } catch (_: IOException) {
                context.getString(R.string.backup_failed)
            } catch (_: SecurityException) {
                context.getString(R.string.backup_failed)
            }
        }
    }
}

/** Saves chats and memory to a file, and brings them back, for example on a new phone. */
@Composable
internal fun BackupSection(viewModel: BackupViewModel = hiltViewModel()) {
    val result by viewModel.result.collectAsStateWithLifecycle()
    var restoring by remember { mutableStateOf<Boolean?>(null) }
    // Never in a saved state, which Android writes to the storage.
    var password by remember { mutableStateOf("") }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) viewModel.save(uri, password)
        password = ""
    }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.restore(uri, password)
        password = ""
    }

    SectionTitle(R.string.backup)
    SegmentedListItem(
        onClick = { restoring = false }, shapes = ListItemDefaults.segmentedShapes(0, 2), colors = cardItemColors(), enabled = result != null,
        supportingContent = { Text(stringResource(R.string.backup_save_body)) },
        trailingContent = { if (result == null) CircularProgressIndicator() },
    ) { Text(stringResource(R.string.backup_save)) }
    SegmentedListItem(
        onClick = { restoring = true }, shapes = ListItemDefaults.segmentedShapes(1, 2), colors = cardItemColors(), enabled = result != null,
        supportingContent = { Text(result?.ifEmpty { null } ?: stringResource(R.string.backup_restore_body)) },
    ) { Text(stringResource(R.string.backup_restore)) }

    restoring?.let { restore ->
        var again by remember { mutableStateOf("") }
        val close = {
            restoring = null
            password = ""
        }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(if (restore) R.string.backup_restore else R.string.backup_save)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (restore) R.string.backup_password_restore else R.string.backup_password_save))
                    Password(password, R.string.password) { password = it }
                    if (!restore) Password(again, R.string.password_again) { again = it }
                    if (!restore && again.isNotEmpty() && again != password) Text(stringResource(R.string.passwords_differ), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        restoring = null
                        if (restore) opener.launch(arrayOf("*/*")) else saver.launch("localwits-${LocalDate.now()}.backup")
                    },
                    enabled = if (restore) password.isNotEmpty() else password.length >= LEAST_PASSWORD && password == again,
                ) { Text(stringResource(R.string.choose_file)) }
            },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Password(value: String, label: Int, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true,
    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
)

private const val LEAST_PASSWORD = 8
