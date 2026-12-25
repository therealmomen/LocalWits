package com.localmind.app.ui.chat

import com.localmind.app.ui.models.dollars
import com.localmind.data.chat.ReplyTotals
import android.os.PowerManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.ui.models.processorText
import com.localmind.app.chat.ActiveReply
import com.localmind.app.model.DeviceStats
import com.localmind.app.model.deviceStats
import com.localmind.app.model.formatBytes
import com.localmind.data.chat.MessageStats
import com.localmind.engine.GenerationStats
import com.localmind.engine.StopReason
import java.util.Locale

/** What happens while the model writes. One line, or everything after a tap. */
@Composable
internal fun LiveStats(reply: ActiveReply) {
    val context = LocalContext.current
    val device by remember { deviceStats(context) }.collectAsStateWithLifecycle(null)
    var expanded by rememberSaveable { mutableStateOf(false) }
    val stats = reply.update?.stats ?: GenerationStats()

    Surface(
        Modifier
            .widthIn(max = ContentWidth)
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val remote = stats.remote
            val readingPrompt = stats.replyTokens == 0
            val toRead = stats.promptTokens - stats.cachedTokens
            Text(
                when {
                    reply.summarizing -> stringResource(R.string.summarizing)
                    reply.doing != null -> reply.doing
                    remote != null && remote.pauseSeconds > 0 -> stringResource(R.string.limit_pause, remote.service, remote.pauseSeconds)
                    readingPrompt && reply.service != null -> stringResource(R.string.waiting_for, reply.service)
                    readingPrompt -> stringResource(R.string.reading_prompt, stats.processedTokens, toRead)
                    // Services tell the size of the context only at the end.
                    reply.service != null && stats.promptTokens == 0 -> stringResource(R.string.speed_and_tokens, decimal(stats.replyTokensPerSecond), stats.replyTokens)
                    else -> stringResource(R.string.live_line, decimal(stats.replyTokensPerSecond), stats.replyTokens, stats.contextUsed * 100 / reply.contextSize)
                },
                style = MaterialTheme.typography.labelLarge,
            )
            if (reply.service != null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(
                progress = {
                    if (readingPrompt) {
                        if (toRead > 0) stats.processedTokens.toFloat() / toRead else 0f
                    } else {
                        stats.contextUsed.toFloat() / reply.contextSize
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (expanded && reply.service != null) {
                // Nothing of this runs on the phone, so its processor and heat do not matter.
                Line(R.string.stat_service, reply.service)
                if (!readingPrompt) Line(R.string.stat_first_token, seconds(stats.firstTokenMillis))
                Line(R.string.stat_time, seconds(stats.replyMillis))
                TotalLines(reply.totals)
            } else if (expanded) {
                Line(R.string.stat_context, stringResource(R.string.of_total, stats.contextUsed.toString(), reply.contextSize.toString()))
                Line(R.string.stat_prompt, speedAndTokens(stats.promptTokensPerSecond, stats.processedTokens))
                Line(R.string.stat_cached, stats.cachedTokens.toString())
                if (!readingPrompt) Line(R.string.stat_first_token, seconds(stats.firstTokenMillis))
                Line(R.string.stat_time, seconds(stats.replyMillis))
                device?.let { DeviceLines(it) }
            }
        }
    }
}

@Composable
private fun DeviceLines(device: DeviceStats) {
    val context = LocalContext.current
    Line(R.string.stat_cpu, stringResource(R.string.cores, decimal(device.busyCores)))
    Line(R.string.stat_app_memory, formatBytes(context, device.appMemory))
    Line(
        R.string.stat_free_memory,
        stringResource(R.string.of_total, formatBytes(context, device.freeMemory), formatBytes(context, device.totalMemory)),
    )
    Line(R.string.stat_battery, stringResource(R.string.battery_value, device.batteryPercent, decimal(device.batteryCelsius)))
    Line(
        R.string.stat_heat,
        stringResource(
            when (device.thermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> R.string.heat_none
                PowerManager.THERMAL_STATUS_LIGHT -> R.string.heat_light
                PowerManager.THERMAL_STATUS_MODERATE -> R.string.heat_moderate
                else -> R.string.heat_severe
            },
        ),
    )
}

/** Everything that was measured for a finished reply. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StatsSheet(stats: MessageStats, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.statistics), style = MaterialTheme.typography.headlineSmall)
            Line(R.string.stat_model, stats.model)
            val more = stats.more
            val service = more?.service
            if (service != null) {
                Line(R.string.stat_service, service)
                more.servedBy?.let { Line(R.string.stat_served_by, it) }
            } else {
                Line(R.string.stat_backend, processorText(stats.backend, stats.threads))
            }
            Line(R.string.stat_reply, speedAndTokens(stats.replyTokensPerSecond, stats.replyTokens))
            Line(R.string.stat_time, seconds(stats.replyMillis))
            Line(R.string.stat_first_token, seconds(stats.firstTokenMillis))
            if (service == null) {
                Line(R.string.stat_prompt, speedAndTokens(stats.promptTokensPerSecond, stats.promptTokens - stats.cachedTokens))
                Line(R.string.stat_prompt_time, seconds(stats.promptMillis))
                Line(R.string.stat_cached, stats.cachedTokens.toString())
            }
            Line(R.string.stat_context, stringResource(R.string.of_total, stats.contextUsed.toString(), stats.contextSize.toString()))
            if (stats.droppedMessages > 0) Line(R.string.stat_dropped, stats.droppedMessages.toString())
            if (more != null && more.guessedTokens > 0) Line(R.string.stat_guessed, more.guessedTokens.toString())
            if (more != null && (service != null || more.rounds > 1)) TotalLines(more)
            Line(
                R.string.stat_end,
                stringResource(
                    when (stats.stopReason) {
                        StopReason.END.name -> R.string.end_finished
                        StopReason.CONTEXT_FULL.name -> R.string.stopped_context
                        StopReason.LENGTH.name -> R.string.stopped_length
                        else -> R.string.stopped
                    },
                ),
            )
        }
    }
}

/** What the whole reply took. */
@Composable
private fun TotalLines(totals: ReplyTotals) {
    if (totals.rounds == 0) return
    if (totals.rounds > 1) Line(R.string.stat_rounds, totals.rounds.toString())
    Line(R.string.tokens_read, totals.promptTokens.toString())
    if (totals.service == null) return Line(R.string.tokens_written, totals.replyTokens.toString())
    if (totals.cachedTokens > 0) Line(R.string.tokens_cached, totals.cachedTokens.toString())
    Line(R.string.tokens_written, totals.replyTokens.toString())
    if (totals.thinkingTokens > 0) Line(R.string.tokens_thinking, totals.thinkingTokens.toString())
    val cost = totals.cost
    Line(R.string.stat_cost, if (cost == null) stringResource(R.string.not_told) else (if (totals.costIsEstimate) "≈ " else "") + dollars(cost))
    if (totals.waitedMillis > 0) Line(R.string.stat_waited, seconds(totals.waitedMillis))
    totals.requestsLeft?.let { Line(R.string.stat_requests_left, left(it, totals.requestsLimit)) }
    totals.tokensLeft?.let { Line(R.string.stat_tokens_left, left(it, totals.tokensLimit)) }
}

@Composable
private fun left(left: Long, limit: Long?) = if (limit == null) left.toString() else stringResource(R.string.of_total, left.toString(), limit.toString())

@Composable
internal fun Line(label: Int, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            stringResource(label),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun speedAndTokens(speed: Float, tokens: Int) = stringResource(R.string.speed_and_tokens, decimal(speed), tokens)

@Composable
private fun seconds(millis: Long) = stringResource(R.string.seconds, decimal(millis / 1000f))

internal fun decimal(value: Float) = String.format(Locale.getDefault(), "%.1f", value)
