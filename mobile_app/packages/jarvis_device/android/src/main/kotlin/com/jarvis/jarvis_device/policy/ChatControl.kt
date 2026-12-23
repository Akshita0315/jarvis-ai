package com.jarvis.jarvis_device.policy

/**
 * Sends and reads in WhatsApp through its screen. It opens the chat of one
 * phone number, makes sure that this chat is the one in front, and presses at
 * most one button, once: Send, under exactly the text the user said yes to.
 * When anything looks different, it leaves the last step to the user.
 */
internal class ChatControl(
    private val apps: AppGate,
    private val phone: ContactAccess,
    private val screen: ScreenAccess,
    private val isStopped: () -> Boolean,
    private val later: (Long, () -> Unit) -> Unit,
) {
    fun run(action: ChatAction, done: (Result<Map<String, Any?>>) -> Unit) {
        val job = ScreenJob(isStopped, done)
        job.step {
            val app = checkNotNull(action.app)
            // Again, because the app could be unticked while a question was open.
            apps.check(app)
            when (action) {
                is SendChatMessage -> send(job, action, app)
                is ReadChat -> read(job, checkNotNull(action.person), app)
            }
        }
    }

    // Sending

    private fun send(job: ScreenJob, action: SendChatMessage, app: App) {
        val person = checkNotNull(action.person)
        phone.openChat(app, person.number, action.message)
        fun leaveToUser() = job.succeed(
            mapOf(
                "to" to person.shown, "sent" to false,
                "next" to "The user has to check it and press Send in WhatsApp.",
            ),
        )
        if (!screen.canRead) return leaveToUser()

        job.waitFor(
            OPENS_WITHIN_MS, app, { ChatRules.isReadyToSend(it, action) },
            orElse = { last ->
                if (last == null || !ChatRules.holds(last, action.message)) throw noChat("sent")
                leaveToUser()
            },
        ) { ready ->
            job.ifNotSecure(ready.window, orElse = ::leaveToUser) {
                // The screen could have changed while Android answered.
                val now = chat(app)?.takeIf { it.window == ready.window }
                if (now == null || !ChatRules.isReadyToSend(now, action) ||
                    !screen.tap(checkNotNull(now.send))
                ) {
                    return@ifNotSecure leaveToUser()
                }
                job.waitFor(
                    SENT_WITHIN_MS, app, { it.box != null && !ChatRules.holds(it, action.message) },
                    orElse = {
                        throw ToolError(
                            "not_sure", "I pressed send, but cannot tell if it went. Please check WhatsApp.",
                        )
                    },
                ) { job.succeed(mapOf("to" to person.shown, "sent" to true)) }
            }
        }
    }

    // Reading

    private fun read(job: ScreenJob, person: Person, app: App) {
        screen.requireReading()
        phone.openChat(app, person.number, null)
        job.waitFor(
            OPENS_WITHIN_MS, app, { ChatRules.isWith(it, person) && it.messages.isNotEmpty() },
            orElse = { last ->
                if (last == null || !ChatRules.isWith(last, person)) throw noChat("read")
                job.succeed(ChatRules.describe(last, person))
            },
        ) { open ->
            job.ifNotSecure(open.window, orElse = { throw secureScreen() }) {
                job.succeed(ChatRules.describe(open, person))
            }
        }
    }

    private fun chat(app: App): Chat? =
        if (screen.currentApp()?.packageName != app.packageName) null
        else screen.tree()?.takeIf { it.app.packageName == app.packageName }?.let(ChatRules::find)

    /** Looks at the chat until it [fits], and calls [orElse] with the last look. */
    private fun ScreenJob.waitFor(
        timeLeft: Long, app: App, fits: (Chat) -> Boolean, orElse: (Chat?) -> Unit,
        then: (Chat) -> Unit,
    ) {
        val now = chat(app)
        if (now != null && fits(now)) return then(now)
        if (timeLeft <= 0) return orElse(now)
        later(LOOK_EVERY_MS) { step { waitFor(timeLeft - LOOK_EVERY_MS, app, fits, orElse, then) } }
    }

    private fun ScreenJob.ifNotSecure(window: Int, orElse: () -> Unit, then: () -> Unit) {
        var isAnswered = false
        fun decide(secure: Boolean?) = step {
            if (isAnswered) return@step
            isAnswered = true
            if (secure == false) then() else orElse()
        }
        later(ANSWERS_WITHIN_MS) { decide(null) }
        screen.isSecure(window, ::decide)
    }

    private fun noChat(what: String) = ToolError(
        "no_chat", "I could not open that chat in WhatsApp, so nothing was $what. Is that number on WhatsApp?",
    )

    private companion object {
        const val OPENS_WITHIN_MS = 10_000L
        const val SENT_WITHIN_MS = 4_000L
        const val ANSWERS_WITHIN_MS = 3_000L
        const val LOOK_EVERY_MS = 300L
    }
}
