package com.jarvis.jarvis_device.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

private val ASSISTANT: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ASSISTANT)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()

/** Speaks with Android's own voice, using only voices stored on the phone. */
internal class Voice(context: Context) : Mouth {
    private val main = Handler(Looper.getMainLooper())
    private val focus = AudioFocus(context, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
    private var isReady: Boolean? = null
    private var utterance = 0
    private var text = ""
    private var onStarted: () -> Unit = {}
    private var onDone: (() -> Unit)? = null
    private val giveUp = Runnable { finished(utterance) }
    private val speech: TextToSpeech = TextToSpeech(context) { status ->
        // Posted, because this can run before the constructor has returned.
        main.post { prepare(status == TextToSpeech.SUCCESS) }
    }

    private fun prepare(works: Boolean) {
        isReady = works
        if (works) {
            speech.setAudioAttributes(ASSISTANT)
            speech.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(id: String) {
                        main.post { if (id.toInt() == utterance) onStarted() }
                    }
                    override fun onDone(id: String) = ended(id)
                    @Deprecated("Replaced in Android, but still abstract")
                    override fun onError(id: String) = ended(id)
                    override fun onError(id: String, code: Int) = ended(id)
                },
            )
            speech.language = Locale.ENGLISH
            val offline = speech.voices.orEmpty()
                .filter { it.locale.language == "en" && !it.isNetworkConnectionRequired }
                .filter { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            (offline.firstOrNull { it.locale.country == "IN" } ?: offline.firstOrNull())
                ?.let { speech.voice = it }
        }
        if (onDone != null) start()
    }

    override fun speak(text: String, onStarted: () -> Unit, onDone: () -> Unit) {
        silence()
        this.text = text
        this.onStarted = onStarted
        this.onDone = onDone
        if (isReady != null) start()
        // Speech that never reports back must not leave JARVIS deaf.
        main.postDelayed(giveUp, SLOWEST_START_MS + text.length * SLOWEST_LETTER_MS)
    }

    private fun start() {
        focus.take()
        val id = utterance
        val works = isReady == true &&
            speech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "$id") == TextToSpeech.SUCCESS
        if (!works) finished(id)
    }

    /** Waits a moment, so the microphone does not catch the last words. */
    private fun ended(id: String) {
        main.postDelayed({ finished(id.toInt()) }, ECHO_MS)
    }

    private fun finished(id: Int) {
        if (id != utterance) return
        val done = onDone
        silence()
        done?.invoke()
    }

    override fun hush(onQuiet: () -> Unit) {
        silence()
        main.postDelayed(onQuiet, ECHO_MS)
    }

    override fun silence() {
        utterance++
        onStarted = {}
        onDone = null
        main.removeCallbacks(giveUp)
        if (isReady == true) speech.stop()
        focus.giveBack()
    }

    fun release() {
        silence()
        speech.shutdown()
    }

    private companion object {
        const val ECHO_MS = 300L
        const val SLOWEST_START_MS = 10_000L
        const val SLOWEST_LETTER_MS = 150L
    }
}

/** Asks other apps to pause or get quieter for a moment. */
internal class AudioFocus(context: Context, gain: Int) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val request = AudioFocusRequest.Builder(gain).setAudioAttributes(ASSISTANT).build()

    fun take() {
        audio.requestAudioFocus(request)
    }

    fun giveBack() {
        audio.abandonAudioFocusRequest(request)
    }
}

/** Whether a call is ringing or going on, in any app. */
internal fun isInCall(context: Context) =
    context.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL

/**
 * Whether media, a game or a call is coming out of a speaker, where its words
 * could be mistaken for the user's. Bluetooth audio counts as a speaker,
 * because Android does not say whether it is a headset.
 */
internal fun isPlayingAloud(context: Context): Boolean {
    val audio = context.getSystemService(AudioManager::class.java)
    val inEars = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_HEARING_AID,
    )
    if (audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in inEars }) return false
    val spoken = setOf(
        AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN,
        AudioAttributes.USAGE_VOICE_COMMUNICATION,
    )
    return audio.activePlaybackConfigurations.any { it.audioAttributes.usage in spoken }
}
