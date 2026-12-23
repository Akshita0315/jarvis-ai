package com.jarvis.jarvis_device.policy

internal enum class Direction { UP, DOWN, LEFT, RIGHT }
internal enum class GlobalKey(val spoken: String) {
    BACK("go back"), HOME("go to the home screen"), RECENTS("show recent apps"),
    NOTIFICATIONS("show the notifications"), QUICK_SETTINGS("open quick settings"),
    LOCK_SCREEN("lock the phone"),
}

/** Text or a control on the screen. [handle] is Android's own object for it. */
internal data class ScreenElement(
    val kind: String,
    val label: String,
    val value: String = "",
    /** The name its developer gave it, such as "send_button". */
    val name: String = "",
    val isClickable: Boolean = false,
    val isEditable: Boolean = false,
    val isPassword: Boolean = false,
    val isChecked: Boolean? = null,
    val window: Int = 0,
    val handle: Any? = null,
) {
    val isControl get() = isClickable || isEditable

    fun isSameAs(other: ScreenElement) = kind == other.kind && label == other.label &&
        name == other.name && isPassword == other.isPassword && window == other.window
}

internal class Screen(val app: App, val window: Int, val elements: List<ScreenElement>)

/** An element that the language model was shown during this command. */
internal class SeenElement(val screen: Screen, val element: ScreenElement) {
    val shown = "\"${Sensitive.redact(element.label).take(100)}\" in ${screen.app.label}"
}

/** Actions that work through what is on the screen. [ScreenControl] runs them. */
internal sealed interface ScreenAction : Action {
    override val needsUnlock get() = true
}

internal data object ReadScreen : ScreenAction {
    override val tool = "read_screen"
    override val tier = Tier.REVERSIBLE
    override val description = "Read the screen"
    override val summary = ""
    override val readsOutsideText = true
}

/** [target] is filled in by [Resolver]. */
internal data class TapElement(
    val elementId: String, val target: SeenElement? = null,
) : ScreenAction {
    override val tool = "tap_element"
    override val tier = Tier.CONFIRM
    override val description = "Press ${target?.shown}"
    override val verb = "press"
    override val summary = target?.screen?.app?.packageName ?: ""
    override val readsOutsideText = true
}

/** [target] is filled in by [Resolver]. With [search], it also starts the search. */
internal data class TypeText(
    val elementId: String, val text: String, val search: Boolean = false,
    val target: SeenElement? = null,
) : ScreenAction {
    override val tool = "type_text"
    override val tier = Tier.CONFIRM
    override val description =
        (if (search) "Search in" else "Write into") + " ${target?.shown}: $text"
    override val verb = "write"
    override val summary = target?.screen?.app?.packageName ?: ""
    override val texts = listOf(text)
    override val readsOutsideText = true
}

internal data class Scroll(val direction: Direction) : ScreenAction {
    override val tool = "scroll"
    override val tier = Tier.REVERSIBLE
    override val description = "Scroll ${direction.name.lowercase()}"
    override val summary = direction.name.lowercase()
}

/** Goes on after the command, until the user says stop. [ScreenControl] ends it. */
internal data class KeepScrolling(
    val direction: Direction = Direction.DOWN, val seconds: Int = EVERY,
) : ScreenAction {
    override val tool = "keep_scrolling"
    override val tier = Tier.REVERSIBLE
    override val description = "Keep scrolling ${direction.name.lowercase()}"
    override val summary = "every $seconds seconds"

    companion object {
        /** Seconds. */
        const val EVERY = 6
    }
}

internal data object StopScrolling : ScreenAction {
    override val tool = "stop_scrolling"
    override val tier = Tier.REVERSIBLE
    override val description = "Stop scrolling"
    override val summary = ""
    override val needsUnlock = false
}

/** The feeds of short videos that [OpenFeed] finds, and nothing else. */
internal enum class Feed(val usualApp: String, private val controlName: String?) {
    REELS("Instagram", "clips_tab"), SHORTS("YouTube", null);

    /** Its button on [screen]. The bar at the bottom comes last. */
    fun button(screen: List<ScreenElement>): ScreenElement? {
        val shown = screen.filter { it.isClickable }
        // "Reels", "Reels tab" or "Reels, tab 4 of 5", but not "Reels you may like".
        val label = Regex("${name.lowercase()}(?: tab)?(?:,.*)?", RegexOption.IGNORE_CASE)
        return shown.lastOrNull { controlName != null && it.name == controlName }
            ?: shown.lastOrNull { label.matches(it.label.trim()) }
    }
}

