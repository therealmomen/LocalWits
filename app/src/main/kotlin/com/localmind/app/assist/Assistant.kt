package com.localmind.app.assist

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import com.localmind.app.di.AppScope
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** What was on the screen when the assistant was opened. It is kept only until the assistant closes, and used only when the user adds it. */
class ScreenText(val app: String, val text: String)

@Singleton
class ScreenContext @Inject constructor() {
    private val _screen = MutableStateFlow<ScreenText?>(null)
    val screen: StateFlow<ScreenText?> = _screen.asStateFlow()

    fun set(screen: ScreenText?) {
        _screen.value = screen
    }
}

/** Makes LocalWits a possible assistant of the phone. Android itself opens the session. */
class AssistantService : VoiceInteractionService()

@AndroidEntryPoint
class AssistantSessionService : VoiceInteractionSessionService() {
    @Inject lateinit var screens: ScreenContext
    @Inject lateinit var settings: SettingsRepository
    @Inject @AppScope lateinit var scope: CoroutineScope

    override fun onNewSession(args: Bundle?): VoiceInteractionSession = Session(this)

    private inner class Session(context: Context) : VoiceInteractionSession(context) {
        override fun onPrepareShow(args: Bundle?, showFlags: Int) {
            super.onPrepareShow(args, showFlags)
            setUiEnabled(false) // the window is an activity
        }

        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            screens.set(null)
            startAssistantActivity(AssistActivity.intent(context, AssistActivity.LISTEN))
        }

        override fun onHandleAssist(state: AssistState) {
            val structure = state.assistStructure
            if (structure == null) return
            if (state.index > 0) return // with two apps on the screen, the one in use comes first
            scope.launch {
                if (!settings.options.first().readScreen) return@launch
                val name = structure.activityComponent?.packageName.orEmpty()
                if (name == packageName) return@launch
                val label = try {
                    packageManager.getApplicationLabel(packageManager.getApplicationInfo(name, 0)).toString()
                } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                    name
                }
                val text = textOf(structure)
                if (text.isNotBlank()) screens.set(ScreenText(label, text))
            }
        }
    }
}

private const val MAX_SCREEN = 6_000

/** The visible text, from top to bottom. Passwords are left out. */
private fun textOf(structure: AssistStructure): String {
    val lines = mutableListOf<String>()
    fun read(node: AssistStructure.ViewNode) {
        if (node.visibility != android.view.View.VISIBLE || node.isAssistBlocked || isPassword(node.inputType)) return
        val text = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
        if (text.isNotEmpty() && lines.lastOrNull() != text) lines += text
        for (i in 0 until node.childCount) read(node.getChildAt(i))
    }
    for (i in 0 until structure.windowNodeCount) read(structure.getWindowNodeAt(i).rootViewNode)
    val address = generateSequence(0) { it + 1 }.take(structure.windowNodeCount).mapNotNull { structure.getWindowNodeAt(it).rootViewNode.webDomain }.firstOrNull()
    return (listOfNotNull(address) + lines).joinToString("\n").take(MAX_SCREEN)
}

internal fun isPassword(inputType: Int): Boolean {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

/**
 * Android asks every assistant for a speech recogniser, and may make it the one of the phone. So this hands everything on to the
 * recogniser that is on the phone already, and other apps keep working.
 */
class AssistantRecognition : RecognitionService() {
    private var recognizer: SpeechRecognizer? = null

    override fun onStartListening(intent: Intent, listener: Callback) {
        recognizer?.destroy()
        val created = otherRecognizer(this)
        if (created == null) return listener.error(SpeechRecognizer.ERROR_CLIENT)
        recognizer = created
        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = listener.readyForSpeech(params ?: Bundle())
            override fun onBeginningOfSpeech() = listener.beginningOfSpeech()
            override fun onRmsChanged(rmsdB: Float) = listener.rmsChanged(rmsdB)
            override fun onBufferReceived(buffer: ByteArray?) = listener.bufferReceived(buffer ?: ByteArray(0))
            override fun onEndOfSpeech() = listener.endOfSpeech()
            override fun onError(error: Int) = listener.error(error)
            override fun onResults(results: Bundle?) = listener.results(results ?: Bundle())
            override fun onPartialResults(partialResults: Bundle?) = listener.partialResults(partialResults ?: Bundle())
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        created.startListening(Intent(intent).setAction(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).setComponent(null))
    }

    override fun onStopListening(listener: Callback) {
        recognizer?.stopListening()
    }

    override fun onCancel(listener: Callback) {
        recognizer?.cancel()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }
}

/** A recogniser that is not the one of this app, which would only call itself. The one that works offline comes first. */
internal fun otherRecognizer(context: Context, online: Boolean = true): SpeechRecognizer? {
    if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
    if (!online) return null
    val other = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).firstOrNull { it.serviceInfo.packageName != context.packageName } ?: return null
    return SpeechRecognizer.createSpeechRecognizer(context, ComponentName(other.serviceInfo.packageName, other.serviceInfo.name))
}

/** A tile in the quick settings that opens the assistant over any app. */
class AssistTile : TileService() {
    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") // the new way exists only since Android 14
    override fun onClick() {
        val intent = AssistActivity.intent(this, AssistActivity.LISTEN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else startActivityAndCollapse(intent)
    }
}
