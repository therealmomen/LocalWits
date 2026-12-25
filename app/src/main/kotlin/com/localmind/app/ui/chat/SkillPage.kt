package com.localmind.app.ui.chat

import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.localmind.app.R
import com.localmind.app.code.PROJECT_PAGE
import com.localmind.app.code.Projects
import com.localmind.app.ui.code.PageDialog
import com.localmind.app.ui.code.ProjectPage
import com.localmind.data.chat.ToolPage
import com.localmind.skills.SkillStore
import com.localmind.skills.SkillWebClient
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class SkillPageViewModel @Inject constructor(val store: SkillStore, val projects: Projects) : ViewModel()

/** Something that a skill shows to the user, such as a map. */
@Composable
internal fun SkillPage(page: ToolPage, viewModel: SkillPageViewModel = hiltViewModel()) {
    if (page.skill.startsWith(PROJECT_PAGE)) {
        val project = remember(page.skill) { viewModel.projects.open(page.skill.removePrefix(PROJECT_PAGE)) } ?: return
        var whole by rememberSaveable { mutableStateOf(false) }
        key(page) {
            ProjectPage(project, page.url, Modifier.fillMaxWidth().aspectRatio(page.ratio).clip(MaterialTheme.shapes.large))
        }
        TextButton(onClick = { whole = true }) { Text(stringResource(R.string.whole_screen)) }
        if (whole) PageDialog(project, page.url) { whole = false }
        return
    }
    val skills by viewModel.store.skills.collectAsState()
    val skill = skills.find { it.id == page.skill } ?: return // deleted since
    key(page) {
        AndroidView(
            factory = { context ->
                WebView(context).apply {
                    // Otherwise pages that ask for the full height get none.
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    SkillWebClient.prepare(this)
                    webViewClient = object : SkillWebClient(viewModel.store, skill) {
                        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail) = true
                    }
                    // The list must not scroll while the user moves a map.
                    setOnTouchListener { view, _ ->
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                        false
                    }
                    loadUrl(page.url)
                }
            },
            modifier = Modifier
                .padding(bottom = 8.dp)
                .fillMaxWidth()
                .aspectRatio(page.ratio)
                .clip(MaterialTheme.shapes.large),
            onRelease = {
                it.webViewClient = WebViewClient()
                it.destroy()
            },
        )
    }
}
