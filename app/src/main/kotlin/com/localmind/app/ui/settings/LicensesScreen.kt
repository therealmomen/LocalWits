package com.localmind.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val FOLDER = "licenses"

/** The licenses of the app and of everything inside of it, which the build puts into the assets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onClose: () -> Unit) {
    val assets = LocalContext.current.assets
    val names = remember { assets.list(FOLDER).orEmpty().sorted() }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val back = { if (open == null) onClose() else open = null }

    BackHandler(enabled = open != null) { open = null }
    Scaffold(
        topBar = {
            TopAppBar(
                { Text(open?.removeSuffix(".txt") ?: stringResource(R.string.licenses)) },
                navigationIcon = { IconButton(back) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        val name = open
        if (name == null) LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            items(names) { Text(it.removeSuffix(".txt"), Modifier.fillMaxWidth().clickable { open = it }.padding(16.dp)) }
        } else {
            // Some of them have 40,000 lines.
            val lines by produceState(emptyList<String>(), name) {
                value = withContext(Dispatchers.IO) { assets.open("$FOLDER/$name").bufferedReader().readLines() }
            }
            LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
                items(lines) { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
