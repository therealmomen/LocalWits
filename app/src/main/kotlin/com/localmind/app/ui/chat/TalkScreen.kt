package com.localmind.app.ui.chat

import com.localmind.data.chat.AgentStep
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.voice.Doing
import com.localmind.app.voice.Talk
import com.localmind.app.voice.TalkState
import com.localmind.engine.Smoothness

/** A spoken conversation, on the whole screen. A tap does what makes sense at the moment. */
@Composable
internal fun TalkScreen(talk: Talk, onClose: () -> Unit) {
    val state by talk.state.collectAsStateWithLifecycle()
    val delay by talk.delay.collectAsStateWithLifecycle()
    val runner by talk.runner.collectAsStateWithLifecycle()
    val approval by runner.approvals.pending.collectAsStateWithLifecycle()
    if (state == TalkState.Off) return
    // Android gives the microphone only to what is on the screen.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { talk.pause() }
    val colors = MaterialTheme.colorScheme
    val (title, text, hint) = when (val now = state) {
        is TalkState.Listening -> Triple(R.string.talk_listening, now.heard, R.string.talk_tap_done)
        is TalkState.Thinking -> Triple(now.doing.label, now.detail.ifEmpty { now.question }, R.string.talk_tap_interrupt)
        is TalkState.Speaking -> Triple(null, now.sentence, R.string.talk_tap_interrupt)
        is TalkState.Asking -> Triple(R.string.talk_asking, now.tool, if (now.aloud) R.string.talk_say_yes else R.string.talk_tap_allow)
        is TalkState.Paused -> Triple(R.string.talk_paused, now.reason.orEmpty(), R.string.talk_tap_start)
        TalkState.Off -> return
    }
    fun tap() {
        val now = talk.state.value
        // A tap beside the buttons is no answer.
        if (now is TalkState.Asking || runner.approvals.pending.value != null) return
        if (now is TalkState.Listening && now.heard.isNotBlank()) talk.finishSentence() else if (now !is TalkState.Listening) talk.interrupt()
    }
    // In a window of its own, so that it covers the dock too.
    Dialog(onDismissRequest = onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) { Surface(Modifier.fillMaxSize(), color = colors.surface) {
        val view = LocalView.current
        val light = colors.surface.luminance() > 0.5f
        DisposableEffect(view, light) {
            view.keepScreenOn = true
            (view.parent as? DialogWindowProvider)?.window?.let { WindowCompat.getInsetsController(it, view) }?.run {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
            // This window takes the focus of the main one, but the model may still work at full speed.
            Smoothness.covered(true)
            onDispose {
                view.keepScreenOn = false
                Smoothness.covered(false)
            }
        }
        Column(
            Modifier.fillMaxSize().clickable(onClickLabel = stringResource(hint), onClick = ::tap).safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { VoiceOrb(state, talk.level, talk.words) }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                title?.let { Text(stringResource(it), color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleMedium) }
                Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            }
            approval?.let { asking -> Steps(listOf(AgentStep("", "", listOf(asking.call))), active = true, asking = asking.call.id) { id, answer -> runner.approvals.decide(id, answer) } }
            Text(stringResource(hint), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            delay?.let { Text(stringResource(R.string.talk_delay, decimal(it / 1000f)), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(24.dp)) {
                if (state !is TalkState.Paused) {
                    FilledTonalIconButton(onClick = talk::pause, Modifier.size(64.dp)) { Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause)) }
                }
                FilledTonalIconButton(onClick = onClose, Modifier.size(64.dp)) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close)) }
            }
        }
    } }
}

private val Doing.label
    get() = when (this) {
        Doing.STARTING -> R.string.talk_starting
        Doing.READING -> R.string.talk_reading
        Doing.THINKING -> R.string.talk_thinking
        Doing.SEARCHING -> R.string.talk_searching
        Doing.READING_PAGE -> R.string.talk_reading_page
        Doing.USING_TOOL -> R.string.talk_using
        Doing.READING_RESULT -> R.string.talk_reading_result
        Doing.WRITING -> R.string.talk_writing
    }
