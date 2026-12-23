package com.jarvis.jarvis_device.policy

/**
 * Where a command came from. Only [VOICE] and [LAPTOP] may reach actions that
 * need a yes. [LAPTOP] is the user's voice too, heard by the one paired laptop.
 */
internal enum class Origin { VOICE, APP, SAFETY_SCREEN, LAPTOP }

/**
 * One command from the user. Tools only run inside a session, and only native
 * code can start one, so text in a message or on a web page never can.
 */
internal class CommandSession(
    val id: String,
    val origin: Origin,
    words: String,
    private val startedAt: Long,
    /** Something was playing on the speaker, so it may be what gave the command. */
    val mediaWasPlaying: Boolean = false,
    /** Heard after a reply, without the wake word. By voice, it may not be meant for JARVIS. */
    val isFollowUp: Boolean = false,
) {
    /** Everything the user said for this command. */
    var words = words
        private set

    /** The user's answer to a question about this command. */
    fun heardMore(answer: String) {
        // The bar keeps two numbers from running together.
        words = "$words | $answer"
    }

    /** The whole command, when [words] only correct the last one. For learning, not for any rule. */
    var meant: String? = null

    /** The last screen this command was shown, until it does something there. */
    var screen: Screen? = null

    /** Set once this command has read text from outside, which may be hostile. */
    var hasReadOutsideText = false

    /** The user has given it up, or it has its answer. */
    var isOver = false

    /** An app this command has just opened, which may still be starting. */
    var opening: App? = null

    /** The app this command opened to work in, until it goes elsewhere itself. */
    var workingIn: App? = null

    private var lastUsedAt = startedAt
    private val items = mutableMapOf<String, Any>()

    fun isAlive(now: Long) = now - lastUsedAt < IDLE_MS && now - startedAt < LONGEST_MS

    fun used(now: Long) {
        lastUsedAt = now
    }

    /**
     * Gives [item] an id that works only during this command. The language
     * model gets the id, so it cannot make up a contact or an event.
     */
    fun remember(item: Any): String = "id${items.size + 1}".also { items[it] = item }

    inline fun <reified T> item(id: String): T? = find(id) as? T
    fun find(id: String): Any? = items[id]

    fun saidNumber(number: String) = Regex("[0-9](?:[\\s().-]{0,2}[0-9])*").findAll(words)
        .any { said -> said.value.filter(Char::isDigit) == number.removePrefix("+") }

    /** Everything the language model may propose in this command. */
    val tools: Set<String>
        get() = when {
            mediaWasPlaying -> setOf(
                "media_control", "set_volume", "get_now_playing", "scroll", "keep_scrolling",
                "stop_scrolling",
            )
            origin == Origin.APP -> Tools.names - Tools.needYes
            else -> Tools.names
        }

    fun allows(action: Action) =
        !mediaWasPlaying || action is MediaControl || action is SetVolume || action is GetNowPlaying ||
            // Reels play all the time, and nothing is pressed or given away.
            action is Scroll || action is KeepScrolling || action is StopScrolling

    fun tierOf(action: Action): Tier = when {
        action.leavesPhone && hasReadOutsideText -> Tier.CONFIRM
        action is OpenUrl && names(action.url) -> Tier.REVERSIBLE
        else -> action.tier
    }

    /** Whether the user said this exact address, not just something like it. */
    fun names(url: String): Boolean {
        val address = url.removePrefix("https://").removePrefix("www.").removeSuffix("/")
        val said = words.lowercase().replace(Regex("\\s+dot\\s+"), ".")
        return Regex(
            "(?<![\\p{L}\\p{N}@._/-])(?:https?://)?(?:www\\.)?" + Regex.escape(address.lowercase()) +
                "/?(?![\\p{L}\\p{N}@_/?#=\\&%-]|\\.[\\p{L}\\p{N}])",
        ).containsMatchIn(said)
    }

    companion object {
        /** Longer than the language model should need between two steps. */
        const val IDLE_MS = 60_000L
        const val LONGEST_MS = 5 * 60_000L
    }
}
