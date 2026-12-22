package de.woitzik.autobahnfrei

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/** Speaks German text and lowers music only while speaking. */
class Speaker(context: Context, private val onProblem: () -> Unit = {}) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()
    private var ready = false
    private var failed = false
    private var waiting: String? = null
    private var open = 0
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext, ::init)

    @Synchronized
    private fun init(status: Int) {
        val language = if (status == TextToSpeech.SUCCESS) tts.setLanguage(Locale.GERMANY) else TextToSpeech.ERROR
        if (language < TextToSpeech.LANG_AVAILABLE) {
            Log.w(TAG, "no German voice: status=$status language=$language")
            failed = true
            onProblem()
            return
        }
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = Unit
            override fun onDone(id: String) = finished()
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = finished()
            override fun onError(id: String, code: Int) = finished()
            override fun onStop(id: String, interrupted: Boolean) = finished()
        })
        ready = true
        waiting?.let(::say)
        waiting = null
    }

    @Synchronized
    fun say(text: String) {
        if (failed) return onProblem()
        if (!ready) { waiting = text; return }
        audio.requestAudioFocus(focus)
        open++
        if (tts.speak(text, TextToSpeech.QUEUE_ADD, null, "a${System.nanoTime()}") != TextToSpeech.SUCCESS) finished()
    }

    @Synchronized
    private fun finished() {
        open = (open - 1).coerceAtLeast(0)
        if (open == 0) audio.abandonAudioFocusRequest(focus)
    }

    @Synchronized
    fun close() {
        tts.shutdown()
        audio.abandonAudioFocusRequest(focus)
    }
}
