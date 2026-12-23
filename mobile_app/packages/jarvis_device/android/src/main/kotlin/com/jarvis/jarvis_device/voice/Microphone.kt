package com.jarvis.jarvis_device.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Hears the wake word and then one sentence. Sound is only ever kept in memory
 * and never leaves the phone: there is no online recognition to fall back to.
 */
internal class Microphone(
    private val context: Context,
    private val userVoice: UserVoice,
    /** The wake word models do not work on this phone. */
    private val onBroken: () -> Unit,
) : Ears {
    private val main = Handler(Looper.getMainLooper())
    private val focus = AudioFocus(context, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
    private val wakeWord = lazy {
        WakeWord { name -> context.assets.open("wakeword/$name").use { it.readBytes() } }
    }
    private var waiting: WakeWordThread? = null

    /** Both are used only by the thread that holds [wakeWord]. */
    private val interruption = Interruption()
    private var lastSpeaker: Any? = null
    private var sentence: Sentence? = null
    private var language = 0

    override fun waitForWakeWord(onHeard: () -> Unit) {
        close()
        waiting = WakeWordThread(null, true) { onHeard() }.also { it.start() }
    }

    override fun waitForInterruption(
        anyVoice: Boolean, byName: Boolean, onHeard: (byName: Boolean) -> Unit,
    ) {
        close()
        waiting = WakeWordThread(anyVoice, byName, onHeard).also { it.start() }
    }

    /** Changes with the volume and with headphones, which change the echo. */
    private fun speaker(): Any {
        val audio = context.getSystemService(AudioManager::class.java)
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC) to
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.id }.toSet()
    }

    override fun listen(beep: Boolean, onHeard: (Heard) -> Unit) {
        close()
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            return onHeard(Heard.Problem("This phone has no offline speech recognition."))
        }
        val check = try {
            userVoice.check()
        } catch (error: Exception) {
            Log.e("Jarvis", "Could not load the voice check", error)
            return onHeard(Heard.Problem(CANNOT_CHECK))
        }
        sentence = Sentence(beep, check, onHeard).also { it.start() }
    }

    override fun close() {
        waiting?.close()
        waiting = null
        sentence?.close()
        sentence = null
    }

    /** For good. Waits for the thread, which may still be using the models. */
    fun release() {
        close()
        Thread {
            synchronized(wakeWord) { if (wakeWord.isInitialized()) wakeWord.value.close() }
        }.start()
    }

    private inner class WakeWordThread(
        /** Null unless JARVIS is speaking; then whether any voice may interrupt it. */
        private val anyVoice: Boolean?,
        /** Off while JARVIS says its own name. */
        private val byName: Boolean,
        private val onHeard: (byName: Boolean) -> Unit,
    ) : Thread("wake word") {
        @Volatile private var isOpen = true
        private var recorder: AudioRecord? = null

        /** Frees the microphone at once, so speech recognition can have it. */
        fun close() {
            isOpen = false
            synchronized(this) { recorder?.let { runCatching { it.stop() } } }
            interrupt()
        }

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            synchronized(wakeWord) {
                try {
                    wakeWord.value
                } catch (error: Throwable) {
                    // Otherwise the app would crash again each time it is opened.
                    Log.e("Jarvis", "Could not load the wake word models", error)
                    main.post(onBroken)
                    return
                }
                while (isOpen) {
                    hearsUser()?.let { byName ->
                        main.post { onHeard(byName) }
                        return
                    }
                    // Another app may have the microphone. Try again, but not constantly.
                    try {
                        if (isOpen) sleep(RETRY_MS)
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
        }

        /**
         * Whether the user said the wake word, or only talked over JARVIS. Null
         * when it was closed or the microphone stopped working.
         */
        @SuppressLint("MissingPermission") // The service does not start without it.
        private fun hearsUser(): Boolean? {
            val model = wakeWord.value
            model.reset()
            val interruption = interruption.takeIf { anyVoice == true }
            if (interruption != null) {
                val speaker = speaker()
                if (speaker != lastSpeaker) interruption.forget()
                lastSpeaker = speaker
                interruption.nextSentence()
            }
            val recorder = AudioRecord(
                // The one for calls, where Android removes what the phone itself plays.
                if (anyVoice != null) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                else MediaRecorder.AudioSource.VOICE_RECOGNITION,
                WakeWord.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                WakeWord.FRAME * 2 * BUFFERED_FRAMES,
            )
            var echoCanceler: AcousticEchoCanceler? = null
            try {
                synchronized(this) {
                    if (!isOpen || recorder.state != AudioRecord.STATE_INITIALIZED) return null
                    if (anyVoice != null && AcousticEchoCanceler.isAvailable()) {
                        echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)
                        echoCanceler?.enabled = true
                    }
                    recorder.startRecording()
                    this.recorder = recorder
                }
                val frame = ShortArray(WakeWord.FRAME)
                while (isOpen && recorder.read(frame, 0, frame.size) == frame.size) {
                    if (byName && model.score(frame) >= WakeWord.THRESHOLD) return true.takeIf { isOpen }
                    if (interruption?.hears(frame) == true) return false.takeIf { isOpen }
                }
                return null
            } catch (_: IllegalStateException) {
                return null
            } finally {
                echoCanceler?.release()
                synchronized(this) { this.recorder = null }
                recorder.release()
            }
        }
    }

    /** One use of Android's own recognizer, which stops by itself when it gets quiet. */
    private inner class Sentence(
        private val beep: Boolean,
        /** Null when anyone may give commands. */
        private val check: SpeakerCheck?,
        private val onHeard: (Heard) -> Unit,
        private val mayRetry: Boolean = true,
    ) : RecognitionListener {
        private val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        private val giveUp = Runnable { finish(Heard.Nothing) }
        private var isOpen = true

        /** Our own recording of what the recognizer hears, to check the voice. */
        private var recording: Recording? = null
        private var toRecognizer: ParcelFileDescriptor? = null
        private var fromUs: ParcelFileDescriptor? = null

        /** What the recognizer had so far. Some give an empty result at the end. */
        private var soFar = ""

        fun start() {
            focus.take()
            if (check != null) record()
            recognizer.setRecognitionListener(this)
            recognizer.startListening(request())
            main.postDelayed(giveUp, LONGEST_MS)
        }

        private fun record() {
            val (from, to) = ParcelFileDescriptor.createPipe()
            fromUs = from
            toRecognizer = to
            val output = FileOutputStream(to.fileDescriptor)
            recording = Recording(
                onFrame = { frame ->
                    val bytes = ByteBuffer.allocate(frame.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                    bytes.asShortBuffer().put(frame)
                    // It may stop reading before we stop recording.
                    runCatching { output.write(bytes.array()) }
                },
                onEnd = { sound ->
                    // The end of the sound tells the recognizer to finish.
                    runCatching { to.close() }
                    if (sound == null) {
                        logEnd("nobody spoke")
                        main.post { finish(Heard.Nothing) }
                    }
                },
            ).also { it.start() }
        }

        private fun request() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGES[language])
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .apply {
                val sound = fromUs ?: return@apply
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, sound)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(
                    RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT,
                )
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, WakeWord.SAMPLE_RATE)
            }

        fun close() {
            if (!isOpen) return
            isOpen = false
            main.removeCallbacks(giveUp)
            recording?.close()
            recognizer.destroy()
            runCatching { toRecognizer?.close() }
            runCatching { fromUs?.close() }
            focus.giveBack()
        }

        /** Why listening ended. Never the words or the sound. */
        private fun logEnd(why: String) {
            val seconds = recording?.let { it.soFar().size.toFloat() / WakeWord.SAMPLE_RATE }
            Log.i("Jarvis", "Listened: $why, own recording: $seconds s")
        }

        private fun finish(heard: Heard) {
            if (!isOpen) return
            close()
            onHeard(heard)
        }

        override fun onResults(results: Bundle) {
            val words = wordsIn(results).ifEmpty { soFar }
            val check = this.check
            val sound = recording?.soFar()
            if (words.isEmpty()) {
                logEnd("no words")
                return finish(Heard.Nothing)
            }
            if (check == null || sound == null) return finish(Heard.Words(words))
            recording?.close()
            Thread {
                val speaker = runCatching { check.check(sound) }
                logEnd("voice ${speaker.getOrNull()}, score ${check.lastScore}")
                main.post {
                    finish(
                        speaker.fold({ Heard.Words(words, it) }, { Heard.Problem(CANNOT_CHECK) }),
                    )
                }
            }.start()
        }

        override fun onError(error: Int) {
            if (!isOpen) return
            logEnd("recognizer error $error")
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    finish(Heard.Nothing)
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    finish(Heard.Problem("Allow the microphone for JARVIS first."))
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> if (language < LANGUAGES.size - 1) {
                    language++
                    recognizer.startListening(request())
                } else {
                    finish(Heard.Problem("This phone cannot recognize English offline."))
                }
                SpeechRecognizer.ERROR_SERVER_DISCONNECTED, SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                    if (mayRetry) retry() else finish(Heard.Problem("I could not listen just now."))
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> finish(Heard.Problem(download()))
                else -> finish(Heard.Problem("I could not listen just now."))
            }
        }

        /** Android's recognizer sometimes drops out. A new one mostly works. */
        private fun retry() {
            close()
            val next = Sentence(beep, check, onHeard, mayRetry = false)
            sentence = next
            main.postDelayed({ if (sentence === next) next.start() }, RETRY_SENTENCE_MS)
        }

        private fun wordsIn(results: Bundle?) =
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()

        private fun download(): String {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                return "Download offline English in your phone's speech settings first."
            }
            // Its own recognizer, because this one is about to be closed.
            val downloader = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            downloader.triggerModelDownload(request())
            main.postDelayed(downloader::destroy, LONGEST_MS)
            return "Your phone needs to download offline English first. Try again in a few minutes."
        }

        /** A short beep: now you can speak. */
        override fun onReadyForSpeech(params: Bundle?) {
            // The recognizer has its own copy. Ours would keep the pipe open without a reader.
            runCatching { fromUs?.close() }
            if (!beep) return
            recording?.ignoreBeep()
            val tone = try {
                ToneGenerator(AudioManager.STREAM_NOTIFICATION, 60)
            } catch (_: RuntimeException) {
                return // Android has no free sound channel. The beep is not essential.
            }
            tone.startTone(ToneGenerator.TONE_PROP_ACK, BEEP_MS)
            main.postDelayed(tone::release, BEEP_MS * 2L)
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(volume: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(results: Bundle?) {
            wordsIn(results).takeIf { it.isNotEmpty() }?.let { soFar = it }
        }
        override fun onEvent(type: Int, params: Bundle?) = Unit
    }

    private companion object {
        /** Indian English first; other English only if the phone does not offer it. */
        val LANGUAGES = listOf("en-IN", "en-US")
        const val BUFFERED_FRAMES = 8
        const val RETRY_MS = 5_000L
        const val RETRY_SENTENCE_MS = 300L
        const val LONGEST_MS = 15_000L
        const val BEEP_MS = 100
        const val CANNOT_CHECK =
            "I cannot check your voice, so I will not take commands. Open Safety to teach me again."
    }
}
