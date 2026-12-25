package com.localmind.app.ui.chat

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.app.ui.components.EmptyState
import com.localmind.app.ui.components.LaneIcon
import com.localmind.app.ui.components.LargeTitleScaffold
import com.localmind.app.ui.components.cardItemColors
import com.localmind.app.ui.components.withoutBottom

@Composable
internal fun HistoryPane(
    query: String,
    history: History?,
    selectedId: Long?,
    onSearch: (String) -> Unit,
    onOpen: (Long?) -> Unit,
    actions: ConversationActions,
    onExportAll: () -> Unit,
    onImport: () -> Unit,
) {
    LargeTitleScaffold(
        title = stringResource(R.string.app_name),
        actions = { HistoryMenu(canExport = !history?.conversations.isNullOrEmpty(), onExportAll, onImport) },
        floatingActionButton = {
            FloatingActionButton(onClick = { onOpen(null) }, shape = CircleShape) {
                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.new_chat))
            }
        },
    ) { padding ->
        val bottom = padding.calculateBottomPadding()
        Column(Modifier.fillMaxSize().padding(padding.withoutBottom())) {
            SearchField(query, onSearch)
            when {
                history == null -> Unit
                history.conversations.isNotEmpty() -> LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottom + 96.dp),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    itemsIndexed(history.conversations, key = { _, chat -> chat.id }) { index, chat ->
                        val ref = ConversationRef(chat.id, chat.title, chat.pinned)
                        SegmentedListItem(
                            selected = chat.id == selectedId,
                            onClick = { onOpen(chat.id) },
                            shapes = ListItemDefaults.segmentedShapes(index, history.conversations.size),
                            colors = cardItemColors(),
                            modifier = Modifier.animateItem(),
                            overlineContent = {
                                val time = DateUtils.getRelativeTimeSpanString(chat.updatedAt).toString()
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    LaneIcon(chat.online, Modifier.size(16.dp))
                                    Text(if (chat.pinned) stringResource(R.string.pinned_time, time) else time)
                                }
                            },
                            supportingContent = chat.lastMessage?.takeIf { it.isNotBlank() }?.let {
                                { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            },
                            trailingContent = { ConversationMenu(ref, actions) },
                        ) { Text(chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
                history.query.isBlank() -> EmptyState(
                    R.drawable.ic_chat_bubble,
                    stringResource(R.string.no_chats_title),
                    stringResource(R.string.no_chats_body),
                    Modifier.padding(bottom = bottom),
                )
                else -> EmptyState(
                    R.drawable.ic_search,
                    stringResource(R.string.no_results_title),
                    stringResource(R.string.no_results_body, history.query.trim()),
                    Modifier.padding(bottom = bottom),
                )
            }
        }
    }
}

@Composable
private fun SearchField(query: String, onSearch: (String) -> Unit) {
    TextField(
        value = query,
        onValueChange = onSearch,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        placeholder = { Text(stringResource(R.string.search_chats)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
        trailingIcon = if (query.isEmpty()) null else {
            {
                IconButton(onClick = { onSearch("") }) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search))
                }
            }
        },
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun HistoryMenu(canExport: Boolean, onExportAll: () -> Unit, onImport: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_options))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.export_all)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_file_save), null) },
                enabled = canExport,
                onClick = {
                    expanded = false
                    onExportAll()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.import_chats)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_file_open), null) },
                onClick = {
                    expanded = false
                    onImport()
                },
            )
        }
    }
}
