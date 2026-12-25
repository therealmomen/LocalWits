package com.localmind.app.ui.components

import android.content.ClipData
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.localmind.app.BuildConfig
import com.localmind.app.R
import com.localmind.app.problems.withoutSecrets
import kotlinx.coroutines.launch

/** What went wrong, ready to be copied. */
@Composable
fun ErrorText(text: String, modifier: Modifier = Modifier) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        SelectionContainer(Modifier.weight(1f, fill = false)) { Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        IconButton(onClick = {
            val copied = "LocalWits ${BuildConfig.VERSION_NAME}: ${withoutSecrets(text)}"
            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("", copied))) }
        }) { Icon(painterResource(R.drawable.ic_content_copy), stringResource(R.string.copy)) }
    }
}
