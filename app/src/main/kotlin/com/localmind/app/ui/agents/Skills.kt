package com.localmind.app.ui.agents

import com.localmind.app.ui.components.ErrorText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.ui.components.cardItemColors
import com.localmind.app.ui.settings.SectionTitle
import com.localmind.data.agent.AgentSettings
import com.localmind.skills.Skill

@Composable
internal fun Skills(agent: AgentSettings, viewModel: AgentsViewModel) {
    val skills by viewModel.skills.collectAsStateWithLifecycle()
    val secrets by viewModel.secretNames.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    var openSkill by rememberSaveable { mutableStateOf<String?>(null) }

    SectionTitle(R.string.skills)
    skills.forEachIndexed { index, skill ->
        SegmentedListItem(
            onClick = { openSkill = skill.id },
            shapes = ListItemDefaults.segmentedShapes(index, skills.size + 1),
            colors = cardItemColors(),
            supportingContent = {
                if (skill.needsSecret && skill.secret !in secrets) {
                    Text(stringResource(R.string.skill_needs_key), color = MaterialTheme.colorScheme.error)
                } else {
                    Text(skill.description, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            },
            trailingContent = {
                Switch(
                    skill.id !in agent.disabledSkills,
                    { on -> viewModel.change { it.copy(disabledSkills = if (on) it.disabledSkills - skill.id else it.disabledSkills + skill.id) } },
                    Modifier.semantics { contentDescription = skill.name },
                )
            },
        ) { Text(skill.name) }
    }
    SegmentedListItem(
        onClick = { adding = true },
        shapes = ListItemDefaults.segmentedShapes(skills.size, skills.size + 1),
        colors = cardItemColors(),
        leadingContent = { Icon(painterResource(R.drawable.ic_add), null) },
        supportingContent = { Text(stringResource(R.string.add_skill_body)) },
    ) { Text(stringResource(R.string.add_skill)) }

    if (adding) {
        AddSkillDialog(viewModel) {
            viewModel.closeAdding()
            adding = false
        }
    }
    skills.find { it.id == openSkill }?.let { SkillSheet(it, it.secret in secrets, viewModel) { openSkill = null } }
}

@Composable
private fun AddSkillDialog(viewModel: AgentsViewModel, onDismiss: () -> Unit) {
    val state by viewModel.adding.collectAsStateWithLifecycle()
    var address by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) viewModel.importSkill(it) }
    val working = state is SkillAdding.Working
    val done = state as? SkillAdding.Done
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_skill)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (done != null) {
                    Text(stringResource(R.string.skill_added, done.skill.name))
                    return@Column
                }
                Text(stringResource(R.string.add_skill_warning))
                OutlinedTextField(
                    address, { address = it }, label = { Text(stringResource(R.string.skill_address)) }, placeholder = { Text("https://…") },
                    enabled = !working, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedButton(onClick = { picker.launch(null) }, enabled = !working) { Text(stringResource(R.string.skill_folder)) }
                if (working) {
                    Text(stringResource(R.string.skill_working))
                    LinearProgressIndicator()
                }
                (state as? SkillAdding.Failed)?.let { ErrorText(it.message) }
            }
        },
        confirmButton = {
            if (done != null) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
            } else {
                TextButton(onClick = { viewModel.downloadSkill(address) }, enabled = !working && address.isNotBlank()) { Text(stringResource(R.string.skill_download)) }
            }
        },
        dismissButton = { if (done == null) TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkillSheet(skill: Skill, hasSecret: Boolean, viewModel: AgentsViewModel, onDismiss: () -> Unit) {
    var enteringKey by rememberSaveable { mutableStateOf(false) }
    val links = LocalUriHandler.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(skill.name, style = MaterialTheme.typography.headlineSmall)
            Text(skill.description)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (skill.needsSecret) {
                    OutlinedButton(onClick = { enteringKey = true }) { Text(stringResource(if (hasSecret) R.string.skill_key_set else R.string.add_key)) }
                }
                skill.homepage?.let { OutlinedButton(onClick = { links.openUri(it) }) { Text(stringResource(R.string.skill_homepage)) } }
                if (!skill.builtIn) {
                    OutlinedButton(
                        onClick = {
                            viewModel.deleteSkill(skill)
                            onDismiss()
                        },
                    ) { Text(stringResource(R.string.delete_skill)) }
                }
            }
            if (skill.builtIn) Text(stringResource(R.string.skill_built_in), style = MaterialTheme.typography.labelMedium)
            Text(stringResource(R.string.skill_instructions), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            SelectionContainer { Text(skill.instructions, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (enteringKey) {
        var key by remember { mutableStateOf("") } // not saveable, so that it is written nowhere
        AlertDialog(
            onDismissRequest = { enteringKey = false },
            title = { Text(skill.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (skill.secretDescription.isNotEmpty()) Text(skill.secretDescription)
                    SecretField(R.string.server_key, key) { key = it.trim() }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.setSkillSecret(skill, key)
                        enteringKey = false
                    },
                    enabled = key.isNotEmpty(),
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { enteringKey = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
