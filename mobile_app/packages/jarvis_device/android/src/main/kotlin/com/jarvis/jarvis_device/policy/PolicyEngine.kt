package com.jarvis.jarvis_device.policy

import com.jarvis.jarvis_device.learning.Learning
import java.util.UUID

internal enum class Status { DONE, DRY_RUN, REFUSED, FAILED }

/** [message] is written to be spoken; null when [data] says it all. */
internal class Reply(
    val status: Status,
    val code: String? = null,
    val message: String? = null,
    val data: Map<String, Any?> = emptyMap(),
)

/** Either [problem], written to be spoken, or the rest. */
internal class ModelRequest(
    val words: String = "",
    val tools: Set<String> = emptySet(),
    val apps: List<String> = emptyList(),
    val isLocked: Boolean = true,
    val isFollowUp: Boolean = false,
    val isSurelyUser: Boolean = false,
    /** What was learned from earlier commands. See [Learning.notesFor]. */
    val learned: String? = null,
    val problem: String? = null,
)

/** One question to the user. A yes covers this [action], once. */
internal class Confirmation(
    val id: String,
    val action: Action,
    internal val session: CommandSession,
    internal val reply: (Reply) -> Unit,
) {
    /** Null until the user can see or has heard the whole question. */
    internal var expiresAt: Long? = null
}

/**
 * Decides what JARVIS may do. Everything that changes the phone goes through
 * here, whoever proposed it, and any failed check or error means no.
 *
 * There is deliberately no way for Flutter or a language model to
 * confirm an action, turn JARVIS back on or loosen a rule: [answer], [resume]
 * and [practise] are only for the native screens, and [answerSpoken] only for
 * the native microphone and the paired laptop. Use from the main thread.
 */
