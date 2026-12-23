package com.jarvis.jarvis_device

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.jarvis.jarvis_device.voice.Recording
import com.jarvis.jarvis_device.voice.UserVoice
import com.jarvis.jarvis_device.voice.VoiceFeatures
import com.jarvis.jarvis_device.voice.Voiceprint
import com.jarvis.jarvis_device.voice.WakeWord
import com.jarvis.jarvis_device.voice.dot
import java.io.IOException

/** Learns the user's voice from sentences they read aloud. No sound is saved. */
class LearnVoiceActivity : Activity() {
    private val safety by lazy { Safety.get(this) }
    private val main = Handler(Looper.getMainLooper())
    private val voices = mutableListOf<FloatArray>()
    private var recording: Recording? = null
    private var isOpen = false

    override fun onStart() {
        super.onStart()
        isOpen = true
        voices.clear()
        // Only one of us can use the microphone.
        safety.voice?.stop()
        explain()
    }

    /** Leaving starts over: half a voice is no use. */
    override fun onStop() {
        super.onStop()
        isOpen = false
        recording?.close()
        main.removeCallbacksAndMessages(null)
        if (!safety.store.stopped) safety.voice?.start()
    }

    private fun explain() = showPage {
        text("Teach JARVIS your voice", 28f)
        text(
            "You will read ${SENTENCES.size} short sentences, one after the other. Be somewhere " +
                "quiet, hold the phone as usual and speak as usual. Afterwards JARVIS ignores " +
                "other voices.",
        )
        text(
            "Only numbers that describe your voice are kept, encrypted on this phone. A good " +
                "recording of you can still fool JARVIS.",
        )
        if (!safety.userVoice.hasModel) {
            text("This first downloads a ${UserVoice.MEGABYTES} MB file, once. You need the internet.")
        }
        button("Start") { prepare() }
        button("Not now") { finish() }
    }

    private fun prepare() {
        showPage { text("One moment...", 22f) }
        Thread {
            val problem = try {
                safety.userVoice.download()
                safety.userVoice.model()
                null
            } catch (error: IOException) {
                "The download did not work. Check the internet and try again."
            } catch (error: Exception) {
                Log.e("Jarvis", "Could not load the voice model", error)
                "This phone cannot recognize voices."
            }
            main.post { if (isOpen) if (problem == null) listen() else explainProblem(problem) }
        }.start()
    }

    private fun explainProblem(problem: String) = showPage {
        text(problem, 22f)
        button("Close") { finish() }
    }

    private fun listen(hint: String = "") {
        showPage {
            text("${voices.size + 1} of ${SENTENCES.size}")
            text(SENTENCES[voices.size], 28f)
            text(hint.ifEmpty { "Read it aloud now." })
        }
        recording = Recording { sound -> learnFrom(sound) }.also { it.start() }
    }

    /** Runs on the recording's thread. */
    private fun learnFrom(sound: ShortArray?) {
        val speech = VoiceFeatures.speechOnly(sound ?: ShortArray(0))
        val voice = if (speech.size < SHORTEST) null else safety.userVoice.model().voiceIn(speech)
        main.post {
            if (!isOpen) return@post
            when {
                voice == null -> listen("I did not hear enough. Please read it again.")
                voices.isNotEmpty() && (voice dot Voiceprint.mean(voices)) < SAME_VOICE ->
                    listen("That sounded different from the others. Please read it again.")
                else -> {
                    voices += voice
                    if (voices.size < SENTENCES.size) listen() else save()
                }
            }
        }
    }

    private fun save() {
        safety.userVoice.learn(Voiceprint.from(voices))
        voices.clear()
        if (!safety.store.stopped) safety.voice?.start()
        showPage {
            text("JARVIS knows your voice", 28f)
            text("Try it now: say \"Hey JARVIS\", wait for the beep, and say \"turn on the torch\".")
            text(
                "If JARVIS never reacts to you, choose Forget my voice in Safety. Then everything " +
                    "works as before.",
            )
            button("Done") { finish() }
        }
    }

    internal companion object {
        private const val SAME_VOICE = 0.3f
        private const val SHORTEST = WakeWord.SAMPLE_RATE * 4 / 5
        private val SENTENCES = listOf(
            "Hey Jarvis, what is the weather like today?",
            "Open WhatsApp and read my new messages.",
            "Set an alarm for half past six tomorrow morning.",
            "Search for the best places to eat near the station.",
            "Turn the volume down and play the next song.",
            "Send a message to my friend saying I will be late.",
            "Remind me to call the bank at three in the afternoon.",
            "What is on my calendar for the rest of this week?",
            "How much battery does my phone have left?",
            "Yes, send it now, and then go back home.",
        )

        fun intent(context: Context) = Intent(context, LearnVoiceActivity::class.java)
    }
}
