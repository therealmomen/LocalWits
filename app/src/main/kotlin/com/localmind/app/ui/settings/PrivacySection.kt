package com.localmind.app.ui.settings

import com.localmind.data.memory.Memory
import android.app.NotificationManager
import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.agent.McpServers
import com.localmind.app.chat.Responders
import com.localmind.app.di.AppScope
import com.localmind.app.goal.GoalRunner
import com.localmind.app.model.Runners
import com.localmind.app.privacy.AppLock
import com.localmind.app.privacy.OldChats
import com.localmind.app.ui.components.ChoiceCard
import com.localmind.app.ui.components.cardItemColors
import com.localmind.app.ui.privacy.authenticate
import com.localmind.app.ui.privacy.hasScreenLock
import com.localmind.data.SecretStore
import com.localmind.data.hub.HubAccount
import com.localmind.data.settings.Privacy
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PrivacyViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope, // deleting goes on when the user leaves the page
    private val settings: SettingsRepository,
    private val appLock: AppLock,
    private val runners: Runners,
    private val responders: Responders,
    private val goals: GoalRunner,
    private val servers: McpServers,
    private val oldChats: OldChats,
    private val secrets: SecretStore,
    private val hub: HubAccount,
    private val memory: Memory,
) : ViewModel() {
    val privacy: StateFlow<Privacy?> = settings.options.map { it.privacy }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun change(change: (Privacy) -> Privacy) {
        viewModelScope.launch { settings.changeOptions { it.copy(privacy = change(it.privacy)) } }
    }

    /** Only after the user has shown that they can open it again. */
    fun setAppLock(on: Boolean) {
        appLock.open()
        change { it.copy(appLock = on) }
        if (on) clearNotifications()
    }

    fun hideNotificationText(on: Boolean) {
        change { it.copy(hideNotificationText = on) }
        if (on) clearNotifications()
    }

    /** Those with text from before. */
    private fun clearNotifications() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.tag == "goals" || it.tag == "replies" }.forEach { manager.cancel(it.tag, it.id) }
    }

    fun setLocalOnly(on: Boolean) {
        scope.launch {
            settings.changeOptions { it.copy(privacy = it.privacy.copy(localOnly = on)) }
            if (on) {
                responders.of(runners.cloud).run {
                    closeAside()
                    stop()
                }
                goals.interruptCloud()
                runners.cloud.unload()
            }
            servers.reconnect() // each server is now allowed or not
        }
    }

    suspend fun countOld(days: Int): Int = oldChats.count(days)

    fun deleteAfter(days: Int) {
        scope.launch {
            settings.changeOptions { it.copy(privacy = it.privacy.copy(deleteChatsAfterDays = days)) }
            oldChats.delete()
        }
    }

    fun deleteChats() {
        clearNotifications()
        scope.launch { oldChats.deleteAll() }
    }

    fun deleteMemory() {
        scope.launch { memory.clear() }
    }

    fun deleteKeys() {
        secrets.clear()
        hub.signOut()
        scope.launch { servers.disconnectAll() }
    }
}

private enum class Deleting(val title: Int, val body: Int) {
    CHATS(R.string.delete_all_chats, R.string.delete_all_chats_body),
    MEMORY(R.string.delete_all_memory, R.string.delete_all_memory_body),
    KEYS(R.string.delete_all_keys, R.string.delete_all_keys_body),
}

private val lockTimes = listOf(0, 1, 5, 15, Privacy.AT_RESTART)
private val ages = listOf(0, 7, 30, 90)