internal class PolicyEngine(
    private val store: SafetyStore,
    private val log: ActivityLog,
    private val apps: AppGate,
    private val resolver: Resolver,
    private val confirmer: Confirmer,
    private val runner: ActionRunner,
    private val isLocked: () -> Boolean,
    /** Milliseconds that never jump, for sessions and confirmations. */
    private val uptime: () -> Long,
    private val clock: () -> Long,
    /** Whether the phone's speaker is playing something that could give commands. */
    private val isMediaPlaying: () -> Boolean = { false },
    private val onStoppedChanged: () -> Unit = {},
    /** Watches what is done. It is told, and never asked, so it cannot allow anything. */
    private val learning: Learning = Learning(),
) {
    private val limit = ConfirmedActionLimit(store, clock)
    private val sessions = mutableMapOf<String, CommandSession>()
    private var pending: Confirmation? = null

    init {
        log.markInterrupted()
    }

    /**
     * Starts a command and returns its session id. Null when JARVIS is
     * stopped, including when [words] are what stopped it.
     */
    fun beginCommand(
        origin: Origin, words: String, mediaWasPlaying: Boolean = false,
        isFollowUp: Boolean = false,
    ): String? {
        // The microphone hears "Hey JARVIS" first, so "stop" alone is left over.
        val saidName = origin == Origin.VOICE && !isFollowUp
        if (STOP.matches(words) || saidName && STOP.matches("jarvis $words")) stop()
        if (store.stopped) return null
        sessions.values.removeAll { !it.isAlive(uptime()) }
        val session = CommandSession(
            UUID.randomUUID().toString(), origin, words, uptime(), mediaWasPlaying, isFollowUp,
        )
        sessions[session.id] = session
        learn { began(session) }
        return session.id
    }

    /** Nothing more may run for this command. */
    fun endCommand(sessionId: String) {
        sessions.remove(sessionId)?.isOver = true
    }

    fun isAlive(sessionId: String) = sessions[sessionId]?.isAlive(uptime()) ?: false

    /**
     * What may be sent to the language model about a command. Its words come from
     * here, so that a code or password in them never leaves the phone.
     */
    fun forModel(sessionId: String): ModelRequest {
        val session = session(sessionId)
        val problem = when {
            session == null -> STOPPED.takeIf { store.stopped } ?: "That command has ended."
            Sensitive.isIn(session.words) -> SENSITIVE
            session.mediaWasPlaying -> MEDIA_PLAYING
            else -> null
        }
        if (problem != null) return ModelRequest(problem = problem)
        return ModelRequest(
            session!!.words, session.tools, apps.allowed(), isLocked(), session.isFollowUp,
            isSurelyUser = session.origin == Origin.LAPTOP,
            // Someone else may be holding a locked phone.
            learned = if (isLocked()) null else learn { notesFor(session) },
        )
    }

    /**
     * Adds the user's spoken answer to a question such as "Who to?". False
     * when the command is over, including when [words] stopped JARVIS.
     */
    fun heardMore(sessionId: String, words: String): Boolean {
        if (STOP.matches(words) || STOP.matches("jarvis $words")) stop()
        val session = session(sessionId) ?: return false
        session.used(uptime())
        session.heardMore(words)
        return true
    }

    /** Whatever goes wrong in learning must not stop a command, or run it twice. */
    private fun <T> learn(what: Learning.() -> T): T? = try {
        learning.what()
    } catch (_: Exception) {
        null
    }

    /** The command with this id, while it is running. */
    fun session(id: String) = sessions[id]?.takeIf { it.isAlive(uptime()) }

    /** Checks a proposed tool call and runs it if every rule allows it. */
    fun submit(sessionId: String, tool: String, argumentsJson: String, answer: (Reply) -> Unit) {
        val session = session(sessionId)
        var action: Action? = null
        val startedAt = uptime()
        var wasAsked = false
        val reply = { result: Reply ->
            session?.let {
                learn { step(it, action, tool, argumentsJson, result, uptime() - startedAt, wasAsked) }
            }
            answer(result)
        }
        try {
            if (store.stopped) throw ToolError("stopped", STOPPED)
            if (session == null) {
                throw ToolError("no_session", "That did not come from a command of yours.")
            }
            session.used(uptime())
            action = Tools.parse(tool, argumentsJson)
            if (action.texts.any(Sensitive::isIn)) throw ToolError("sensitive", SENSITIVE)
            if (!session.allows(action)) throw ToolError("media_playing", MEDIA_PLAYING)
            if (action.needsUnlock && isLocked()) throw ToolError("locked", UNLOCK)
            action = resolver.resolve(action, session)
            wasAsked = tierOf(action, session) == Tier.CONFIRM
            consider(action, session, reply)
        } catch (error: Exception) {
            refuse(action, tool, session, error, reply)
        }
    }

    /** Runs the confirmation screen without doing anything. */
    fun practise(reply: (Reply) -> Unit) {
        val session = CommandSession("", Origin.SAFETY_SCREEN, "", uptime())
        try {
            if (store.stopped) throw ToolError("stopped", STOPPED)
            consider(PracticeConfirmation, session, reply)
        } catch (error: Exception) {
            refuse(PracticeConfirmation, PracticeConfirmation.tool, session, error, reply)
        }
    }

    private fun consider(action: Action, session: CommandSession, reply: (Reply) -> Unit) {
        if (tierOf(action, session) != Tier.CONFIRM) return run(action, session, false, reply)

        if (session.origin == Origin.APP) {
            throw ToolError("needs_voice", "That needs your spoken command, not a typed one.")
        }
        if (session.origin == Origin.LAPTOP && isLocked() && !action.runsLockedFromLaptop) {
            throw ToolError("locked", UNLOCK)
        }
        limit.check()
        if (pending != null) throw ToolError("busy", "Answer the other question first.")
        val confirmation = Confirmation(UUID.randomUUID().toString(), action, session, reply)
        pending = confirmation
        try {
            confirmer.ask(confirmation)
        } catch (error: Exception) {
            pending = null
            throw error
        }
    }

    /** The user may allow ordinary steps in the chosen apps without a question. */
    private fun tierOf(action: Action, session: CommandSession): Tier {
        val isSpoken = session.origin == Origin.VOICE || session.origin == Origin.LAPTOP
        val isFree = store.usesAppsFreely && isSpoken &&
            ScreenRules.isOrdinary(action, session.words)
        return if (isFree) Tier.REVERSIBLE else session.tierOf(action)
    }

    /** Whether a question is waiting for the user. */
    val isAsking get() = pending != null

    fun pending(id: String): Confirmation? = pending?.takeIf { it.id == id }

    /** The user has now been shown the whole question, so the time starts. */
    fun shown(id: String) {
        pending(id)?.let { it.expiresAt = it.expiresAt ?: (uptime() + CONFIRM_MS) }
    }

    /** The question moves from the laptop to the phone's screen, so its time starts anew. */
    fun askAgain(id: String) {
        pending(id)?.expiresAt = null
    }

    /** The user's own answer. An answer to an old question does nothing. */
    fun answer(id: String, yes: Boolean) = answer(id, yes, mayBeLocked = false)

    fun cancel(id: String) = answer(id, false)

    private fun answer(id: String, yes: Boolean, mayBeLocked: Boolean) {
        val question = pending(id) ?: return
        val expiresAt = question.expiresAt
        pending = null
        confirmer.dismiss()
        val problem = when {
            !yes -> ToolError("cancelled", "Okay, cancelled.")
            store.stopped -> ToolError("stopped", STOPPED)
            expiresAt == null -> ToolError("not_shown", "You had not seen that question yet.")
            uptime() >= expiresAt -> return expire(question)
            isLocked() && !mayBeLocked -> ToolError("locked", UNLOCK)
            else -> null
        }
        if (problem != null) {
            // Otherwise the language model would go on, with one question after the other.
            if (!yes) endCommand(question.session.id)
            return refuse(question, problem)
        }
        question.session.used(uptime())
        run(question.action, question.session, true, question.reply)
    }

    /**
     * What the microphone heard after the question. True once it is settled;
     * unclear words change nothing. While the speaker is playing something, a
     * yes only counts on screen, because it may not be the user's voice. The
     * same goes when it is not [surelyUser]. Anyone may say no.
     *
     * The user allowed calls and SMS on a locked phone, but only after such a
     * yes through the laptop.
     */
    fun answerSpoken(id: String, words: String, surelyUser: Boolean = true): Boolean {
        val question = pending(id) ?: return true
        val fromLaptop = question.session.origin == Origin.LAPTOP
        when {
            STOP.matches(words) -> stop()
            SpokenAnswer.isNo(words) -> answer(id, false)
            SpokenAnswer.isYes(words, question.action) && surelyUser &&
                // The laptop does not hear what the phone plays.
                (fromLaptop || !isMediaPlaying()) ->
                answer(id, true, mayBeLocked = fromLaptop && question.action.runsLockedFromLaptop)
            else -> return false
        }
        return true
    }

    private val Action.runsLockedFromLaptop get() = this is PlaceCall || this is SendSms

    /** No answer in time counts as a no, and a no ends the whole command. */
    fun expire(id: String) {
        val question = pending(id) ?: return
        pending = null
        confirmer.dismiss()
        expire(question)
    }

    private fun expire(question: Confirmation) {
        limit.failed()
        endCommand(question.session.id)
        refuse(question, ToolError("expired", "I did not get a yes in time, so I did nothing."))
    }

    /** Whether JARVIS scrolls on by itself, as the user asked. */
    val isScrolling get() = runner.isScrolling

    /** Anyone may end that, at any time. Returns whether it was scrolling. */
    fun stopScrolling() = runner.stopScrolling()

    /** Cancels everything and stays off until the user turns JARVIS back on. */
    fun stop() {
        store.stopped = true
        sessions.clear()
        runner.stopScrolling()
        val question = pending
        pending = null
        confirmer.dismiss()
        question?.let { refuse(it, ToolError("stopped", STOPPED)) }
        onStoppedChanged()
    }

    fun resume() {
        store.stopped = false
        onStoppedChanged()
    }

    private fun run(
        action: Action, session: CommandSession, confirmed: Boolean, reply: (Reply) -> Unit,
    ) {
        val needsYes = tierOf(action, session) == Tier.CONFIRM
        check(confirmed || !needsYes)
        val dryRun = store.dryRun
        val outcomeSoFar = if (dryRun) Outcome.DRY_RUN else Outcome.STARTED
        val id = try {
            log.add(entry(action, action.tool, session, confirmed, outcomeSoFar))
        } catch (_: Exception) {
            return reply(
                Reply(Status.REFUSED, "log_failed", "I could not save to the log, so I did nothing."),
            )
        }
        if (dryRun) {
            return reply(
                Reply(Status.DRY_RUN, message = "Dry run, nothing was done: ${action.description}."),
            )
        }
        if (needsYes) limit.ran()
        // Before it runs, so that no later step can miss it.
        if (action.readsOutsideText) session.hasReadOutsideText = true
        runner.run(action, session) { result ->
            session.used(uptime())
            val answer = result.fold(
                { Reply(Status.DONE, data = it) },
                { error ->
                    if (needsYes) limit.failed()
                    val known = error as? ToolError
                    if (known?.code == ScreenControl.LEFT_APP) endCommand(session.id)
                    Reply(
                        Status.FAILED, known?.code ?: "error", known?.message ?: "That did not work.",
                    )
                },
            )
            val outcome = if (answer.status == Status.DONE) Outcome.DONE else Outcome.FAILED
            try {
                log.finish(id, outcome, answer.code)
            } catch (_: Exception) {
                // It already ran, and the entry still says it was started.
            }
            reply(answer)
        }
    }

    private fun refuse(question: Confirmation, error: ToolError) =
        refuse(question.action, question.action.tool, question.session, error, question.reply)

    private fun refuse(
        action: Action?, tool: String, session: CommandSession?, error: Exception,
        reply: (Reply) -> Unit,
    ) {
        val known = error as? ToolError
        val code = known?.code ?: "error"
        try {
            // An unknown name could be anything, so it is not copied into the log.
            val name = if (tool in Tools.names || action != null) tool else "unknown tool"
            log.add(entry(action, name, session, false, Outcome.REFUSED).copy(code = code))
        } catch (_: Exception) {
            // Refusing matters more than recording it.
        }
        reply(Reply(Status.REFUSED, code, known?.message ?: "Something went wrong, so I did nothing."))
    }

    private fun entry(
        action: Action?, tool: String, session: CommandSession?, confirmed: Boolean,
        outcome: Outcome,
    ) = LogEntry(
        time = clock(),
        tool = tool,
        summary = action?.summary.orEmpty(),
        tier = action?.let { (session?.let { s -> tierOf(it, s) } ?: it.tier).number },
        origin = session?.origin,
        confirmed = confirmed,
        outcome = outcome,
    )

    companion object {
        const val CONFIRM_MS = 15_000L
        const val UNLOCK = "Unlock your phone first."
        private const val SENSITIVE =
            "That looks like it contains a code or password, so I will not use it."
        private const val MEDIA_PLAYING =
            "Something is playing, so I only take media, volume, scrolling and stop commands. Pause it first."
        const val STOPPED = "JARVIS is stopped. You can turn it back on in Safety."

        private val STOP = Regex(
            "\\s*(?:(?:hey|ok|okay)[\\s,]+)?jarvis[\\s,]+stop[\\s.!]*" +
                "|\\s*stop[\\s,]+jarvis[\\s.!]*|\\s*(?:(?:hey[\\s,]+)?jarvis[\\s,]+)?stop everything[\\s.!]*",
            RegexOption.IGNORE_CASE,
        )
    }
}
