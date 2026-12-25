package com.localmind.app.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.ui.catalog.shortNumber
import com.localmind.app.ui.chat.Line
import com.localmind.app.ui.chat.decimal
import com.localmind.data.model.Usage
import com.localmind.data.model.UsageDao
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class Period(val label: Int, val days: Long) { TODAY(R.string.today, 1), WEEK(R.string.last_week, 7), MONTH(R.string.last_month, 30), ALL(R.string.all_time, 100_000) }

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class UsageViewModel @Inject constructor(private val dao: UsageDao) : ViewModel() {
    val period = MutableStateFlow(Period.WEEK)
    val usage: StateFlow<List<Usage>?> = period.flatMapLatest { dao.observe(LocalDate.now().toEpochDay() - it.days + 1) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun clear() {
        viewModelScope.launch { dao.clear() }
    }
}

/** Adds up the days. */
internal fun List<Usage>.sum(): Usage = reduce { a, b ->
    a.copy(
        requests = a.requests + b.requests, promptTokens = a.promptTokens + b.promptTokens, cachedTokens = a.cachedTokens + b.cachedTokens, replyTokens = a.replyTokens + b.replyTokens,
        thinkingTokens = a.thinkingTokens + b.thinkingTokens, replyMillis = a.replyMillis + b.replyMillis, promptMillis = a.promptMillis + b.promptMillis,
        cost = if (a.cost == null) b.cost else a.cost!! + (b.cost ?: 0.0),
    )
}

/** What the models did: money and limits matter with a service, time and speed on the phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UsageSheet(onDismiss: () -> Unit, viewModel: UsageViewModel = hiltViewModel()) {
    var cloud by rememberSaveable { mutableStateOf(false) }
    val period by viewModel.period.collectAsStateWithLifecycle()
    val all by viewModel.usage.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.usage), style = MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!cloud, { cloud = false }, { Text(stringResource(R.string.on_this_phone)) })
                FilterChip(cloud, { cloud = true }, { Text(stringResource(R.string.online)) })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in Period.entries) FilterChip(period == choice, { viewModel.period.value = choice }, { Text(stringResource(choice.label)) })
            }
            val rows = all.orEmpty().filter { it.service.isNotEmpty() == cloud }
            if (rows.isEmpty()) {
                if (all != null) Text(stringResource(R.string.usage_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            Numbers(rows.sum(), cloud)
            for ((_, days) in rows.groupBy { it.service to it.model }.entries.sortedByDescending { (_, days) -> days.sumOf { it.replyTokens } }) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                val sum = days.sum()
                Text(sum.model, style = MaterialTheme.typography.titleMedium)
                if (cloud) Text(sum.service, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Numbers(sum, cloud)
            }
            if (cloud) Text(stringResource(R.string.usage_cost_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = viewModel::clear) { Text(stringResource(R.string.usage_clear)) }
        }
    }
}

@Composable
private fun Numbers(sum: Usage, cloud: Boolean) {
    Line(R.string.usage_requests, sum.requests.toString())
    if (cloud) Line(R.string.stat_cost, sum.cost?.let(::dollars) ?: stringResource(R.string.not_told))
    Line(R.string.tokens_read, shortNumber(sum.promptTokens))
    if (sum.cachedTokens > 0) Line(if (cloud) R.string.tokens_cached else R.string.stat_cached, shortNumber(sum.cachedTokens))
    Line(R.string.tokens_written, shortNumber(sum.replyTokens))
    if (sum.thinkingTokens > 0) Line(R.string.tokens_thinking, shortNumber(sum.thinkingTokens))
    if (sum.replyMillis > 0) Line(R.string.usage_speed, stringResource(R.string.speed, decimal(sum.replyTokens * 1000f / sum.replyMillis)))
    if (!cloud) {
        val read = sum.promptTokens - sum.cachedTokens
        if (sum.promptMillis > 0 && read > 0) Line(R.string.usage_prompt_speed, stringResource(R.string.speed, decimal(read * 1000f / sum.promptMillis)))
        Line(R.string.usage_time, stringResource(R.string.minutes_value, decimal((sum.replyMillis + sum.promptMillis) / 60_000f)))
    }
}