/** [app] is filled in by [Resolver], only for an app the user has allowed. */
internal data class OpenFeed(
    val feed: Feed, val name: String = feed.usualApp, val scrolling: KeepScrolling? = null,
    val app: App? = null,
) : ScreenAction {
    override val tool = "open_feed"
    override val tier = Tier.REVERSIBLE
    override val description = "Open ${feed.name.lowercase()} in ${app?.label ?: name}" +
        if (scrolling == null) "" else " and keep scrolling"
    override val summary = app?.packageName ?: ""
    override val texts = listOf(name)
}

internal data class WaitForElement(val text: String, val seconds: Int) : ScreenAction {
    override val tool = "wait_for_element"
    override val tier = Tier.REVERSIBLE
    override val description = "Wait for \"$text\" on the screen"
    override val summary = ""
    override val texts = listOf(text)
    override val readsOutsideText = true
}

internal data object TakeScreenshot : ScreenAction {
    override val tool = "take_screenshot"
    override val tier = Tier.REVERSIBLE
    override val description = "Take a screenshot"
    override val summary = ""
}

internal data class GlobalAction(val key: GlobalKey) : ScreenAction {
    override val tool = "global_action"
    override val tier = Tier.REVERSIBLE
    override val description = key.spoken.replaceFirstChar(Char::uppercase)
    override val summary = key.name.lowercase().replace('_', ' ')
    override val needsUnlock = false
}

/** What may be read, pressed and filled in. Unclear cases are refused. */
internal object ScreenRules {
    /** Screens about money or a PIN are left alone as a whole. */
    fun checkScreen(screen: Screen) {
        if (screen.elements.any { isPrivate(it.label + " " + it.value) }) {
            throw ToolError("private_screen", "That screen is about payments or a PIN, so I leave it alone.")
        }
    }

    /** Whether [text] is about cards, bank accounts or a PIN. */
    fun isPrivate(text: String) = PRIVATE.containsMatchIn(text)

    /** Hides codes and passwords in any text of [screen]. */
    private fun cleaner(screen: Screen): (String) -> String {
        // A code can stand apart from the word that announces it.
        val hasCode = screen.elements.any { Sensitive.mentionsCode(it.label + " " + it.value) }
        return { if (hasCode) Sensitive.redactNearCode(it) else Sensitive.redactExceptPrices(it) }
    }

    /** Looks at the cleaned text only, or this could be used to guess a code. */
    fun contains(screen: Screen, text: String): Boolean {
        val clean = cleaner(screen)
        return screen.elements.any {
            clean(it.label).contains(text, ignoreCase = true) ||
                !it.isPassword && clean(it.value).contains(text, ignoreCase = true)
        }
    }

    /** The screen without codes and passwords. */
    fun describe(screen: Screen, idFor: (SeenElement) -> String): Map<String, Any?> {
        val cleaned = cleaner(screen)
        fun clean(text: String) = cleaned(text).take(LONGEST_TEXT)
        return mapOf(
            "app" to screen.app.label,
            "elements" to screen.elements.take(MOST_ELEMENTS).map {
                buildMap {
                    if (it.isControl) put("element_id", idFor(SeenElement(screen, it)))
                    put("kind", it.kind)
                    put("text", clean(it.label))
                    if (it.isPassword) put("value", Sensitive.HIDDEN)
                    else if (it.value.isNotEmpty()) put("value", clean(it.value))
                    if (it.isChecked != null) put("checked", it.isChecked)
                }
            },
            "more" to (screen.elements.size > MOST_ELEMENTS),
        )
    }

    fun checkTap(element: ScreenElement, screen: Screen) {
        val label = element.label.trim()
        if (!element.isClickable || label.isEmpty()) {
            throw ToolError("not_allowed", "I cannot tell what that does, so I will not press it.")
        }
        val names = label + " " + spaced(element.name)
        if (FORBIDDEN.containsMatchIn(names)) throw leaveIt()
        // A list entry can contain these words without being such a button.
        val isShort = label.split(Regex("\\s+")).size <= 4
        if (SENDS.containsMatchIn(if (isShort) names else spaced(element.name))) {
            throw ToolError(
                "user_must_press", "It is ready, but sending, posting and calling from the screen is yours to press.",
            )
        }
        // "OK" means whatever the question above it says.
        if (GENERIC.matches(label) && screen.elements.any { FORBIDDEN.containsMatchIn(it.label) }) {
            throw leaveIt()
        }
    }