@Composable
internal fun PrivacySection(viewModel: PrivacyViewModel = hiltViewModel()) {
    val privacy = viewModel.privacy.collectAsStateWithLifecycle().value ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lockError by remember { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<Deleting?>(null) }
    var newAge by remember { mutableStateOf<Pair<Int, Int>?>(null) } // days, and how many chats that concerns

    SectionTitle(R.string.privacy)
    val lockTitle = stringResource(R.string.app_lock)
    val noScreenLock = stringResource(R.string.app_lock_no_screen_lock)
    val count = if (privacy.appLock) 12 else 11
    var index = 0
    SwitchItem(lockTitle, lockError ?: stringResource(R.string.app_lock_body), index++, count, privacy.appLock) { on ->
        lockError = null
        when {
            hasScreenLock(context) -> authenticate(context, lockTitle, { lockError = it }) { viewModel.setAppLock(on) }
            on -> lockError = noScreenLock
            else -> viewModel.setAppLock(false)
        }
    }
    if (privacy.appLock) {
        ChoiceCard(
            stringResource(R.string.lock_again), stringResource(R.string.lock_again_body), lockTimes, privacy.lockAfterMinutes,
            onSelect = { minutes -> viewModel.change { it.copy(lockAfterMinutes = minutes) } },
            label = {
                when (it) {
                    0 -> stringResource(R.string.lock_at_once)
                    Privacy.AT_RESTART -> stringResource(R.string.lock_at_restart)
                    else -> stringResource(R.string.minutes, it)
                }
            },
            index++, count,
        )
    }
    SwitchItem(R.string.local_only, R.string.local_only_body, index++, count, privacy.localOnly, viewModel::setLocalOnly)
    SwitchItem(R.string.ask_before_cloud, R.string.ask_before_cloud_body, index++, count, privacy.askBeforeCloud) { on -> viewModel.change { it.copy(askBeforeCloud = on) } }
    SwitchItem(R.string.cloud_no_memory, R.string.cloud_no_memory_body, index++, count, privacy.cloudWithoutMemory) { on -> viewModel.change { it.copy(cloudWithoutMemory = on) } }
    SwitchItem(R.string.warn_secrets, R.string.warn_secrets_body, index++, count, privacy.warnOfSecrets) { on -> viewModel.change { it.copy(warnOfSecrets = on) } }
    SwitchItem(R.string.clean_photos, R.string.clean_photos_body, index++, count, privacy.cleanPhotos) { on -> viewModel.change { it.copy(cleanPhotos = on) } }
    SwitchItem(R.string.hide_screen, R.string.hide_screen_body, index++, count, privacy.hideScreen) { on -> viewModel.change { it.copy(hideScreen = on) } }
    SwitchItem(R.string.hide_notifications, R.string.hide_notifications_body, index++, count, privacy.hideNotificationText, viewModel::hideNotificationText)
    SwitchItem(R.string.quiet_keyboard, R.string.quiet_keyboard_body, index++, count, privacy.quietKeyboard) { on -> viewModel.change { it.copy(quietKeyboard = on) } }
    SwitchItem(R.string.start_private, R.string.start_private_body, index++, count, privacy.startPrivate) { on -> viewModel.change { it.copy(startPrivate = on) } }
    ChoiceCard(
        stringResource(R.string.delete_old), stringResource(R.string.delete_old_body), ages, privacy.deleteChatsAfterDays,
        onSelect = { days ->
            scope.launch {
                val old = if (days == 0) 0 else viewModel.countOld(days)
                if (old == 0) viewModel.deleteAfter(days) else newAge = days to old
            }
        },
        label = { if (it == 0) stringResource(R.string.never) else stringResource(R.string.days, it) }, index, count,
    )

    for ((place, what) in Deleting.entries.withIndex()) {
        SegmentedListItem(
            onClick = { deleting = what }, shapes = ListItemDefaults.segmentedShapes(place, Deleting.entries.size), colors = cardItemColors(),
            trailingContent = { Icon(painterResource(R.drawable.ic_delete), null, tint = MaterialTheme.colorScheme.error) },
        ) { Text(stringResource(what.title), color = MaterialTheme.colorScheme.error) }
    }

    deleting?.let { what ->
        ConfirmDelete(stringResource(what.title), stringResource(what.body), onDismiss = { deleting = null }) {
            when (what) {
                Deleting.CHATS -> viewModel.deleteChats()
                Deleting.MEMORY -> viewModel.deleteMemory()
                Deleting.KEYS -> viewModel.deleteKeys()
            }
        }
    }
    newAge?.let { (days, old) ->
        ConfirmDelete(stringResource(R.string.delete_old), pluralStringResource(R.plurals.delete_old_question, old, old), onDismiss = { newAge = null }) { viewModel.deleteAfter(days) }
    }
}

@Composable
private fun ConfirmDelete(title: String, body: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    icon = { Icon(painterResource(R.drawable.ic_delete), null) },
    title = { Text(title) },
    text = { Text(body) },
    confirmButton = {
        TextButton(onClick = {
            onConfirm()
            onDismiss()
        }) { Text(stringResource(R.string.delete)) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
)
