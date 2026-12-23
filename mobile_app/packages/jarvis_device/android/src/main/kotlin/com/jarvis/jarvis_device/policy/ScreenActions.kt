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
}

/** [target] is filled in by [Resolver]. */
internal data class TypeText(
    val elementId: String, val text: String, val target: SeenElement? = null,
) : ScreenAction {
    override val tool = "type_text"
    override val tier = Tier.CONFIRM
    override val description = "Write into ${target?.shown}: $text"
    override val verb = "write"
    override val summary = target?.screen?.app?.packageName ?: ""
    override val texts = listOf(text)
}

internal data class Scroll(val direction: Direction) : ScreenAction {
    override val tool = "scroll"
    override val tier = Tier.REVERSIBLE
    override val description = "Scroll ${direction.name.lowercase()}"
    override val summary = direction.name.lowercase()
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
        return { if (hasCode) Sensitive.redactNearCode(it) else Sensitive.redact(it) }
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

    fun checkType(element: ScreenElement, text: String) {
        val names = element.label + " " + spaced(element.name)
        if (!element.isEditable || element.isPassword || element.label.isBlank() ||
            Sensitive.mentionsCode(names) || PRIVATE_FIELD.containsMatchIn(names)
        ) {
            throw ToolError("not_allowed", "I do not fill in that field.")
        }
        // Even without the word "code" next to it.
        if (Sensitive.HIDDEN in Sensitive.redact(text)) {
            throw ToolError("sensitive", "That looks like a code, so I will not write it.")
        }
    }

    private fun leaveIt() = ToolError(
        "not_allowed", "That could pay, delete or change something important, so I leave it to you.",
    )

    /** "btnPayNow" and "pay_now" as separate words. */
    private fun spaced(name: String) = name.replace(Regex("(?<=[a-z])(?=[A-Z])|[^A-Za-z]+"), " ")

    private fun words(list: String) =
        Regex("(?<![\\p{L}\\p{N}])(?:$list)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

    private val PRIVATE = words(
        "upi pin|m?pin code|enter (?:your )?(?:\\d.digit )?(?:upi |m)?pin|cvv|cvc|card number|debit card|credit card" +
            "|net ?banking|ifsc|account number|expiry date|scan (?:and|&|to) pay|upi id",
    )
    private val FORBIDDEN = words(
        "pay(?:ment|ments|ing)?|buy|purchase|place order|order now|check ?out|subscribe|donate|recharge" +
            "|upi|transfer|withdraw|delete|remove|erase|clear|uninstall|install|format|reset|allow|permit" +
            "|grant|authori[sz]e|permissions?|password|passcode|pin|sign (?:in|out|up)|log ?(?:in|out)" +
            "|deactivate|disable|turn off",
    )
    private val SENDS = words(
        "send|post|publish|tweet|share|submit|reply|comment|call|dial|video call|voice call",
    )
    private val GENERIC = Regex(
        "(?:ok|okay|yes|continue|confirm|proceed|next|done|agree|i agree|accept|got it|apply|save)[.! ]*",
        RegexOption.IGNORE_CASE,
    )
    private val PRIVATE_FIELD = words("card|account|upi|amount|iban|ifsc|password|user ?name|pass ?word")

    private const val MOST_ELEMENTS = 150
    private const val LONGEST_TEXT = 200
}
