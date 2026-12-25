package com.localmind.app.ui.settings

import com.localmind.app.ui.components.label
import com.localmind.engine.ThinkingLevel
import com.localmind.app.remote.isRemote
import kotlinx.coroutines.flow.map
import com.localmind.data.model.InstalledModel
import com.localmind.app.model.ModelLibrary
import java.util.Locale
import android.Manifest
import android.content.ClipData
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.server.ApiServer
import com.localmind.app.server.ServerStatus
import com.localmind.app.ui.components.ChoiceCard
import com.localmind.app.ui.components.cardItemColors
import com.localmind.data.settings.AppOptions
import com.localmind.data.settings.BatteryMode
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OptionsViewModel @Inject constructor(private val settings: SettingsRepository, private val server: ApiServer, library: ModelLibrary) : ViewModel() {
    /** Those on the phone. */
    val models: StateFlow<List<InstalledModel>> = library.models.map { all -> all.filter { !it.isRemote } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val options: StateFlow<AppOptions?> = settings.options.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val serverStatus: StateFlow<ServerStatus> = server.status

    fun change(change: (AppOptions) -> AppOptions) {
        viewModelScope.launch { settings.changeOptions(change) }
    }

    fun switchServer(on: Boolean) = if (on) server.start() else server.stop()
    fun key(): String = server.key
    fun newKey() = server.newKey()
}

private val unloadChoices = listOf(0, 5, 15, 30, 60)

/** Voice, battery and heat, and the server. */
@Composable
internal fun OptionsSections(viewModel: OptionsViewModel = hiltViewModel()) {
    val options = viewModel.options.collectAsStateWithLifecycle().value ?: return

    SectionTitle(R.string.voice)
    SwitchItem(R.string.read_aloud_always, R.string.read_aloud_always_body, 0, 6, options.readAloud) { on -> viewModel.change { it.copy(readAloud = on) } }
    SwitchItem(R.string.online_speech, R.string.online_speech_body, 1, 6, options.onlineSpeech) { on -> viewModel.change { it.copy(onlineSpeech = on) } }
    ChoiceCard(
        stringResource(R.string.talk_language), stringResource(R.string.talk_language_body), listOf("", "en", "ar"), options.talkLanguage,
        onSelect = { tag -> viewModel.change { it.copy(talkLanguage = tag) } },
        label = { if (it.isEmpty()) stringResource(R.string.talk_language_phone) else Locale.forLanguageTag(it).let { locale -> locale.getDisplayLanguage(locale) } }, 2, 6,
    )
    val models by viewModel.models.collectAsStateWithLifecycle()
    ChoiceCard(
        stringResource(R.string.talk_model), stringResource(R.string.talk_model_body), listOf<Long?>(null) + models.map { it.id }, options.talkModel.takeIf { id -> models.any { it.id == id } },
        onSelect = { id -> viewModel.change { it.copy(talkModel = id) } },
        label = { id -> models.find { it.id == id }?.name ?: stringResource(R.string.talk_model_chat) }, 3, 6,
    )
    ChoiceCard(
        stringResource(R.string.talk_thoughts), stringResource(R.string.talk_thoughts_body), listOf(ThinkingLevel.OFF, ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH), options.talkThinking,
        onSelect = { level -> viewModel.change { it.copy(talkThinking = level) } }, label = { stringResource(it.label) }, 4, 6,
    )
    SwitchItem(R.string.talk_over, R.string.talk_over_body, 5, 6, options.talkOver) { on -> viewModel.change { it.copy(talkOver = on) } }

    SectionTitle(R.string.long_chats)
    SwitchItem(R.string.summarize_long, R.string.summarize_long_body, 0, 1, options.summarizeLongChats) { on -> viewModel.change { it.copy(summarizeLongChats = on) } }

    SectionTitle(R.string.battery_and_heat)
    SwitchItem(R.string.smooth_screen, R.string.smooth_screen_body, 0, 4, options.smoothScreen) { on -> viewModel.change { it.copy(smoothScreen = on) } }
    ChoiceCard(
        stringResource(R.string.battery_mode), stringResource(R.string.battery_mode_body), BatteryMode.entries, options.batteryMode,
        onSelect = { mode -> viewModel.change { it.copy(batteryMode = mode) } },
        label = {
            stringResource(
                when (it) {
                    BatteryMode.AUTO -> R.string.automatic
                    BatteryMode.ON -> R.string.on
                    BatteryMode.OFF -> R.string.off
                },
            )
        },
        1, 4,
    )
    ChoiceCard(
        stringResource(R.string.unload_after), stringResource(R.string.unload_after_body), unloadChoices, options.unloadAfterMinutes,
        onSelect = { minutes -> viewModel.change { it.copy(unloadAfterMinutes = minutes) } },
        label = { if (it == 0) stringResource(R.string.never) else stringResource(R.string.minutes, it) }, 2, 4,
    )
    SwitchItem(R.string.heat_protection, R.string.heat_protection_body, 3, 4, options.heatProtection) { on -> viewModel.change { it.copy(heatProtection = on) } }

    SectionTitle(R.string.channel_downloads)
    ChoiceCard(
        stringResource(R.string.download_connections), stringResource(R.string.download_connections_body), (1..8).toList(), options.downloadConnections,
        onSelect = { count -> viewModel.change { it.copy(downloadConnections = count) } }, label = { it.toString() }, 0, 1,
    )

    ServerSection(options, viewModel)
}

@Composable
private fun ServerSection(options: AppOptions, viewModel: OptionsViewModel) {
    val status by viewModel.serverStatus.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var editingPort by rememberSaveable { mutableStateOf(false) }
    val running = status is ServerStatus.On
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.switchServer(true) }

    fun copy(label: String, text: String) {
        val clip = ClipData.newPlainText(label, text)
        scope.launch { clipboard.setClipEntry(ClipEntry(clip)) }
    }

    SectionTitle(R.string.server)
    val count = if (running) 5 else 4
    SwitchItem(
        stringResource(R.string.server_switch),
        when (val now = status) {
            ServerStatus.Off -> stringResource(R.string.server_switch_body)
            is ServerStatus.On -> stringResource(R.string.server_running)
            is ServerStatus.Failed -> stringResource(R.string.server_start_failed, now.message)
        },
        0, count, running,
    ) { on ->
        if (on && options.serverInNetwork && Build.VERSION.SDK_INT >= 37) permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) else viewModel.switchServer(on)
    }
    (status as? ServerStatus.On)?.let { now ->
        SegmentedListItem(
            onClick = { copy("LocalWits", now.address) },
            shapes = ListItemDefaults.segmentedShapes(1, count), colors = cardItemColors(),
            supportingContent = { Text(now.address) },
            trailingContent = { TextButton(onClick = { copy("LocalWits", now.address) }) { Text(stringResource(R.string.copy)) } },
        ) { Text(stringResource(R.string.server_address)) }
    }
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(count - 3, count), colors = cardItemColors(),
        supportingContent = { Text(stringResource(R.string.server_own_key_body)) },
        trailingContent = { TextButton(onClick = { copy("LocalWits", viewModel.key()) }) { Text(stringResource(R.string.copy)) } },
    ) { Text(stringResource(R.string.server_key)) }
    SwitchItem(
        stringResource(R.string.server_network), stringResource(R.string.server_network_body), count - 2, count, options.serverInNetwork,
    ) { on ->
        // What is open to whom must not change while it runs.
        viewModel.switchServer(false)
        viewModel.change { it.copy(serverInNetwork = on) }
    }
    SegmentedListItem(
        onClick = { editingPort = true },
        shapes = ListItemDefaults.segmentedShapes(count - 1, count), colors = cardItemColors(),
        supportingContent = { Text(options.serverPort.toString()) },
    ) { Text(stringResource(R.string.server_port)) }

    if (editingPort) {
        var text by rememberSaveable { mutableStateOf(options.serverPort.toString()) }
        val port = text.toIntOrNull()?.takeIf { it in 1024..65535 }
        AlertDialog(
            onDismissRequest = { editingPort = false },
            title = { Text(stringResource(R.string.server_port)) },
            text = {
                OutlinedTextField(
                    text, { text = it }, isError = port == null, supportingText = { Text("1024–65535") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.switchServer(false)
                        viewModel.change { it.copy(serverPort = checkNotNull(port)) }
                        editingPort = false
                    },
                    enabled = port != null,
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { editingPort = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
