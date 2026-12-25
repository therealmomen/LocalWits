package com.localmind.app.ui.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.app.download.DownloadProgress
import com.localmind.app.model.formatBytes
import com.localmind.data.model.DownloadState

/** A download with its name, for the page of installed models. */
@Composable
internal fun DownloadCard(progress: DownloadProgress, wifiOnly: Boolean, onPause: () -> Unit, onResume: () -> Unit, onCancel: () -> Unit) {
    Surface(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp, end = 8.dp)) {
            Text(progress.download.name, style = MaterialTheme.typography.labelLarge)
            DownloadControls(progress, wifiOnly, onPause, onResume, onCancel)
        }
    }
}

@Composable
internal fun DownloadControls(progress: DownloadProgress, wifiOnly: Boolean, onPause: () -> Unit, onResume: () -> Unit, onCancel: () -> Unit) {
    val state = progress.download.state
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state == DownloadState.CHECKING) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
            }
            Text(
                statusText(progress, wifiOnly),
                style = MaterialTheme.typography.bodySmall,
                color = if (state == DownloadState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when (state) {
            DownloadState.PAUSED, DownloadState.FAILED -> IconButton(onClick = onResume) {
                Icon(painterResource(R.drawable.ic_play_arrow), stringResource(R.string.resume_download))
            }
            DownloadState.WAITING, DownloadState.RUNNING -> IconButton(onClick = onPause) {
                Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause))
            }
            DownloadState.CHECKING -> Unit
        }
        IconButton(onClick = onCancel) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel_download)) }
    }
}

@Composable
private fun statusText(progress: DownloadProgress, wifiOnly: Boolean): String {
    val context = LocalContext.current
    val download = progress.download
    val amount = stringResource(R.string.of_total, formatBytes(context, progress.bytes), formatBytes(context, download.sizeBytes))
    return when (download.state) {
        DownloadState.WAITING -> stringResource(if (wifiOnly) R.string.download_waits_wifi else R.string.download_waits)
        DownloadState.RUNNING -> {
            if (progress.bytesPerSecond <= 0) return amount
            val seconds = (download.sizeBytes - progress.bytes) / progress.bytesPerSecond
            val left = if (seconds < 60) stringResource(R.string.seconds_left, seconds) else stringResource(R.string.minutes_left, (seconds + 59) / 60)
            "$amount · ${stringResource(R.string.per_second, formatBytes(context, progress.bytesPerSecond))} · $left"
        }
        DownloadState.CHECKING -> stringResource(R.string.download_checking)
        DownloadState.PAUSED -> "${stringResource(R.string.paused)} · $amount"
        DownloadState.FAILED -> download.error.orEmpty()
    }
}
