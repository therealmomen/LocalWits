package com.localmind.app.ui.chat

import com.localmind.app.ui.components.ErrorText
import android.content.ClipData
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.app.chat.ActiveReply
import com.localmind.app.agent.Approval
import com.localmind.data.chat.Attachment
import com.localmind.data.chat.Message
import com.localmind.data.chat.Role
import com.localmind.data.chat.ThreadMessage
import com.localmind.data.chat.ToolRecord
import com.localmind.engine.StopReason
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.markdownAnimations
import com.mikepenz.markdown.model.rememberMarkdownState
import kotlinx.coroutines.launch

/** [activeReply] is set while the model writes this message. */
@Composable
internal fun MessageItem(
    item: ThreadMessage,
    activeReply: ActiveReply?,
    canAnswer: Boolean,
    /** The call of a tool that waits for the user. */
    asking: String?,
    onDecide: (String, Approval) -> Unit,
    onVersion: (Int) -> Unit,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit,
    onBranch: () -> Unit,
    onStats: () -> Unit,
    loadThumbnail: suspend (Attachment, Int) -> Bitmap?,
    speaking: Boolean,
    onReadAloud: () -> Unit,
) {
    val message = item.message
    Column(
        Modifier
            .widthIn(max = ContentWidth)
            .fillMaxWidth(),
        horizontalAlignment = if (message.role == Role.USER) Alignment.End else Alignment.Start,
    ) {
        if (message.role == Role.USER) {
            Attachments(message.attachments, loadThumbnail)
            if (message.content.isNotEmpty()) UserBubble(message.content)
        } else {
            Reply(message, activeReply, asking, onDecide, loadThumbnail)
        }

        if (activeReply == null) {
            // With the arrows for versions, not everything fits into one line of a phone.
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                if (item.versionIds.size > 1) Versions(item, onVersion)
                CopyButton(message.content)
                if (message.role == Role.USER) {
                    SmallButton(R.drawable.ic_edit, R.string.edit_message, canAnswer, onEdit)
                } else {
                    SmallButton(R.drawable.ic_refresh, R.string.regenerate, canAnswer, onRegenerate)
                    if (message.content.isNotBlank()) {
                        SmallButton(if (speaking) R.drawable.ic_stop else R.drawable.ic_volume_up, if (speaking) R.string.stop_reading else R.string.read_aloud, true, onReadAloud)
                    }
                    SmallButton(R.drawable.ic_call_split, R.string.branch, true, onBranch)
                    message.stats?.let {
                        TextButton(onClick = onStats) {
                            Text(
                                if (it.replyTokensPerSecond > 0) stringResource(R.string.speed, decimal(it.replyTokensPerSecond)) else stringResource(R.string.details),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

private val ToolRecord.isOpen get() = state == ToolRecord.State.WAITING || state == ToolRecord.State.RUNNING

@Composable
private fun UserBubble(text: String) {
    Surface(
        Modifier.padding(start = 48.dp),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = 28.dp, bottomEnd = 8.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        SelectionContainer { Text(text, Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Reply(message: Message, activeReply: ActiveReply?, asking: String?, onDecide: (String, Approval) -> Unit, loadThumbnail: suspend (Attachment, Int) -> Bitmap?) {
    val content = activeReply?.update?.content ?: message.content
    val thinking = activeReply?.update?.thinking ?: message.thinking

    val steps = activeReply?.steps ?: message.steps
    Steps(steps, active = activeReply != null, asking, onDecide)
    SubAgents(activeReply?.agents.orEmpty(), asking, onDecide)
    if (thinking.isNotBlank()) Thinking(thinking, live = activeReply != null && content.isBlank())
    Attachments(message.attachments, loadThumbnail)
    if (content.isNotBlank()) {
        MarkdownText(content)
    } else if (activeReply != null && thinking.isBlank() && steps.lastOrNull()?.calls.orEmpty().none { it.isOpen }) {
        LoadingIndicator()
    }

    if (activeReply != null) return
    message.error?.let {
        ErrorText(it)
    }
    val stopReason = message.stats?.stopReason
    val note = when {
        message.error != null || stopReason == StopReason.END.name -> null
        stopReason == StopReason.CONTEXT_FULL.name -> R.string.stopped_context
        stopReason == StopReason.LENGTH.name -> R.string.stopped_length
        else -> R.string.stopped
    }
    if (note != null) {
        Text(
            stringResource(note),
            Modifier.padding(vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun Thinking(text: String, live: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(if (live) R.string.thinking_live else R.string.thinking_done),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                )
                Icon(
                    painterResource(R.drawable.ic_expand_more),
                    stringResource(if (expanded) R.string.collapse else R.string.expand),
                    Modifier.rotate(if (expanded) 180f else 0f),
                )
            }
            AnimatedVisibility(expanded) {
                SelectionContainer {
                    Text(
                        text,
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun MarkdownText(text: String) {
    val body = MaterialTheme.typography.bodyLarge
    SelectionContainer {
        Markdown(
            // The old text stays on screen while the new one is parsed, so that streaming does not flicker.
            markdownState = rememberMarkdownState(text, retainState = true),
            modifier = Modifier.fillMaxWidth(),
            typography = markdownTypography(
                h1 = MaterialTheme.typography.headlineSmall,
                h2 = MaterialTheme.typography.titleLarge,
                h3 = MaterialTheme.typography.titleMedium,
                h4 = MaterialTheme.typography.titleSmall,
                h5 = MaterialTheme.typography.titleSmall,
                h6 = MaterialTheme.typography.titleSmall,
                text = body,
            ),
            // The library animates the size of the text, which would redraw the screen without pause during a reply.
            animations = markdownAnimations(animateTextSize = { this }),
            components = markdownComponents(
                codeFence = { MarkdownCodeFence(it.content, it.node, block = { code, language, style -> CodeCard(code, language, style) }) },
                codeBlock = { MarkdownCodeBlock(it.content, it.node, block = { code, language, style -> CodeCard(code, language, style) }) },
            ),
        )
    }
}

@Composable
private fun CodeCard(code: String, language: String?, style: TextStyle) {
    Surface(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(language.orEmpty(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CopyButton(code)
            }
            Box(Modifier.horizontalScroll(rememberScrollState())) {
                Text(code, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), style = style, softWrap = false)
            }
        }
    }
}

@Composable
private fun Versions(item: ThreadMessage, onVersion: (Int) -> Unit) {
    SmallButton(R.drawable.ic_chevron_left, R.string.previous_version, item.version > 0) { onVersion(-1) }
    Text(
        stringResource(R.string.version_of, item.version + 1, item.versionIds.size),
        style = MaterialTheme.typography.labelMedium,
    )
    SmallButton(R.drawable.ic_chevron_right, R.string.next_version, item.version < item.versionIds.lastIndex) { onVersion(1) }
}

@Composable
internal fun CopyButton(text: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    SmallButton(R.drawable.ic_content_copy, R.string.copy, text.isNotEmpty()) {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("", text))) }
    }
}

@Composable
private fun SmallButton(icon: Int, label: Int, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(painterResource(icon), stringResource(label), Modifier.size(18.dp))
    }
}
