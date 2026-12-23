package com.jarvis.jarvis_device.policy

/** Actions inside one WhatsApp chat. [ChatControl] runs them. */
internal sealed interface ChatAction : Action {
    /** Both are filled in by [Resolver]. */
    val person: Person?
    val app: App?
}

/** Sent through WhatsApp's own screen, since it offers apps no other way. */
internal data class SendChatMessage(
    val to: String, val message: String, override val person: Person? = null,
    override val app: App? = null,
) : ChatAction {
    override val tool = "send_chat_message"
    override val tier = Tier.CONFIRM
    override val description =
        "Send a ${app?.label} message to ${person?.describe()}. The message is: $message"
    override val spoken get() =
        "Send a ${app?.label} message to ${person?.spoken}. The message is: $message"
    override val verb = "send"
    override val summary = app?.packageName ?: ""
    override val texts = listOf(message)
}

/** Opens the chat, which also marks its messages as read. */
internal data class ReadChat(
    val from: String, override val person: Person? = null, override val app: App? = null,
) : ChatAction {
    override val tool = "read_chat"
    override val tier = Tier.REVERSIBLE
    override val description = "Open and read your ${app?.label} chat with ${person?.shown}"
    override val summary = app?.packageName ?: ""
    override val needsUnlock = true
    override val readsOutsideText = true
}

/** One thing on the screen with everything inside it. */
internal class ScreenNode(
    val element: ScreenElement, val isList: Boolean = false,
    val children: List<ScreenNode> = emptyList(),
) {
    val all: Sequence<ScreenNode> get() = sequenceOf(this) + children.asSequence().flatMap { it.all }
}

internal class ScreenTree(val app: App, val window: Int, val root: ScreenNode)

/** [text] is null for a photo, a voice message and the like. */
internal data class ChatMessage(val isMine: Boolean, val text: String?)

/** What JARVIS found in a WhatsApp window. */
internal class Chat(
    val window: Int, val title: String?, val box: ScreenElement?, val send: ScreenElement?,
    val messages: List<ChatMessage>,
)

/**
 * Finds its way in a WhatsApp chat by the names WhatsApp gives its controls.
 * Whatever is missing or found twice counts as not there, so that a new
 * version of WhatsApp leads to doing nothing and not to a wrong press.
 */
internal object ChatRules {
    fun find(tree: ScreenTree): Chat {
        val all = tree.root.all.toList()
        fun only(name: String, fits: (ScreenElement) -> Boolean) =
            all.map { it.element }.filter { it.name == name && fits(it) }.singleOrNull()
        return Chat(
            tree.window,
            only("conversation_contact_name") { it.label.isNotBlank() }?.label,
            only("entry") { it.isEditable },
            only("send") { it.isClickable },
            messages(all.find { it.isList && isRow(it) }?.children.orEmpty()),
        )
    }

    private fun ScreenNode.has(name: String) = all.any { it.element.name == name }

    private fun isRow(node: ScreenNode) = node.has("message_text") || node.has("date")

    private fun messages(rows: List<ScreenNode>) = rows.filter(::isRow).map { row ->
        val text = row.all.filter { it.element.name == "message_text" }
            .joinToString(" ") { it.element.label }.trim()
        // Only the user's own messages show whether they were delivered.
        ChatMessage(row.has("status"), text.ifEmpty { null })
    }

    /** Whether the open chat is with [person], and not one that was open before. */
    fun isWith(chat: Chat, person: Person): Boolean {
        val title = chat.title?.removeSuffix("(You)")?.trim() ?: return false
        if (title.none(Char::isLetter)) {
            val shown = title.filter(Char::isDigit)
            if (shown.length >= 7) return shown.takeLast(10) == person.number.takeLast(10)
        }
        val name = People.words(person.name)
        return if (name.isEmpty()) person.name.isNotBlank() && person.name.trim() == title
        else name == People.words(title)
    }

    fun holds(chat: Chat, message: String) =
        chat.box != null && plain(chat.box.value) == plain(message)

    fun isReadyToSend(chat: Chat, action: SendChatMessage) = chat.send != null &&
        isWith(chat, checkNotNull(action.person)) && holds(chat, action.message)

    /** The chat without codes, passwords and bank details. */
    fun describe(chat: Chat, person: Person): Map<String, Any?> {
        // A code can stand in another message than the word that announces it.
        val hasCode = chat.messages.any { Sensitive.mentionsCode(it.text.orEmpty()) }
        fun clean(text: String) = when {
            ScreenRules.isPrivate(text) -> Sensitive.HIDDEN
            hasCode -> Sensitive.redactNearCode(text)
            else -> Sensitive.redact(text)
        }
        return mapOf(
            "with" to person.shown,
            "messages" to chat.messages.takeLast(MOST).map {
                buildMap {
                    put("from", if (it.isMine) "you" else "them")
                    put("kind", if (it.text == null) "other" else "text")
                    if (it.text != null) put("text", clean(it.text).take(LONGEST_TEXT))
                }
            },
        )
    }

    private fun plain(text: String) = text.trim().replace(Regex("\\s+"), " ")

    private const val MOST = 20
    private const val LONGEST_TEXT = 500
}
