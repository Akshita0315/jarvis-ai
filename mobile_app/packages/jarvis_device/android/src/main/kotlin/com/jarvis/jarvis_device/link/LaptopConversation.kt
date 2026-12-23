package com.jarvis.jarvis_device.link

import com.jarvis.jarvis_device.policy.Confirmation
import com.jarvis.jarvis_device.policy.Origin
import com.jarvis.jarvis_device.policy.PolicyEngine
import com.jarvis.jarvis_device.policy.SpokenAnswer
import com.jarvis.jarvis_device.voice.Brain
import org.json.JSONObject

/**
 * One command at a time from the paired laptop, which hears and speaks for the
 * phone. The laptop only passes on words: they take the same way through the
 * policy engine as words spoken to the phone. Use from the main thread.
 */
internal class LaptopConversation(
    private val engine: PolicyEngine,
    private val brain: Brain,
    private val send: (JSONObject) -> Unit,
    /** Shows the question on the phone instead, for a tap. May throw. */
    private val askOnScreen: (Confirmation) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
) {
    /** The laptop's name for the command it is waiting for. */
    private var command: String? = null
    private var session: String? = null
    private var question: Confirmation? = null
    private var isOnScreen = false
    private var onAnswer: ((String?) -> Unit)? = null

    val isBusy get() = session != null

    fun owns(id: String) = session == id

    /** [message] has been decrypted and is neither old nor a copy. */
    fun receive(message: JSONObject) {
        val id = message.optString("command")
        if (message.optString("type") == "command") {
            return begin(id, message.optString("words"), message.optBoolean("follow_up"))
        }
        if (id != command || session == null) return
        when (message.optString("type")) {
            "read" -> wasRead()
            "answer" -> answered(message.optString("words"), message.optBoolean("sure"))
            "end" -> end()
        }
    }

    private fun begin(id: String, words: String, isFollowUp: Boolean) {
        // The laptop has moved on.
        end()
        command = id
        send("got")
        val started = engine.beginCommand(Origin.LAPTOP, words, isFollowUp = isFollowUp)
            ?: return send("reply", "JARVIS is stopped on your phone. Turn it on there, in Safety.")
        session = started
        brain.handle(started, words) { reply, ok ->
            if (session == started) {
                engine.endCommand(started)
                session = null
                question = null
                // The laptop then takes "stop" to mean the scrolling.
                send("reply", reply) { put("ok", ok).put("scrolling", engine.isScrolling) }
            }
        }
    }

    /** Nothing more may run for this command. */
    fun end() {
        val old = session ?: return
        session = null
        question?.let { engine.cancel(it.id) }
        question = null
        engine.endCommand(old)
        settle(null)
    }

    /** Android allows no more time, so the laptop should not wait for an answer. */
    fun outOfTime() {
        if (session == null) return
        end()
        send("reply", "That took too long on your phone, so I stopped.") { put("ok", false) }
    }

    /** One sentence of a reply that is still arriving. */
    fun say(text: String) = send("say", text)

    /** Asks for something that is missing. The answer is never a yes to anything. */
    fun askMore(text: String, then: (String?) -> Unit) {
        if (question != null || onAnswer != null) return then(null)
        onAnswer = then
        send("ask", text)
        later(UNANSWERED_MS) { if (onAnswer === then) settle(null) }
    }

    private fun settle(words: String?) {
        val then = onAnswer
        onAnswer = null
        then?.invoke(words)
    }

    /** Has the laptop read [asked] out. */
    fun ask(asked: Confirmation) {
        question = asked
        isOnScreen = false
        send("confirm", "${asked.action.spoken}. ${SpokenAnswer.prompt(asked.action)}")
        later(UNANSWERED_MS) { if (question === asked && !isOnScreen) engine.expire(asked.id) }
    }

    /** The user has heard the whole question, so the time starts. */
    private fun wasRead() {
        val asked = question?.takeIf { !isOnScreen } ?: return
        engine.shown(asked.id)
        later(PolicyEngine.CONFIRM_MS) {
            if (question === asked && !isOnScreen) engine.expire(asked.id)
        }
    }

    private fun answered(words: String, isSurelyUser: Boolean) {
        val asked = question
        if (asked == null) {
            val current = session ?: return
            return settle(words.takeIf { it.isNotBlank() && engine.heardMore(current, it) })
        }
        // Once the phone itself asks, the laptop can only cancel.
        if (isOnScreen && !SpokenAnswer.isNo(words)) return
        // An answer comes after the question, even if the news of its reading got lost.
        wasRead()
        if (engine.answerSpoken(asked.id, words, isSurelyUser)) return
        if (isSurelyUser || !SpokenAnswer.isYes(words, asked.action)) {
            // Silence after a plain "yes" would leave the user guessing.
            return send("again", SpokenAnswer.hint(words, asked.action))
        }
        // It may be someone else's yes. Whoever holds the unlocked phone can tap instead.
        isOnScreen = true
        engine.askAgain(asked.id)
        try {
            askOnScreen(asked)
            send("tap", "I could not be sure that was you. Tap Confirm on your phone.")
        } catch (_: Exception) {
            engine.cancel(asked.id)
        }
    }

    /** The question was answered, by voice or touch, or ran out of time. */
    fun questionClosed() {
        question = null
    }

    private fun send(type: String, text: String? = null, more: JSONObject.() -> Unit = {}) = send(
        JSONObject().put("command", command).put("type", type).putOpt("text", text).apply(more),
    )

    private companion object {
        /** Long enough to read out a long message first. */
        const val UNANSWERED_MS = 90_000L
    }
}
