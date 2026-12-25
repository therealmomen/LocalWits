package com.localmind.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.localmind.app.R
import com.localmind.data.settings.ToolUse

/** Whether the model gets tools. [supported] is null while no model is known. */
@Composable
fun ToolUsePicker(selected: ToolUse, supported: Boolean?, onSelect: (ToolUse) -> Unit, index: Int, count: Int) = ChoiceCard(
    stringResource(R.string.tools),
    stringResource(if (supported == false) R.string.tools_unsupported else R.string.tools_body),
    ToolUse.entries, selected, onSelect,
    label = {
        stringResource(
            when (it) {
                ToolUse.OFF -> R.string.off
                ToolUse.AUTO -> R.string.tools_auto
                ToolUse.FORCE -> R.string.tools_force
            },
        )
    },
    index, count,
)
