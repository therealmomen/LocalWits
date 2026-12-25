package com.localmind.app.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.BuildConfig
import com.localmind.app.R
import com.localmind.app.ui.components.LargeTitleScaffold
import com.localmind.app.ui.components.cardItemColors
import com.localmind.data.settings.ThemeMode

@Composable
fun SettingsScreen(onModelSettings: () -> Unit, onPromptLab: () -> Unit, onBenchmark: () -> Unit, onLicenses: () -> Unit, onProblems: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val appearance = viewModel.appearance.collectAsStateWithLifecycle().value ?: return

    LargeTitleScaffold(stringResource(R.string.tab_settings)) { padding ->
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            SectionTitle(R.string.tab_models)
            LinkItem(R.string.all_models, R.string.all_models_body, 0, 3, onModelSettings)
            LinkItem(R.string.prompt_lab, R.string.prompt_lab_body, 1, 3, onPromptLab)
            LinkItem(R.string.benchmark, R.string.benchmark_body, 2, 3, onBenchmark)

            AccountSection()
            StorageSection()

            SearchSection()

            PrivacySection()
            BackupSection()

            OptionsSections()

            SectionTitle(R.string.appearance)
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(0, 3),
                colors = cardItemColors(),
                supportingContent = { ThemePicker(appearance.themeMode, viewModel::setThemeMode) },
            ) { Text(stringResource(R.string.theme)) }
            SwitchItem(R.string.amoled, R.string.amoled_body, 1, 3, appearance.amoled, viewModel::setAmoled)
            SwitchItem(
                R.string.dynamic_color, R.string.dynamic_color_body, 2, 3,
                appearance.dynamicColor, viewModel::setDynamicColor,
            )

            SectionTitle(R.string.about)
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(0, 3),
                colors = cardItemColors(),
                supportingContent = { Text(BuildConfig.VERSION_NAME) },
            ) { Text(stringResource(R.string.version)) }
            LinkItem(R.string.license, R.string.license_body, 1, 3, onLicenses)
            LinkItem(R.string.problems, R.string.problems_body, 2, 3, onProblems)
        }
    }
}

@Composable
private fun LinkItem(@StringRes title: Int, @StringRes body: Int, index: Int, count: Int, onClick: () -> Unit) {
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = cardItemColors(),
        supportingContent = { Text(stringResource(body)) },
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), null) },
    ) { Text(stringResource(title)) }
}

@Composable
internal fun SectionTitle(@StringRes text: Int) {
    Text(
        stringResource(text),
        Modifier
            .padding(start = 16.dp, top = 16.dp, bottom = 8.dp)
            .semantics { heading() },
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
internal fun SwitchItem(
    @StringRes title: Int, @StringRes body: Int, index: Int, count: Int, checked: Boolean, onChange: (Boolean) -> Unit,
) = SwitchItem(stringResource(title), stringResource(body), index, count, checked, onChange)

@Composable
internal fun SwitchItem(title: String, body: String, index: Int, count: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    SegmentedListItem(
        onClick = { onChange(!checked) },
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = cardItemColors(),
        modifier = Modifier.semantics {
            role = Role.Switch
            toggleableState = ToggleableState(checked)
        },
        supportingContent = { Text(body) },
        trailingContent = { Switch(checked, onCheckedChange = null) },
    ) { Text(title) }
}

@Composable
private fun ThemePicker(selected: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    val modes = ThemeMode.entries
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        modes.forEachIndexed { index, mode ->
            ToggleButton(
                checked = mode == selected,
                onCheckedChange = { onSelect(mode) },
                modifier = Modifier
                    .weight(1f)
                    .semantics { role = Role.RadioButton },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    modes.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
            ) {
                Text(
                    stringResource(
                        when (mode) {
                            ThemeMode.SYSTEM -> R.string.theme_system
                            ThemeMode.LIGHT -> R.string.theme_light
                            ThemeMode.DARK -> R.string.theme_dark
                        },
                    ),
                )
            }
        }
    }
}
