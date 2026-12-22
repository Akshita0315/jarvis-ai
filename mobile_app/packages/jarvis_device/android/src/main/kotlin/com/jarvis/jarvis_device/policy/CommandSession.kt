package com.jarvis.jarvis_device.policy

/** Where a command came from. Only [VOICE] may reach actions that need a yes. */
internal enum class Origin { VOICE, APP, SAFETY_SCREEN }

/**
 * One command from the user. Tools only run inside a session, and only native
 * code can start one, so text in a message or on a web page never can.
 */
internal class CommandSession(
    val id: String,
    val origin: Origin,
    private val words: String,
    val expiresAt: Long,
    /** Something was playing on the speaker, so it may be what gave the command. */
    private val mediaWasPlaying: Boolean = false,
) {
    /** Set once this command has read text from outside, which may be hostile. */
    var hasReadOutsideText = false

    fun allows(action: Action) =
        !mediaWasPlaying || action is MediaControl || action is SetVolume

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
}
