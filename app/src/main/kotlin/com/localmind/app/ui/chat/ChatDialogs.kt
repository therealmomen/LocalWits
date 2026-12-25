package com.localmind.app.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.localmind.app.R

@Composable
internal fun ConversationMenu(conversation: ConversationRef, actions: ConversationActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_options))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (conversation.pinned) R.string.unpin else R.string.pin)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_push_pin), null) },
                onClick = {
                    expanded = false
                    actions.pin(conversation)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.rename)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_edit), null) },
                onClick = {
                    expanded = false
                    actions.rename(conversation)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_settings)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_tune), null) },
                onClick = {
                    expanded = false
                    actions.settings(conversation)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.export)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_file_save), null) },
                onClick = {
                    expanded = false
                    actions.export(conversation)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.delete)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_delete), null) },
                onClick = {
                    expanded = false
                    actions.delete(conversation)
                },
            )
        }
    }
}

@Composable
internal fun RenameDialog(title: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_chat)) },
        text = {
            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.chat_name)) }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.rename)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun DeleteDialog(title: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_delete), null) },
        title = { Text(stringResource(R.string.delete_chat)) },
        text = { Text(stringResource(R.string.delete_chat_body, title)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun EditDialog(text: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(text) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_message)) },
        text = { OutlinedTextField(draft, { draft = it }, maxLines = 10) },
        confirmButton = {
            TextButton(onClick = { onConfirm(draft) }, enabled = draft.isNotBlank()) { Text(stringResource(R.string.send)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Asks before a chat, or what looks like a password, goes to a service. */
@Composable
internal fun CloudQuestionDialog(question: CloudQuestion, onAnswer: (Boolean) -> Unit) {
    val texts = listOfNotNull(
        if (question.continues) stringResource(R.string.cloud_continue_body) else null, if (question.secret) stringResource(R.string.cloud_secret_body) else null,
    )
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        icon = { Icon(painterResource(R.drawable.ic_cloud), null) },
        title = { Text(stringResource(if (question.continues) R.string.cloud_continue else R.string.cloud_secret)) },
        text = { Text(texts.joinToString("\n\n")) },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text(stringResource(if (question.continues) R.string.continue_action else R.string.send_anyway)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.cancel)) } },
    )
}
