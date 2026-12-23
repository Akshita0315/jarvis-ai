package com.jarvis.jarvis_device.policy

/** The screen itself. Only [ScreenControl] may use it. */
internal interface ScreenAccess {
    /** The app in front, without reading anything else. */
    fun currentApp(): App?
    fun read(): Screen

    /** Whether [read] and [tree] can work on this phone now. */
    val canRead: Boolean

    /** Explains why [canRead] is false. */
    fun requireReading()

    /** Everything in the window in front. Null when there is none to see. */
    fun tree(): ScreenTree?

    /** Whether Android protects this window. Null when that is not known. */
    fun isSecure(window: Int, done: (Boolean?) -> Unit)

    /** The same element as it is now, or null when it is gone. */
    fun refresh(element: ScreenElement): ScreenElement?
    fun tap(element: ScreenElement): Boolean
    fun type(element: ScreenElement, text: String): Boolean
    fun scroll(direction: Direction): Boolean
    fun takeScreenshot(): Boolean
    fun press(key: GlobalKey): Boolean
}

/** One action that takes several steps. It reports once, and then does nothing more. */
internal open class ScreenJob(
    private val isStopped: () -> Boolean, private val done: (Result<Map<String, Any?>>) -> Unit,
) {
    private var isOpen = true

    fun finish(result: Result<Map<String, Any?>>) {
        if (!isOpen) return
        isOpen = false
        done(result)
    }

    fun succeed(data: Map<String, Any?>) = finish(Result.success(data))

    /** Every step after a wait goes through here, so stopping always works. */
    fun step(block: () -> Unit) {
        if (!isOpen) return
        try {
            if (isStopped()) throw ToolError("stopped", PolicyEngine.STOPPED)
            block()
        } catch (error: Exception) {
            finish(Result.failure(error))
        }
    }
}

internal fun secureScreen() =
    ToolError("secure_screen", "That screen is protected, so I leave it alone.")

/**
 * Carries out screen actions, and checks everything again right before acting:
 * the screen can change while the user answers a question. Nothing here runs
 * on its own; each call belongs to one action the engine has allowed.
 */
internal class ScreenControl(
    private val apps: AppGate,
    private val screen: ScreenAccess,
    private val isStopped: () -> Boolean,
    private val later: (Long, () -> Unit) -> Unit,
) {
    fun run(
        action: ScreenAction, session: CommandSession, done: (Result<Map<String, Any?>>) -> Unit,
    ) {
        val job = Job(done)
        val limit = if (action is WaitForElement) action.seconds * 1000L else 0
        later(limit + SLOWEST_MS) {
            job.finish(Result.failure(ToolError("timeout", "The screen did not answer in time.")))
        }
        job.step {
            when (action) {
                ReadScreen -> job.read { seen ->
                    job.succeed(ScreenRules.describe(seen, session::remember))
                }
                is TapElement -> job.use(checkNotNull(action.target)) { element, seen ->
                    ScreenRules.checkTap(element, seen)
                    screen.tap(element)
                }
                is TypeText -> job.use(checkNotNull(action.target)) { element, _ ->
                    ScreenRules.checkType(element, action.text)
                    screen.type(element, action.text)
                }
                is Scroll -> {
                    allowedApp()
                    if (!screen.scroll(action.direction)) {
                        throw ToolError("cannot_scroll", "There is nothing to scroll that way.")
                    }
                    job.succeed(mapOf("direction" to action.direction.name.lowercase()))
                }
                is WaitForElement -> job.waitFor(action.text, action.seconds)
                TakeScreenshot -> {
                    apps.refuseProtected(front())
                    if (!screen.takeScreenshot()) throw didNotWork()
                    job.succeed(emptyMap())
                }
                is GlobalAction -> {
                    if (!screen.press(action.key)) throw didNotWork()
                    job.succeed(mapOf("action" to action.key.name.lowercase()))
                }
            }
        }
    }

    private fun front() =
        screen.currentApp() ?: throw ToolError("no_screen", "I cannot see which app is open.")

    private fun allowedApp() = front().also(apps::check)

    private fun didNotWork() = ToolError("did_not_work", "The phone did not accept that.")

    private inner class Job(done: (Result<Map<String, Any?>>) -> Unit) : ScreenJob(isStopped, done) {
        /** Checks the app before reading, and the window before using what was read. */
        fun read(then: (Screen) -> Unit) {
            val app = allowedApp()
            val seen = screen.read()
            if (seen.app.packageName != app.packageName) throw changed()
            screen.isSecure(seen.window) { secure ->
                step {
                    if (secure != false) {
                        throw secureScreen()
                    }
                    ScreenRules.checkScreen(seen)
                    then(seen)
                }
            }
        }

        /** Acts on [target] once its app is in front again and nothing changed. */
        fun use(
            target: SeenElement, triesLeft: Int = TRIES,
            act: (ScreenElement, Screen) -> Boolean,
        ) {
            if (screen.currentApp()?.packageName != target.screen.app.packageName) {
                if (triesLeft == 0) throw changed()
                // The question has only just closed.
                return later(TRY_MS) { step { use(target, triesLeft - 1, act) } }
            }
            read { seen ->
                val element = screen.refresh(target.element)
                if (element == null || !element.isSameAs(target.element) ||
                    element.window != seen.window
                ) {
                    throw changed()
                }
                if (!act(element, seen)) throw didNotWork()
                succeed(mapOf("on" to target.shown))
            }
        }

        fun waitFor(text: String, secondsLeft: Int) {
            read { seen ->
                val isThere = ScreenRules.contains(seen, text)
                if (isThere || secondsLeft == 0) return@read succeed(mapOf("found" to isThere))
                later(1000) { step { waitFor(text, secondsLeft - 1) } }
            }
        }

        private fun changed() =
            ToolError("screen_changed", "The screen has changed, so I did nothing.")
    }

    private companion object {
        const val SLOWEST_MS = 8_000L
        const val TRY_MS = 200L
        const val TRIES = 15
    }
}
