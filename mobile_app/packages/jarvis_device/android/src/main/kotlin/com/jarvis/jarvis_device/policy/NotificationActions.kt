package com.jarvis.jarvis_device.policy

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One message inside a notification. [sender] is null when it is the title. */
internal data class Message(val sender: String?, val text: String)

/** What a notification says. [key] is Android's own name for it. */
internal data class PhoneNotification(
    val key: String,
    val app: App,
    /** Usually who it is from, or the name of the group. */
    val title: String,
    val messages: List<Message>,
    val at: LocalDateTime,
    val canReply: Boolean = false,
    val canOpen: Boolean = true,
    /** Posted by the phone's SMS app, where anyone can choose their name. */
    val isSms: Boolean = false,
) {
    /** False as soon as another message arrives in it. */
    fun saysTheSameAs(other: PhoneNotification) = key == other.key && app == other.app &&
        title == other.title && messages == other.messages
}

/** A notification that the language model was shown during this command. */
internal class SeenNotification(val notification: PhoneNotification) {
    /** For the question to the user, so with the number if there is no name. */
    val from = NotificationRules.sender(notification, showNumber = true)
    val shown = "$from in ${notification.app.label}"
}

/** Actions on notifications and players. [NotificationControl] runs them. */
internal sealed interface NotificationAction : Action {
    override val needsUnlock get() = true
}

/** [app] is filled in by [Resolver] when the user named one. [from] is a person. */
internal data class ListNotifications(
    val name: String?, val from: String? = null, val app: App? = null,
) : NotificationAction {
    override val tool = "list_notifications"
    override val tier = Tier.READ_ONLY
    override val description = "Read your ${app?.let { "${it.label} " }.orEmpty()}notifications" +
        from?.let { " from $it" }.orEmpty()
    override val summary = app?.packageName ?: ""
    override val texts = listOfNotNull(name, from)
    override val readsOutsideText = true
}

/** [target] is filled in by [Resolver]. */
internal data class OpenNotification(
    val id: String, val target: SeenNotification? = null,
) : NotificationAction {
    override val tool = "open_notification"
    override val tier = Tier.REVERSIBLE
    override val description = "Open the notification from ${target?.shown}"
    override val summary = target?.notification?.app?.packageName ?: ""
}

/** Exactly one of [id] and [from] is set. [target] is filled in by [Resolver]. */
internal data class ReplyToNotification(
    val id: String?, val from: String?, val message: String, val target: SeenNotification? = null,
) : NotificationAction {
    override val tool = "reply_to_notification"
    override val tier = Tier.CONFIRM
    override val description = "Reply to ${target?.shown}. The message is: $message"
    override val verb = "send"
    override val summary = target?.notification?.app?.packageName ?: ""
    override val texts = listOfNotNull(message, from)
}

/** [targets] is filled in by [Resolver]. */
internal data class DismissNotifications(
    val ids: List<String>, val targets: List<SeenNotification> = emptyList(),
) : NotificationAction {
    override val tool = "dismiss_notifications"
    override val tier = Tier.CONFIRM
    override val description = "Dismiss ${count(targets.size)}: ${names()}"
    override val verb = "dismiss"
    override val summary = count(targets.size)

    private fun names() =
        if (targets.size <= 3) targets.joinToString("; ") { it.shown }
        else targets.groupingBy { it.notification.app.label }.eachCount()
            .map { (app, number) -> "$number in $app" }.joinToString(", ")

    private fun count(number: Int) = if (number == 1) "1 notification" else "$number notifications"
}

internal data object GetNowPlaying : NotificationAction {
    override val tool = "get_now_playing"
    override val tier = Tier.READ_ONLY
    override val description = "See what is playing"
    override val summary = ""
    override val needsUnlock = false
    // Whoever made the song or video chose its title.
    override val readsOutsideText = true
}

// Lower-case names match the values in shared/tools.json.
internal enum class SharedKind(val spoken: String) {
    LATEST_PHOTO("photo"), LATEST_SCREENSHOT("screenshot")
}

internal data class SharedFile(val id: Long, val addedAt: LocalDateTime)

/** Opens Android's share screen, where the user picks the app and the person. */
internal data class ShareFile(val which: SharedKind, val file: SharedFile? = null) : Action {
    override val tool = "share_file"
    override val tier = Tier.CONFIRM
    override val description =
        "Share your latest ${which.spoken}, from ${file?.addedAt?.let(WHEN::format)}. " +
            "You choose the app and the person next"
    override val verb = "share"
    override val summary = "latest ${which.spoken}"

    private companion object {
        val WHEN: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM, HH:mm", Locale.ENGLISH)
    }
}

/** What may be read out or passed on. Unclear cases are left out. */
internal object NotificationRules {
    enum class Kind {
        TEXT,

        /** Holds a one-time code. Only the sender may be named. */
        CODE,

        /** Holds something that could be a code, password or card number. */
        PRIVATE,

        /** From a bank, company or other machine: not read at all. */
        AUTOMATED,
    }

