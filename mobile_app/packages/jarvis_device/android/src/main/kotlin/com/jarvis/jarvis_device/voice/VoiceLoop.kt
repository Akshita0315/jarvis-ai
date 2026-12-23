package com.jarvis.jarvis_device.voice

import com.jarvis.jarvis_device.policy.Confirmation
import com.jarvis.jarvis_device.policy.Origin
import com.jarvis.jarvis_device.policy.PolicyEngine
import com.jarvis.jarvis_device.policy.SpokenAnswer

internal sealed interface Heard {
    data class Words(val text: String, val speaker: Speaker = Speaker.SURE) : Heard
    data object Nothing : Heard

    /** Listening is not possible now. [message] is written to be spoken. */
    data class Problem(val message: String) : Heard
}

/** The microphone. Each call replaces the one before; [close] ends it at once. */
internal interface Ears {
    fun waitForWakeWord(onHeard: () -> Unit)

    /**
     * While JARVIS speaks. With [byName] it notices the wake word, and with
     * [anyVoice] someone who just starts talking. What they say is not
     * recognized.
     */
    fun waitForInterruption(anyVoice: Boolean, byName: Boolean, onHeard: (byName: Boolean) -> Unit)
    fun listen(beep: Boolean, onHeard: (Heard) -> Unit)
    fun close()
}

internal interface Mouth {
    /** Calls [onDone] once it is quiet again, also when speaking failed. */
    fun speak(text: String, onStarted: () -> Unit = {}, onDone: () -> Unit)
    fun silence()

    /** Goes silent, and calls [onQuiet] when the room should be too. */
    fun hush(onQuiet: () -> Unit)
}

/** Turns words into proposed tool calls. This is Flutter, and it is not trusted. */
internal interface Brain {
    /** An empty reply means that the words were not meant for JARVIS. */
    fun handle(session: String, words: String, onReply: (reply: String, ok: Boolean) -> Unit)
}

/**
 * Takes turns between hearing and speaking. A conversation starts with the
 * wake word; after a reply JARVIS listens on for a while without it.
 *
 * The user can cut in while JARVIS works or speaks. That only makes it stop
 * and listen: words are recognized only once it is quiet, so nothing it reads
 * out can become a command. Questions that need a yes cannot be cut short.
 * Use from the main thread.
 */
