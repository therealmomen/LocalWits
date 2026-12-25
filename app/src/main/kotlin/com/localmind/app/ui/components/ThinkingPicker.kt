package com.localmind.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.engine.ThinkingLevel

/** Offers what the model can do. [levels] is null while that is not known; [selected] is null for "automatic". */
@Composable
fun ThinkingPicker(
    levels: List<ThinkingLevel>?,
    selected: ThinkingLevel?,
    onSelect: (ThinkingLevel?) -> Unit,
    index: Int,
    count: Int,
    @StringRes body: Int = when {
        levels == null -> R.string.thinking_unknown
        levels.isEmpty() -> R.string.thinking_none
        ThinkingLevel.OFF !in levels -> R.string.thinking_always
        else -> R.string.thinking_body
    },
) {
    val offered = levels ?: ThinkingLevel.entries
    ChoiceCard(
        stringResource(R.string.thinking), stringResource(body),
        choices = if (offered.isEmpty()) emptyList() else listOf(null) + offered,
        selected = selected?.nearestOf(offered),
        onSelect, label = { stringResource(it.label) }, index, count,
    )
}

/** An item of a segmented list that shows all its choices. */
@Composable
fun <T> ChoiceCard(
    title: String, body: String, choices: List<T>, selected: T, onSelect: (T) -> Unit, label: @Composable (T) -> String, index: Int, count: Int,
) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = ListItemDefaults.segmentedShapes(index, count).shape,
        color = cardItemColors().containerColor,
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (choices.isEmpty()) return@Column
            FlowRow(
                Modifier
                    .padding(top = 4.dp)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (choice in choices) {
                    FilterChip(
                        selected = choice == selected,
                        onClick = { onSelect(choice) },
                        label = { Text(label(choice)) },
                        modifier = Modifier.semantics { role = Role.RadioButton },
                    )
                }
            }
        }
    }
}

internal val ThinkingLevel?.label: Int
    @StringRes get() = when (this) {
        null -> R.string.automatic
        ThinkingLevel.OFF -> R.string.thinking_off
        ThinkingLevel.MINIMAL -> R.string.thinking_minimal
        ThinkingLevel.LOW -> R.string.thinking_low
        ThinkingLevel.MEDIUM -> R.string.thinking_medium
        ThinkingLevel.HIGH -> R.string.thinking_high
        ThinkingLevel.MAX -> R.string.thinking_max
    }
