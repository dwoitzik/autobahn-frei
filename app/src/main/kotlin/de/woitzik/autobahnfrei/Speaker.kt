package de.woitzik.autobahnfrei

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.IOException
import java.util.Locale

/** The voice the user picked: "clip:NAME" for recordings in the app, "tts:NAME" for a voice of the phone, "tts:" for its default. */
object Voices {
    const val DEFAULT = "tts:"
    private fun prefs(c: Context) = c.getSharedPreferences("voice", Context.MODE_PRIVATE)
    fun get(c: Context): String = prefs(c).getString("voice", null) ?: DEFAULT
    fun set(c: Context, voice: String) = prefs(c).edit().putString("voice", voice).apply()

    fun silent(c: Context) = prefs(c).getBoolean("silent", false)
    fun setSilent(c: Context, silent: Boolean) = prefs(c).edit().putBoolean("silent", silent).apply()
}

/** What appears on the Android Auto screen. */
enum class Display {
    NONE, TILE;

    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("voice", Context.MODE_PRIVATE)
        fun get(c: Context) = entries.find { it.name == prefs(c).getString("display", null) } ?: TILE
        fun set(c: Context, d: Display) = prefs(c).edit().putString("display", d.name).apply()
    }
}

/** Speaks announcements and lowers music only while speaking. A missing recording is read by the phone's voice. */
class Speaker(private val context: Context, private val onProblem: () -> Unit = {}) {
    private class Item(val key: String, val text: String, val voice: String)

    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()
    private val queue = ArrayDeque<Item>()
    private var busy = false
    private var player: MediaPlayer? = null
    private var ready = false
    private var failed = false
    private var closed = false
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext, ::init)

    @Synchronized
    private fun init(status: Int) {
        val language = if (status == TextToSpeech.SUCCESS) tts.setLanguage(Locale.GERMANY) else TextToSpeech.ERROR
        if (language < TextToSpeech.LANG_AVAILABLE) {
            Log.w(TAG, "no German voice: status=$status language=$language")
            failed = true
        } else {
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
        }
        next()
    }

    /** German voices of the phone that work without network. Empty until the engine is ready. */
    @Synchronized
    fun phoneVoices(): List<String> = if (!ready) emptyList() else
        tts.voices.orEmpty().filter { it.locale.language == "de" && !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
            .map { it.name }.sorted()

    @Synchronized
    fun say(key: String, text: String, voice: String = Voices.get(context)) {
        queue.addLast(Item(key, text, voice))
        next()
    }

    /** Stops what is being said, for trying out voices. */
    @Synchronized
    fun interrupt() {
        queue.clear()
        player?.release()
        player = null
        if (ready) tts.stop()
        busy = false
    }

    private fun next() {
        if (busy || closed) return
        val item = queue.firstOrNull() ?: return audio.abandonAudioFocusRequest(focus).let { }
        if (item.voice.startsWith("clip:") && play(item)) {
            queue.removeFirst()
            return
        }
        if (failed) {
            queue.clear()
            audio.abandonAudioFocusRequest(focus)
            return onProblem()
        }
        if (!ready) return // init calls again
        queue.removeFirst()
        busy = true
        audio.requestAudioFocus(focus)
        val wanted = item.voice.removePrefix("tts:")
        tts.voice = tts.voices?.find { it.name == wanted } ?: tts.defaultVoice?.takeIf { it.locale.language == "de" } ?: tts.voice
        if (tts.speak(item.text, TextToSpeech.QUEUE_FLUSH, null, item.key) != TextToSpeech.SUCCESS) finished()
    }

    private fun play(item: Item): Boolean {
        val file = "voices/${item.voice.removePrefix("clip:")}/${item.key}.ogg"
        val p = MediaPlayer()
        try {
            context.assets.openFd(file).use { p.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            p.setAudioAttributes(attributes)
            p.setOnCompletionListener { finished(it) }
            p.setOnErrorListener { it, _, _ -> finished(it); true }
            p.prepare()
        } catch (e: IOException) {
            Log.w(TAG, "no recording $file")
            p.release()
            return false
        }
        busy = true
        player = p
        audio.requestAudioFocus(focus)
        p.start()
        return true
    }

    @Synchronized
    private fun finished(p: MediaPlayer? = null) {
        if (p != null) {
            if (p !== player) return // already interrupted
            p.release()
            player = null
        }
        busy = false
        next()
    }

    @Synchronized
    fun close() {
        closed = true
        interrupt()
        tts.shutdown()
        audio.abandonAudioFocusRequest(focus)
    }
}
