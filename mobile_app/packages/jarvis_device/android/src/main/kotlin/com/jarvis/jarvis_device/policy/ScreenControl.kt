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

    /** Presses the keyboard's search key in [element]. */
    fun search(element: ScreenElement): Boolean

    /** Reports whether the phone carried it out, not whether anything moved. */
    fun scroll(direction: Direction, done: (Boolean) -> Unit)

    /** Something that is different once the screen has moved. Null when that is not known. */
    fun layout(): Any?
    fun takeScreenshot(): Boolean
    fun press(key: GlobalKey): Boolean
}

/** One action that takes several steps. It reports once, and then does nothing more. */
internal open class ScreenJob(
    private val isStopped: () -> Boolean, private val done: (Result<Map<String, Any?>>) -> Unit,
) {
    private var isOpen = true

    open fun finish(result: Result<Map<String, Any?>>) {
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
 * the screen can change while the user answers a question. Each call belongs to
 * one action the engine has allowed. Only [KeepScrolling] goes on after its
 * command, because the user asked for that: it swipes and does nothing else.
 */
internal class ScreenControl(
    private val apps: AppGate,
    private val screen: ScreenAccess,
    private val isStopped: () -> Boolean,
    private val isLocked: () -> Boolean,
    private val openApp: (App) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
) {
    /** Stands for the scrolling that is going on. */
    private var scrolling: Any? = null
    val isScrolling get() = scrolling != null

    /** Returns whether it was scrolling. */
    fun stopScrolling() = isScrolling.also { scrolling = null }

    fun run(
        action: ScreenAction, session: CommandSession, done: (Result<Map<String, Any?>>) -> Unit,
    ) {
        val job = Job { done(unlessLeft(it, session)) }
        val limit = when (action) {
            is WaitForElement -> action.seconds * 1000L
            is OpenFeed -> OPEN_FEED_MS
            else -> 0
        }
        // Whatever else is done on the screen, it must not move meanwhile.
        val wasScrolling = isScrolling
        if (action != ReadScreen && action != TakeScreenshot && action !is WaitForElement) {
            stopScrolling()
        }
        later(limit + SLOWEST_MS) {
            job.finish(Result.failure(ToolError("timeout", "The screen did not answer in time.")))
        }
        job.step {
            when (action) {
                ReadScreen -> {
                    val show = { seen: Screen ->
                        session.screen = seen
                        job.succeed(ScreenRules.describe(seen, session::remember))
                    }
                    val opening = session.opening
                    session.opening = null
                    if (opening == null) job.read(show) else job.settle(OPEN_TRIES, opening, then = show)
                }
                is TapElement -> job.use(checkNotNull(action.target), session) { element, seen ->
                    ScreenRules.checkTap(element, seen)
                    screen.tap(element)
                }
                is TypeText -> job.use(checkNotNull(action.target), session) { element, _ ->
                    ScreenRules.checkType(element, action.text, action.search)
                    // Many apps show results without this key, so it may fail.
                    screen.type(element, action.text)
                        .also { if (it && action.search) screen.search(element) }
                }
                is Scroll -> {
                    val done = mapOf("direction" to action.direction.name.lowercase())
                    job.scroll(action.direction) {
                        // Set phrases only scroll; the language model needs to see more.
                        if (session.hasReadOutsideText) job.showResult(done, session)
                        else job.succeed(done)
                    }
                }
                is KeepScrolling -> job.keepScrolling(action, session, emptyMap())
                StopScrolling -> job.succeed(mapOf("stopped" to wasScrolling))
                is OpenFeed -> {
                    val app = checkNotNull(action.app)
                    session.workingIn = app
                    openApp(app)
                    job.openFeed(action, app, session)
                }
                is WaitForElement -> job.waitFor(action.text, action.seconds)
                TakeScreenshot -> {
                    apps.refuseProtected(front())
                    if (!screen.takeScreenshot()) throw didNotWork()
                    job.succeed(emptyMap())
                }
                is GlobalAction -> {
                    session.workingIn = null
                    if (!screen.press(action.key)) throw didNotWork()
                    job.succeed(mapOf("action" to action.key.name.lowercase()))
                }
            }
        }
    }

    /**
     * When the user leaves the app that a command works in, they are done with
     * it. The command must not open it again.
     */
    private fun unlessLeft(
        result: Result<Map<String, Any?>>, session: CommandSession,
    ): Result<Map<String, Any?>> {
        val code = (result.exceptionOrNull() as? ToolError)?.code
        val app = session.workingIn
        val isElsewhere = app != null && screen.currentApp()?.packageName != app.packageName
        if (!isElsewhere || code != "app_not_allowed" && code != "protected_app") return result
        return Result.failure(
            ToolError(LEFT_APP, "${app!!.label} is no longer open, so I stopped."),
        )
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
            target: SeenElement, session: CommandSession, triesLeft: Int = TRIES,
            act: (ScreenElement, Screen) -> Boolean,
        ) {
            if (screen.currentApp()?.packageName != target.screen.app.packageName) {
                if (triesLeft == 0) throw changed()
                // The question has only just closed.
                return later(TRY_MS) { step { use(target, session, triesLeft - 1, act) } }
            }
            read { seen ->
                val element = screen.refresh(target.element)
                if (element == null || !element.isSameAs(target.element) ||
                    element.window != seen.window
                ) {
                    throw changed()
                }
                if (!act(element, seen)) throw didNotWork()
                showResult(mapOf("on" to target.shown), session)
            }
        }

        /** Scrolls, and makes sure that something really moved. */
        fun scroll(direction: Direction, triesLeft: Int = 0, then: () -> Unit) {
            allowedApp()
            val before = screen.layout()
            fun look(looksLeft: Int): Unit = later(SETTLE_MS) {
                step {
                    when {
                        before == null || screen.layout() != before -> then()
                        looksLeft > 0 -> look(looksLeft - 1)
                        triesLeft > 0 -> scroll(direction, triesLeft - 1, then)
                        else -> throw cannotScroll()
                    }
                }
            }
            screen.scroll(direction) { worked ->
                step {
                    if (worked) look(LOOKS)
                    else if (triesLeft > 0) later(SETTLE_MS) { step { scroll(direction, triesLeft - 1, then) } }
                    else throw cannotScroll()
                }
            }
        }

        private fun cannotScroll() =
            ToolError("cannot_scroll", "Nothing moved when I tried to scroll here.")

        /** Reports after the first time, and then goes on by itself. */
        fun keepScrolling(
            action: KeepScrolling, session: CommandSession, data: Map<String, Any?>,
        ) {
            // The user can give up the command before it has begun to scroll.
            fun checkWanted() {
                if (session.isOver) throw ToolError("no_session", "That command has ended.")
            }
            checkWanted()
            val app = allowedApp()
            // A video that has just opened may still be loading.
            scroll(action.direction, triesLeft = 2) {
                checkWanted()
                goOn(action, app)
                succeed(data + ("scrolling" to true))
            }
        }

        /** Opens [app] and presses the button of its feed, going back to where it is. */
        fun openFeed(action: OpenFeed, app: App, session: CommandSession) {
            val name = action.feed.name.lowercase()
            val data = mapOf("feed" to name, "app" to app.label)
            var backsLeft = MOST_BACK

            fun look(waitsLeft: Int, looksLeft: Int) {
                if (screen.currentApp()?.packageName != app.packageName) {
                    if (waitsLeft == 0) throw ToolError("not_opened", "${app.label} did not open.")
                    return later(SETTLE_MS) { step { look(waitsLeft - 1, looksLeft) } }
                }
                apps.check(app)
                screen.requireReading()
                val seen = screen.read()
                val button = action.feed.button(seen.elements)
                if (button == null) {
                    if (looksLeft > 0) return later(SETTLE_MS) { step { look(waitsLeft, looksLeft - 1) } }
                    if (backsLeft == 0) {
                        throw ToolError("no_feed", "I could not find $name in ${app.label}.")
                    }
                    // The app opened where it was left, such as in a chat.
                    backsLeft--
                    if (!screen.press(GlobalKey.BACK)) throw didNotWork()
                    return later(SETTLE_MS) {
                        step {
                            if (screen.currentApp()?.packageName == app.packageName) {
                                look(waitsLeft, FEW_LOOKS)
                            } else {
                                // That was its first page, so going back has closed it.
                                backsLeft = 0
                                openApp(app)
                                look(OPEN_TRIES, OPEN_TRIES)
                            }
                        }
                    }
                }
                screen.isSecure(seen.window) { secure ->
                    step {
                        if (secure != false) throw secureScreen()
                        ScreenRules.checkTap(button, seen)
                        if (!screen.tap(button)) throw didNotWork()
                        val scrolling = action.scrolling ?: return@step succeed(data)
                        later(FEED_MS) { step { keepScrolling(scrolling, session, data) } }
                    }
                }
            }
            look(OPEN_TRIES, FEW_LOOKS)
        }

        /** Set once the action is done. What fails after that is only the look at it. */
        private var done: Map<String, Any?>? = null

        override fun finish(result: Result<Map<String, Any?>>) {
            val problem = result.exceptionOrNull()
            val data = done
            super.finish(
                if (problem == null || data == null) result
                else Result.success(
                    data + ("screen_problem" to
                        ((problem as? ToolError)?.message ?: "I could not read the screen.")),
                ),
            )
        }

        /** Reports [data] with the screen as it is after the action. */
        fun showResult(data: Map<String, Any?>, session: CommandSession) {
            done = data
            later(SETTLE_MS) {
                step {
                    settle(SETTLE_TRIES) { seen ->
                        session.screen = seen
                        succeed(data + ("screen" to ScreenRules.describe(seen, session::remember)))
                    }
                }
            }
        }

        /**
         * Waits until the screen stops changing, then reads it as [read] does.
         * Only its layout counts, because prices and clocks never stand still.
         */
        fun settle(
            triesLeft: Int, opening: App? = null, before: List<String>? = null,
            then: (Screen) -> Unit,
        ) {
            fun again(layout: List<String>?) = later(SETTLE_MS) {
                step { settle(triesLeft - 1, opening, layout, then) }
            }
            if (opening != null && triesLeft > 0 &&
                screen.currentApp()?.packageName != opening.packageName
            ) {
                return again(null)
            }
            allowedApp()
            val layout = screen.read().elements.map { "${it.kind} ${it.name}" }
            if (triesLeft == 0 || layout.size >= FEW && layout == before) read(then) else again(layout)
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

    /**
     * Swipes in [app] until the user stops it, leaves the app or locks the
     * phone. It looks at which app is open and at nothing else.
     */
    private fun goOn(action: KeepScrolling, app: App) {
        val run = Any()
        scrolling = run
        var missed = 0
        fun next(left: Int): Unit = later(action.seconds * 1000L) {
            if (scrolling !== run) return@later
            val mayGoOn = try {
                val isThere = screen.currentApp()?.packageName == app.packageName
                // The user may only have looked at a notification.
                missed = if (isThere) 0 else missed + 1
                val may = left > 0 && !isStopped() && !isLocked() && missed <= 1
                if (may && isThere) {
                    apps.check(app)
                    screen.scroll(action.direction) {}
                }
                may
            } catch (_: Exception) {
                // Screen control was turned off, or the app is no longer allowed.
                false
            }
            if (mayGoOn) next(left - 1) else scrolling = null
        }
        next(LONGEST_SCROLLING_S / action.seconds)
    }

    companion object {
        const val LEFT_APP = "left_app"
        private const val SLOWEST_MS = 15_000L
        private const val SETTLE_MS = 400L
        private const val SETTLE_TRIES = 6
        /** Apps can take several seconds to start. */
        private const val OPEN_TRIES = 18
        /** A screen with less on it is probably still loading. */
        private const val FEW = 4
        private const val TRY_MS = 200L
        private const val TRIES = 15
        /** How often to look whether the screen has moved, after the first time. */
        private const val LOOKS = 2
        private const val MOST_BACK = 4
        private const val FEW_LOOKS = 3
        private const val OPEN_FEED_MS = 25_000L
        /** For the first video to load. */
        private const val FEED_MS = 1_200L
        /** Then the user has probably forgotten it. */
        private const val LONGEST_SCROLLING_S = 30 * 60
    }
}
