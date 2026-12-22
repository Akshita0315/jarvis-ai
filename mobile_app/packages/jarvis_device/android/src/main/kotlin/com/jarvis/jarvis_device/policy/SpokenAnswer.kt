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

    fun isNo(words: String): Boolean = NO.containsMatchIn(clean(words))

    private fun clean(words: String) = words.lowercase().replace('’', '\'')
        .replace(Regex("[^\\p{L}\\p{N}' ]"), " ").trim().replace(Regex("\\s+"), " ")

    private val NO = Regex("\\b(?:no|nope|cancel|stop|don't|do not|never mind|wait)\\b")
}