    fun kind(notification: PhoneNotification): Kind {
        val mentionsCode = mentionsCode(notification)
        val isHidden = Sensitive.isIn(everything(notification)) ||
            name(notification.title, mentionsCode) == null || notification.messages.any {
                val text = it.text
                Sensitive.HIDDEN in
                    if (mentionsCode) Sensitive.redactNearCode(text) else Sensitive.redact(text)
            }
        return when {
            isHidden && mentionsCode -> Kind.CODE
            isAutomated(notification) -> Kind.AUTOMATED
            isHidden -> Kind.PRIVATE
            else -> Kind.TEXT
        }
    }

    /** A code can stand apart from the word that announces it. */
    private fun mentionsCode(notification: PhoneNotification) =
        Sensitive.mentionsCode(everything(notification))

    private fun everything(notification: PhoneNotification) = notification.messages.map { it.text }
        .plus(listOfNotNull(notification.title.takeUnless(::isPhoneNumber))).joinToString(" ")

    fun sender(notification: PhoneNotification, showNumber: Boolean = false): String =
        name(notification.title, mentionsCode(notification), showNumber)?.ifEmpty { null }
            ?: notification.app.label

    /** Whether it is from [name], or also holds a message by them unless [titleOnly]. */
    fun isFrom(notification: PhoneNotification, name: String, titleOnly: Boolean = false): Boolean {
        val wanted = People.words(name).ifEmpty { return false }
        // Only names that may be said, or this could be used to guess a code.
        val names = listOf(sender(notification)) +
            if (titleOnly) emptyList()
            else notification.messages.mapNotNull { it.sender?.let { sender -> name(sender, false) } }
        return names.map(People::words).any { found ->
            wanted.all { word -> found.any { it.startsWith(word) } }
        }
    }

    /** What the language model and the reply may contain. */
    fun describe(notification: PhoneNotification, id: String): Map<String, Any?> {
        val kind = kind(notification)
        return buildMap {
            put("notification_id", id)
            put("app", notification.app.label)
            put("from", sender(notification))
            put("at", notification.at.format(MINUTES))
            put("kind", kind.name.lowercase())
            if (kind == Kind.TEXT) put("text", text(notification))
            put("can_reply", canReply(notification))
        }
    }

    /** Never when the question could not say who gets the reply. */
    fun canReply(notification: PhoneNotification) = notification.canReply &&
        !isAutomated(notification) &&
        !name(notification.title, mentionsCode(notification)).isNullOrEmpty()

    fun checkReply(notification: PhoneNotification, message: String) {
        if (!canReply(notification)) {
            throw ToolError("cannot_reply", "That notification does not take a reply.")
        }
        // Even without the word "code" next to it.
        if (Sensitive.HIDDEN in Sensitive.redact(message)) {
            throw ToolError("sensitive", "That looks like a code, so I will not send it.")
        }
    }

    private fun text(notification: PhoneNotification): String {
        val text = notification.messages.joinToString("\n") {
            val sender = it.sender?.let { name -> "${name(name, false) ?: "Someone"}: " }.orEmpty()
            sender + Sensitive.redact(it.text)
        }
        // The newest message of a chat comes last.
        return if (notification.messages.size > 1) text.takeLast(LONGEST_TEXT) else text.take(LONGEST_TEXT)
    }

    /**
     * Null when the name could be or hold a code. A group called "Batch 2024"
     * is fine, unless the notification is about a code.
     */
    private fun name(name: String, nearCode: Boolean, showNumber: Boolean = false): String? {
        if (isPhoneNumber(name)) return if (showNumber) name.trim() else "an unknown number"
        val clean = name.replace(CONTROL, " ").trim()
        val hidden = when {
            nearCode -> Sensitive.redactNearCode(clean)
            clean.none(Char::isLetter) -> Sensitive.redact(clean)
            else -> if (Sensitive.isIn(clean)) Sensitive.HIDDEN else clean
        }
        return clean.take(LONGEST_NAME).takeIf { Sensitive.HIDDEN !in hidden }
    }

    private fun isPhoneNumber(name: String) =
        People.plainNumber(name.replace(CONTROL, ""))?.let { it.removePrefix("+").length >= 9 } ?: false

    private fun isAutomated(notification: PhoneNotification): Boolean {
        val title = notification.title.trim()
        return SENDER_ID.matches(title) || SHORT_CODE.matches(title) || MONEY.containsMatchIn(title) ||
            notification.isSms && COMPANY_NAME.matches(title)
    }

    private val MINUTES = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
    private val CONTROL = Regex("[\\p{Cc}\\p{Cf}]")

    /** Such as VM-HDFCBK or AX-620016-S. */
    private val SENDER_ID = Regex("[A-Z]{2}-[A-Z0-9]{3,11}(?:-[A-Z])?")
    private val SHORT_CODE = Regex("[0-9][0-9 -]{1,8}")

    /** An SMS contact is rarely saved in capitals only; company names are. */
    private val COMPANY_NAME = Regex("[A-Z0-9-]{5,14}")
    private val MONEY = Regex(
        "(?<![\\p{L}\\p{N}])(?:[a-z]*bank|upi|bhim|paytm|phone ?pe|g ?pay|google pay|sbi|hdfc|icici" +
            "|axis|kotak|credit card|debit card|wallet)(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    private const val LONGEST_TEXT = 500
    private const val LONGEST_NAME = 80
}