internal class VoiceLoop(
    private val engine: PolicyEngine,
    private val ears: Ears,
    private val mouth: Mouth,
    private val brain: Brain,
    private val isMediaPlaying: () -> Boolean,
    /** Whether the user wants conversations, and they are possible now. */
    private val mayListenOn: () -> Boolean,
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

    /**
     * How many more times to listen without the wake word. Silence, failed
     * commands and talk that was not meant for JARVIS use them up, so a
     * television in the room cannot keep a conversation going.
     */
    private var chances = 0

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
                chances = CHANCES
                // Its name is enough to end that, because "stop" is hard to hear
                // while a video plays.
                listenForCommand(media, hasStopped = engine.stopScrolling())
            }
        }
    }

    /** With [hasStopped], the name has just ended the scrolling, so "stop" means only that. */
    private fun listenForCommand(mediaWasPlaying: Boolean, hasStopped: Boolean = false) {
        val turn = nextStep()
        ears.listen(beep = true) { heard ->
            if (turn == step) {
                when (heard) {
                    is Heard.Words -> when (heard.speaker) {
                        // Others are ignored without a word.
                        Speaker.OTHER -> waitForWakeWord()
                        Speaker.UNSURE -> askAgain { listenForCommand(mediaWasPlaying, hasStopped) }
                        // "Stop" is not among these: after the wake word it turns JARVIS off.
                        else -> {
                            val isOver = CLOSE.matches(heard.text) ||
                                hasStopped && GOODBYE.matches(heard.text)
                            if (isOver) sayLast("Okay.")
                            else run(heard.text, mediaWasPlaying, isFollowUp = false)
                        }
                    }
                    is Heard.Problem -> sayLast(heard.message)
                    Heard.Nothing -> waitForWakeWord()
                }
            }
        }
    }

    /** Listens on without the wake word, if there is still a conversation. */
    private fun listenOn(beep: Boolean = true) {
        // What the phone plays aloud could be mistaken for the user.
        if (chances <= 0 || !mayListenOn() || isMediaPlaying()) return waitForWakeWord()
        val turn = nextStep()
        ears.listen(beep) { heard ->
            if (turn == step) {
                when (heard) {
                    is Heard.Words -> when {
                        heard.speaker == Speaker.OTHER -> {
                            chances--
                            listenOn(beep = false)
                        }
                        heard.speaker == Speaker.UNSURE -> askAgain { listenOn() }
                        GOODBYE.matches(heard.text) || CLOSE.matches(heard.text) -> {
                            engine.stopScrolling()
                            sayLast("Okay.")
                        }
                        // A call has begun meanwhile, so this was for someone else.
                        !mayListenOn() -> waitForWakeWord()
                        else -> run(heard.text, isMediaPlaying(), isFollowUp = true)
                    }
                    is Heard.Problem -> waitForWakeWord()
                    Heard.Nothing -> {
                        chances--
                        listenOn(beep = false)
                    }
                }
            }
        }
    }

    /** The voice was not clearly the user's. */
    private fun askAgain(listen: () -> Unit) {
        if (--chances <= 0) return waitForWakeWord()
        val turn = nextStep()
        mouth.speak("I am not sure that was you. Please say it again.") {
            if (turn == step) listen()
        }
    }

    private fun run(words: String, mediaWasPlaying: Boolean, isFollowUp: Boolean) {
        nextStep()
        // Null means these words stopped JARVIS, which also stops this loop.
        val id = engine.beginCommand(Origin.VOICE, words, mediaWasPlaying, isFollowUp)
            ?: return stop()
        session = id
        listenWhileWorking()
        brain.handle(id, words) { reply, ok ->
            if (session == id) {
                engine.endCommand(id)
                session = null
                question = null
                if (ok) chances = CHANCES else chances--
                if (reply.isNotBlank()) sentences += reply
                speakNext()
            }
        }
    }

    /** "Hey JARVIS" also gives up a command that takes too long. */
    private fun listenWhileWorking() {
        val turn = step
        ears.waitForWakeWord { if (turn == step) interrupted(byName = true) }
    }

    private fun interrupted(byName: Boolean) {
        val media = isMediaPlaying()
        val hasStopped = byName && engine.stopScrolling()
        // Nothing more may run for it, whatever Flutter is still doing.
        session?.let(engine::endCommand)
        session = null
        chances = CHANCES
        val turn = nextStep()
        answered(null)
        mouth.hush {
            if (turn == step) {
                if (byName) listenForCommand(media, hasStopped) else listenOn()
            }
        }
    }

    /** Says [text] and ends the conversation. */
    private fun sayLast(text: String) {
        nextStep()
        chances = 0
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
            ?: return if (session == null) listenOn() else listenWhileWorking()
        isSpeaking = true
        ears.close()
        val turn = step
        mouth.speak(next, onStarted = { if (turn == step) listenWhileSpeaking(next) }) {
            if (turn == step) {
                ears.close()
                isSpeaking = false
                speakNext()
            }
        }
    }

    private fun listenWhileSpeaking(
        text: String, onHeard: (byName: Boolean) -> Unit = ::interrupted,
    ) {
        val anyVoice = mayListenOn() && !isMediaPlaying()
        // A message that says "Hey JARVIS" must not interrupt its own reading.
        val byName = !text.contains("jarvis", ignoreCase = true)
        if (!anyVoice && !byName) return
        val turn = step
        ears.waitForInterruption(anyVoice, byName) { if (turn == step) onHeard(it) }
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
        // Whoever knows the question by now can answer it before its end.
        mouth.speak(
            text,
            onStarted = {
                if (turn == step) listenWhileSpeaking(text) { byName ->
                    if (byName) {
                        interrupted(byName = true)
                    } else {
                        val early = nextStep()
                        mouth.hush { if (early == step) listenForMore(id) }
                    }
                }
            },
        ) { if (turn == step) listenForMore(id) }
    }

    private fun listenForMore(id: String) {
        val turn = nextStep()
        ears.listen(beep = true) { heard ->
            if (turn == step) {
                nextStep()
                val words = (heard as? Heard.Words)?.takeIf { it.speaker != Speaker.OTHER }?.text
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
        ears.listen(beep = true) { heard ->
            if (turn == step) {
                nextStep()
                if (heard !is Heard.Words) return@listen listenForAnswer(asked, triesLeft - 1)
                val settled = engine.answerSpoken(
                    asked.id, heard.text, surelyUser = heard.speaker == Speaker.SURE,
                )
                if (settled) return@listen
                // Silence after a "yes" would leave the user guessing.
                val hint = SpokenAnswer.hint(heard.text, asked.action)
                    ?.takeIf { heard.speaker != Speaker.OTHER }
                    ?: return@listen listenForAnswer(asked, triesLeft - 1)
                val said = nextStep()
                mouth.speak(hint) { if (said == step) listenForAnswer(asked, triesLeft - 1) }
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

        /** Android's recognizer gives up after about five seconds of silence. */
        const val CHANCES = 2

        /** Gives up what was going on, also right after the wake word. */
        val CLOSE = Regex(
            "\\s*(?:please )?(?:close(?: it| that)?|exit|quit|cancel(?: it| that)?|never ?mind)[\\s.!]*",
            RegexOption.IGNORE_CASE,
        )

        /** Without the wake word, "stop" ends the conversation. "Jarvis stop" stops JARVIS. */
        val GOODBYE = Regex(
            "\\s*(?:(?:ok|okay|no)[\\s,]+)?(?:" +
                "(?:thank you|thanks|good ?bye|bye|that(?:'|’)?s (?:all|it)|that is all|never ?mind|" +
                "nothing(?: else)?|go to sleep)(?:[\\s,]+jarvis)?" +
                "|stop(?: it| talking)?|be quiet|quiet|shut up|enough|cancel)[\\s.!]*",
            RegexOption.IGNORE_CASE,
        )
    }
}