    fun checkType(element: ScreenElement, text: String, search: Boolean) {
        val names = element.label + " " + spaced(element.name)
        if (!element.isEditable || element.isPassword ||
            element.label.isBlank() && !isSearch(element) ||
            Sensitive.mentionsCode(names) || PRIVATE_FIELD.containsMatchIn(names)
        ) {
            throw ToolError("not_allowed", "I do not fill in that field.")
        }
        // Enter sends the text in some fields, and only searches in others.
        if (search && !isSearch(element)) {
            throw ToolError("not_allowed", "That is not a search field, so I do not press enter there.")
        }
        // Even without the word "code" next to it.
        if (Sensitive.HIDDEN in Sensitive.redact(text)) {
            throw ToolError("sensitive", "That looks like a code, so I will not write it.")
        }
    }

    /**
     * Steps that only look around: opening pages, menus and results, and
     * searching for words of the user's own. Text on a screen therefore cannot
     * make JARVIS search for, and so give away, anything else.
     */
    fun isOrdinary(action: Action, said: String): Boolean = when (action) {
        is TapElement -> action.target?.element?.let(::onlyOpens) ?: false
        is TypeText -> action.text.length <= LONGEST_SEARCH &&
            action.target?.element?.let(::isSearch) == true &&
            words(said).containsAll(words(action.text))
        else -> false
    }

    private fun onlyOpens(element: ScreenElement): Boolean {
        val label = element.label.trim()
        val name = spaced(element.name)
        // As in checkTap, a long list entry is judged by its name only.
        val isShort = label.split(Regex("\\s+")).size <= 4
        return element.isChecked == null && !GENERIC.matches(label) &&
            !CHANGES.containsMatchIn(if (isShort) "$label $name" else name)
    }

    private fun isSearch(element: ScreenElement): Boolean {
        val names = element.label + " " + spaced(element.name)
        return SEARCH.containsMatchIn(names) && !WRITES.containsMatchIn(names)
    }

    private fun words(text: String) =
        Regex("[\\p{L}\\p{M}\\p{N}]+").findAll(text.lowercase()).map { it.value }.toSet()

    private fun leaveIt() = ToolError(
        "not_allowed", "That could pay, delete or change something important, so I leave it to you.",
    )

    /** "btnPayNow" and "pay_now" as separate words. */
    private fun spaced(name: String) = name.replace(Regex("(?<=[a-z])(?=[A-Z])|[^A-Za-z]+"), " ")

    private fun anyOf(list: String) =
        Regex("(?<![\\p{L}\\p{N}])(?:$list)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

    private val PRIVATE = anyOf(
        "upi pin|m?pin code|enter (?:your )?(?:\\d.digit )?(?:upi |m)?pin|cvv|cvc|card number|debit card|credit card" +
            "|net ?banking|ifsc|account number|expiry date|scan (?:and|&|to) pay|upi id",
    )
    private val FORBIDDEN = anyOf(
        "pay(?:ment|ments|ing)?|buy|purchase|place order|order now|check ?out|subscribe|donate|recharge" +
            "|upi|transfer|withdraw|delete|remove|erase|clear|uninstall|install|format|reset|allow|permit" +
            "|grant|authori[sz]e|permissions?|password|passcode|pin|sign (?:in|out|up)|log ?(?:in|out)" +
            "|deactivate|disable|turn off" +
            "|sell|invest|redeem|trade|square off|exit (?:position|all)|place (?:bid|trade)|bid" +
            "|add (?:money|cash|funds)|start sip|(?:cancel|modify) order|book now",
    )
    private val SENDS = anyOf(
        "send|post|publish|tweet|share|submit|reply|comment|call|dial|video call|voice call",
    )
    /** These change something, for example for other people, so they need a yes. */
    private val CHANGES = anyOf(
        "follow|unfollow|like|unlike|dislike|react|join|leave|accept|decline|reject|block|unblock" +
            "|report|invite|add|save|edit|rename|confirm|cancel|start|stop|create|new|upload|record" +
            "|turn on|enable|mute|archive|rate|vote|book|reserve|request|apply|register|connect" +
            "|activate|claim|mark|undo|go live",
    )
    private val SEARCH = anyOf("search|find|look ?up")
    private val WRITES = anyOf("message|chat|ask|comment|reply|post|caption|status|note")
    private val GENERIC = Regex(
        "(?:ok|okay|yes|continue|confirm|proceed|next|done|agree|i agree|accept|got it|apply|save)[.! ]*",
        RegexOption.IGNORE_CASE,
    )
    private val PRIVATE_FIELD = anyOf("card|account|upi|amount|quantity|qty|lots|iban|ifsc|password|user ?name|pass ?word")

    private const val MOST_ELEMENTS = 150
    private const val LONGEST_TEXT = 200
    private const val LONGEST_SEARCH = 100
}
