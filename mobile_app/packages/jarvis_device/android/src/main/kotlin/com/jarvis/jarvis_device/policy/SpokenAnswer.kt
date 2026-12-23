package com.jarvis.jarvis_device.policy

/**
 * Reads the user's spoken answer to a question. A plain "yes" is too easy to
 * say, or mishear, by accident, so a yes has to name the action: "yes, send".
 * Anything unclear is neither a yes nor a no.
 */
internal object SpokenAnswer {
    /** Ends with "cancel", so an echo of it could never sound like a yes. */
    fun prompt(action: Action) = "Say yes, ${action.verb}, to go ahead. Or say no to cancel."

    fun isYes(words: String, action: Action): Boolean =
        Regex("(?:yes|yeah|yep) ${Regex.escape(action.verb)}(?: it)?(?: please)?")
            .matches(clean(words))

    /** What to say when an answer was meant as a yes but did not count. Null for anything else. */
    fun hint(words: String, action: Action): String? = when {
        isYes(words, action) -> "I could not be sure enough of that. Say it again, or tap Confirm."
        PLAIN_YES.matches(clean(words)) -> prompt(action)
        else -> null
    }

    fun isNo(words: String): Boolean = NO.containsMatchIn(clean(words))

    private fun clean(words: String) = words.lowercase().replace('’', '\'')
        .replace(Regex("[^\\p{L}\\p{N}' ]"), " ").trim().replace(Regex("\\s+"), " ")

    private val NO = Regex(
        "\\b(?:no|nope|cancel|stop|close|exit|quit|enough|don't|do not|never mind|wait)\\b",
    )
    private val PLAIN_YES = Regex("(?:yes|yeah|yep|ok|okay|sure|confirm|go ahead|do it)(?: .*)?")
}
