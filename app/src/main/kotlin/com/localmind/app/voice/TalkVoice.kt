package com.localmind.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.localmind.app.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** Speaks one sentence after the other, with a voice that needs no internet. */
@Singleton
class TalkVoice @Inject constructor(@param:ApplicationContext private val context: Context) {
    private var engine: TextToSpeech? = null
    private var language: Locale = Locale.getDefault()
    private val waiting = ConcurrentHashMap<String, String>()
    private val left = MutableStateFlow(0)
    private var number = 0
    private val voices = ConcurrentHashMap<Locale, Voice>()
    private val opening = Mutex()

    private val _sentence = MutableStateFlow<String?>(null)

    /** What is being spoken. */
    val sentence: StateFlow<String?> = _sentence.asStateFlow()

    private val _words = MutableStateFlow(0)

    /** Goes up with each word that is spoken, for what moves on the screen. */
    val words: StateFlow<Int> = _words.asStateFlow()

    /** What was spoken lately, for telling its echo from the user. */
    @Volatile
    var recent: String = ""
        private set

    /** Returns what is missing, or null when it can speak [language]. */
    suspend fun prepare(language: Locale): String? {
        opening.withLock {
            val engine = engine ?: withContext(Dispatchers.Main) { open() } ?: return context.getString(R.string.talk_no_voice)
            this.engine = engine
            this.language = language
            // Asking Google's service for its voices takes seconds.
            if (withContext(Dispatchers.IO) { use(engine, language) }) return null
            return context.getString(R.string.talk_no_language, language.getDisplayLanguage(Locale.getDefault()))
        }
    }

    private suspend fun open(): TextToSpeech? = suspendCancellableCoroutine { waiting ->
        var created: TextToSpeech? = null
        created = TextToSpeech(context) { status ->
            val ready = created?.takeIf { status == TextToSpeech.SUCCESS }
            ready?.setOnUtteranceProgressListener(progress)
            if (waiting.isActive) waiting.resume(ready) else created?.shutdown()
        }
    }

    /** The voice of the user's choice may need the internet; then another one of the language is taken, if there is one. */
    private fun use(engine: TextToSpeech, language: Locale): Boolean {
        voices[language]?.let {
            engine.voice = it
            return true
        }
        return find(engine, language).also { found -> if (found) engine.voice?.let { voices[language] = it } }
    }

    private fun find(engine: TextToSpeech, language: Locale): Boolean {
        if (engine.isLanguageAvailable(language) < TextToSpeech.LANG_AVAILABLE) return false
        engine.language = language
        val chosen = engine.voice
        if (chosen == null || !chosen.isNetworkConnectionRequired) return true
        val offline = engine.voices.orEmpty()
            .filter { it.locale.language == language.language && !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
            .maxByOrNull { it.quality } ?: return false
        engine.voice = offline
        return true
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String) {
            _sentence.value = waiting[id]
        }

        override fun onRangeStart(id: String, start: Int, end: Int, frame: Int) {
            _words.value++
        }

        override fun onDone(id: String) = end(id)
        override fun onStop(id: String, interrupted: Boolean) = end(id)

        @Deprecated("Deprecated in Java")
        override fun onError(id: String) = end(id)
        override fun onError(id: String, errorCode: Int) = end(id)

        private fun end(id: String) {
            if (waiting.remove(id) != null) left.value = waiting.size
        }
    }

    fun say(text: String) {
        val engine = engine ?: return
        // An answer in another language gets the voice of that language, if there is one.
        val arabic = text.count { it in '\u0600'..'\u06FF' } * 2 > text.count { it.isLetter() }
        val wanted = if (arabic) Locale.forLanguageTag("ar") else if (language.language == "ar") Locale.ENGLISH else language
        if (engine.voice?.locale?.let { it.language != wanted.language } != false) use(engine, if (arabic == (language.language == "ar")) language else wanted)
        recent = (recent + " " + text).takeLast(ECHO_CHARS)
        for (part in spokenParts(text, TextToSpeech.getMaxSpeechInputLength() - 1)) {
            val id = "talk-${number++}"
            waiting[id] = part
            left.value = waiting.size
            if (engine.speak(part, TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) progress.onError(id, TextToSpeech.ERROR)
        }
    }

    suspend fun awaitSilence() {
        left.first { it == 0 }
    }

    fun stop() {
        waiting.clear()
        left.value = 0
        engine?.stop()
        _sentence.value = null
        recent = ""
    }

    private companion object {
        const val ECHO_CHARS = 600
    }
}
