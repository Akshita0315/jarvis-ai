package com.jarvis.jarvis_device.voice

import com.jarvis.jarvis_device.policy.Confirmation
import com.jarvis.jarvis_device.policy.Origin
import com.jarvis.jarvis_device.policy.PolicyEngine
import com.jarvis.jarvis_device.policy.SpokenAnswer

internal sealed interface Heard {
    data class Words(val text: String) : Heard
    data object Nothing : Heard

    /** Listening is not possible now. [message] is written to be spoken. */
    data class Problem(val message: String) : Heard
}

/** The microphone. Each call replaces the one before; [close] ends it at once. */
internal interface Ears {
    fun waitForWakeWord(onHeard: () -> Unit)
    fun listen(onHeard: (Heard) -> Unit)
    fun close()
}

internal interface Mouth {
    /** Calls [onDone] once it is quiet again, also when speaking failed. */
    fun speak(text: String, onDone: () -> Unit)
    fun silence()
}

/** Turns words into proposed tool calls. This is Flutter, and it is not trusted. */
internal interface Brain {
    fun handle(session: String, words: String, onReply: (String) -> Unit)
}

/**
 * Takes turns between hearing and speaking, so JARVIS never hears itself.
 * Every command needs the wake word first. Use from the main thread.
 */
internal class VoiceLoop(
    private val engine: PolicyEngine,
    private val ears: Ears,
    private val mouth: Mouth,
    private val brain: Brain,
    private val isMediaPlaying: () -> Boolean,
) {
    var isRunning = false
        private set

    /** Goes up with every step, so an answer to an earlier step is ignored. */
    private var step = 0
    private var session: String? = null
    private var question: Confirmation? = null

    /** Waits for the user's answer to [askMore]. */
    private var onAnswer: ((String?) -> Unit)? = null

    /** Sentences still to be said, and whether one is being said now. */
    private val sentences = ArrayDeque<String>()
    private var isSpeaking = false

    fun start() {
        if (isRunning) return
        isRunning = true
        waitForWakeWord()
    }

    fun stop() {
        isRunning = false
        nextStep()
        session?.let(engine::endCommand)
        session = null
        question = null
        mouth.silence()
        answered(null)
    }

    private fun waitForWakeWord() {
        val turn = nextStep()
        ears.waitForWakeWord {
            if (turn == step) {
                // Checked now, because listening pauses whatever is playing.
                val media = isMediaPlaying()
                listenForCommand(media)
            }
        }
    }

    private fun listenForCommand(mediaWasPlaying: Boolean) {
        val turn = nextStep()
        ears.listen { heard ->
            if (turn == step) {
                when (heard) {
                    is Heard.Words -> run(heard.text, mediaWasPlaying)
                    is Heard.Problem -> say(heard.message)
                    Heard.Nothing -> waitForWakeWord()
                }
            }
        }
    }

    private fun run(words: String, mediaWasPlaying: Boolean) {
        nextStep()
        // Null means these words stopped JARVIS, which also stops this loop.
        val id = engine.beginCommand(Origin.VOICE, words, mediaWasPlaying) ?: return stop()
        session = id
        brain.handle(id, words) { reply ->
            if (session == id) {
                engine.endCommand(id)
                session = null
                question = null
                if (reply.isNotBlank()) sentences += reply
                speakNext()
            }
        }
    }

    private fun say(text: String) {
        nextStep()
        sentences += text
        speakNext()
    }

    /** One sentence of a reply that is still arriving. */
    fun say(id: String, sentence: String) {
        if (session != id || question != null || sentence.isBlank()) return
        sentences += sentence
        speakNext()
    }

    private fun speakNext() {
        if (isSpeaking) return
        val next = sentences.removeFirstOrNull()
            // Between sentences, the rest of the reply may still be on its way.
            ?: return if (session == null) waitForWakeWord() else Unit
        isSpeaking = true
        val turn = step
        mouth.speak(next) {
            if (turn == step) {
                isSpeaking = false
                speakNext()
            }
        }
    }

    /**
     * Asks for something that is missing in a command, such as who a message
     * is for. [then] gets the user's words, or null. An answer is never a yes
     * to anything: it only fills in what is proposed next.
     */
    fun askMore(id: String, text: String, then: (String?) -> Unit) {
        if (!isRunning || session != id || question != null || onAnswer != null) return then(null)
        onAnswer = then
        val turn = nextStep()
        mouth.speak(text) { if (turn == step) listenForMore(id) }
    }

    private fun listenForMore(id: String) {
        val turn = nextStep()
        ears.listen { heard ->
            if (turn == step) {
                nextStep()
                val words = (heard as? Heard.Words)?.text
                answered(words?.takeIf { engine.heardMore(id, it) })
            }
        }
    }

    private fun answered(words: String?) {
        val then = onAnswer
        onAnswer = null
        then?.invoke(words)
    }

    /** Reads [asked] out, calls [onHeard] when it ends, then listens for the answer. */
    fun ask(asked: Confirmation, onHeard: () -> Unit) {
        if (!isRunning) return onHeard()
        val turn = nextStep()
        question = asked
        mouth.speak("${asked.action.spoken}. ${SpokenAnswer.prompt(asked.action)}") {
            if (turn == step) {
                onHeard()
                listenForAnswer(asked, ANSWER_TRIES)
            }
        }
    }

    private fun listenForAnswer(asked: Confirmation, triesLeft: Int) {
        val turn = nextStep()
        // The question stays on screen, so it can still be answered by touch.
        if (triesLeft == 0) return
        ears.listen { heard ->
            if (turn == step) {
                nextStep()
                val settled = when (heard) {
                    is Heard.Words -> engine.answerSpoken(asked.id, heard.text)
                    is Heard.Problem -> true
                    Heard.Nothing -> false
                }
                if (!settled) listenForAnswer(asked, triesLeft - 1)
            }
        }
    }

    /** The question was answered, by voice or touch, or ran out of time. */
    fun questionClosed() {
        if (!isRunning || question == null) return
        question = null
        mouth.silence()
        // A command still has its result to say; a practice question does not.
        if (session == null) waitForWakeWord() else nextStep()
    }

    private fun nextStep(): Int {
        ears.close()
        sentences.clear()
        isSpeaking = false
        return ++step
    }

    private companion object {
        const val ANSWER_TRIES = 4
    }
}
