package com.localmind.app.voice

import com.localmind.app.assist.otherRecognizer
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.localmind.app.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Turns speech into text with the recogniser of the phone. All calls belong on the main thread. */
class SpeechInput(private val context: Context, private val onError: (String) -> Unit) {
    private var recognizer: SpeechRecognizer? = null
    private val _text = MutableStateFlow<String?>(null)

    /** What was understood so far; null while not listening. */
    val text: StateFlow<String?> = _text.asStateFlow()

    private val _level = MutableStateFlow(0f)

    /** How loud it is, from 0 to 1. */
    val level: StateFlow<Float> = _level.asStateFlow()

    /** [online] allows a recogniser that may send the sound to its maker. */
    fun start(online: Boolean, language: Locale = Locale.getDefault(), onResult: (String) -> Unit) {
        stop()
        val created = otherRecognizer(context, online)
            ?: return onError(context.getString(if (!online && otherRecognizer(context)?.also { it.destroy() } != null) R.string.speech_only_online else R.string.speech_missing))
        recognizer = created
        _text.value = ""
        created.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(partialResults: Bundle?) {
                best(partialResults)?.let { _text.value = it }
            }

            override fun onResults(results: Bundle?) {
                val text = best(results) ?: _text.value.orEmpty()
                stop()
                if (text.isNotBlank()) onResult(text)
            }

            override fun onError(error: Int) {
                val text = _text.value.orEmpty()
                stop()
                when {
                    text.isNotBlank() -> onResult(text)
                    error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onError(context.getString(R.string.speech_nothing))
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
                        onError(context.getString(R.string.speech_language))
                    else -> onError(context.getString(R.string.speech_failed, error))
                }
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                _level.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        created.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
        )
    }

    /** Ends the sentence now; the result still arrives. */
    fun finish() {
        recognizer?.stopListening()
    }

    fun stop() {
        recognizer?.destroy()
        recognizer = null
        _text.value = null
        _level.value = 0f
    }

    private fun best(results: Bundle?) = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
}

/** Reads replies aloud with the voice of the phone. */
@Singleton
class Speaker @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val _speaking = MutableStateFlow<Long?>(null)
    private var engine: TextToSpeech? = null
    private var ready = false
    private var waiting: Pair<Long, String>? = null

    /** The id of the message that is being read. */
    val speaking: StateFlow<Long?> = _speaking.asStateFlow()

    @Synchronized
    fun speak(messageId: Long, text: String) {
        val spoken = spokenText(text)
        if (spoken.isBlank()) return
        _speaking.value = messageId
        waiting = messageId to spoken
        if (ready) return speakWaiting()
        if (engine == null) {
            engine = TextToSpeech(context) { status ->
                synchronized(this) {
                    ready = status == TextToSpeech.SUCCESS
                    if (ready) speakWaiting() else forget()
                }
            }
        }
    }

    private fun forget() {
        engine?.shutdown()
        engine = null
        _speaking.value = null
    }

    private fun speakWaiting() {
        val (id, text) = waiting ?: return
        waiting = null
        val engine = engine ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit
            override fun onDone(utteranceId: String) = end(utteranceId)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) = end(utteranceId)
            override fun onError(utteranceId: String, errorCode: Int) = end(utteranceId)
            private fun end(utteranceId: String) {
                if (utteranceId == "$id/last") _speaking.compareAndSet(id, null)
            }
        })
        val arabic = text.count { it in '\u0600'..'\u06FF' } > text.count { it in 'a'..'z' || it in 'A'..'Z' }
        val language = if (arabic) Locale.forLanguageTag("ar") else Locale.getDefault()
        if (engine.isLanguageAvailable(language) >= TextToSpeech.LANG_AVAILABLE) engine.language = language
        val parts = spokenParts(text, TextToSpeech.getMaxSpeechInputLength() - 1)
        engine.stop()
        parts.forEachIndexed { index, part ->
            engine.speak(part, TextToSpeech.QUEUE_ADD, null, if (index == parts.lastIndex) "$id/last" else "$id/$index")
        }
    }

    @Synchronized
    fun stop() {
        waiting = null
        engine?.stop()
        _speaking.value = null
    }
}

/** A reply without the signs of Markdown, which nobody wants to hear. */
internal fun spokenText(markdown: String): String = markdown
    .replace(Regex("```.*?(```|$)", RegexOption.DOT_MATCHES_ALL), " ")
    .replace(Regex("!?\\[([^]]*)]\\([^)]*\\)"), "$1")
    .replace(Regex("(?m)^\\s*(#{1,6}|[-*+>]|\\|)\\s*"), "")
    .replace(Regex("(?m)^[\\s|:-]+$"), "")
    .replace(Regex("[*`#]+"), "").replace(Regex("[_|]+"), " ")
    .replace(Regex("[ \\t]+"), " ").replace(Regex("\\s*\\n\\s*"), "\n").trim()

/** Android reads only a few thousand characters at once. */
internal fun spokenParts(text: String, limit: Int): List<String> {
    val parts = mutableListOf<String>()
    var rest = text
    while (rest.length > limit) {
        val end = rest.lastIndexOfAny(charArrayOf('.', '!', '?', '\n', '؟', '。'), limit - 1).takeIf { it > limit / 4 }?.plus(1)
            ?: rest.lastIndexOf(' ', limit - 1).takeIf { it > 0 } ?: limit
        parts += rest.substring(0, end)
        rest = rest.substring(end)
    }
    return (parts + rest).filter { it.isNotBlank() }
}
