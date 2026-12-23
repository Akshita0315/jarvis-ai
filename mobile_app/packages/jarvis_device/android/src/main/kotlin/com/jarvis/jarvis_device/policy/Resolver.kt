package com.jarvis.jarvis_device.policy

/**
 * Replaces the names and ids in a proposal with what they really stand for on
 * this phone, so that the user confirms the real thing and not a claim about it.
 */
internal class Resolver(
    private val apps: AppGate,
    private val contacts: ContactLookup,
    private val files: FileLookup,
    /** The newest notification from someone that takes a reply. */
    private val messageFrom: (String) -> PhoneNotification?,
    private val isLocked: () -> Boolean,
    /** Who the user said they mean by a name. The question still reads out the real contact. */
    private val nickname: (String) -> String? = { null },
) {
    fun resolve(action: Action, session: CommandSession): Action = when (action) {
        is OpenApp -> action.copy(app = apps.find(action.name))
        is OpenFeed -> action.copy(app = apps.find(action.name))
        is PlaceCall -> {
            val person = recipient(action.to, session)
            action.copy(person = person, isEmergency = isEmergency(person.number))
        }
        is SendSms -> action.copy(person = messageRecipient(action.to, session))
        is SendChatMessage -> action.copy(
            app = whatsApp(), person = messageRecipient(action.to, session),
        )
        is ReadChat -> action.copy(
            app = whatsApp(), person = messageRecipient(action.from, session),
        )
        is CreateCalendarEvent -> action.also {
            if (!it.end.isAfter(it.start)) throw badTimes()
        }
        is UpdateCalendarEvent -> resolveUpdate(action, session)
        // Refused before the user is asked, and checked again before acting.
        is TapElement -> action.copy(
            target = seen(action.elementId, session)
                .also { ScreenRules.checkTap(it.element, it.screen) },
        )
        is TypeText -> action.copy(
            target = seen(action.elementId, session)
                .also { ScreenRules.checkType(it.element, action.text, action.search) },
        )
        is ListNotifications -> action.copy(app = action.name?.let(apps::find))
        is OpenNotification -> action.copy(
            target = notification(action.id, session).also {
                if (!it.notification.canOpen) {
                    throw ToolError("cannot_open", "That notification does not open anything.")
                }
            },
        )
        is ReplyToNotification -> action.copy(
            target = (action.id?.let { notification(it, session) } ?: newestFrom(checkNotNull(action.from)))
                .also { NotificationRules.checkReply(it.notification, action.message) },
        )
        is DismissNotifications ->
            action.copy(targets = action.ids.map { notification(it, session) })
        is ShareFile -> action.copy(
            file = files.newest(action.which)
                ?: throw ToolError("no_file", "I could not find a ${action.which.spoken}."),
        )
        else -> action
    }

    private fun notification(id: String, session: CommandSession) =
        session.item<SeenNotification>(id)
            ?: throw ToolError("not_found", "I need to read your notifications again first.")

    private fun newestFrom(name: String) = messageFrom(name)?.let(::SeenNotification)
        ?: throw ToolError("no_message", "There is no new message from $name to answer.")

    private fun whatsApp() = apps.find("WhatsApp").also {
        // Another app could use the name.
        if (!AppGate.isWhatsApp(it)) throw ToolError("app_not_found", "WhatsApp is not installed.")
    }

    // People

    /** A name that only sounds alike is good enough: the question reads out the real one. */
    fun findPeople(name: String): List<Person> =
        People.bestMatches(name, contacts.contactsLike(name))
            .ifEmpty { People.soundingLike(name, contacts.allContacts()) }

    private fun messageRecipient(to: String, session: CommandSession): Person {
        val person = recipient(to, session)
        if (isEmergency(person.number) || person.number.length < 7) {
            throw ToolError("not_allowed", "I do not send messages to short or emergency numbers.")
        }
        return person
    }

    private fun recipient(to: String, session: CommandSession): Person {
        val person = session.item<Person>(to) ?: numberOf(to, session) ?: personNamed(to)
        val number = People.plainNumber(person.number)
            // Codes such as *21*...# change phone settings.
            ?: throw ToolError("not_allowed", "I do not dial codes, only ordinary phone numbers.")
        return person.copy(name = person.name.replace(HIDDEN_CHARACTERS, ""), number = number)
    }

    /** Null when [to] is a name. */
    private fun numberOf(to: String, session: CommandSession): Person? {
        if (to.any(Char::isLetter)) return null
        val number = People.plainNumber(to)
            ?: throw ToolError("not_allowed", "I do not dial codes, only ordinary phone numbers.")
        // A message or web page could name a number; only the user may choose one.
        if (!session.saidNumber(number)) {
            throw ToolError("not_yours", "That number did not come from you, so I will not use it.")
        }
        return contacts.contactWith(number)?.copy(number = number) ?: Person("", number)
    }

    private fun personNamed(name: String): Person {
        val people = findPeople(nickname(name) ?: name)
        if (people.isEmpty()) {
            throw ToolError("contact_not_found", "I could not find $name in your contacts.")
        }
        People.onlyChoice(people)?.let { return it }
        // Whoever holds a locked phone should not learn these names.
        if (isLocked()) throw ToolError("locked", PolicyEngine.UNLOCK)
        val names = people.take(5).joinToString("; ") { "${it.name} ${it.label}".trim() }
        throw ToolError("several_contacts", "I found several: $names. Say which one you mean.")
    }

    private fun isEmergency(number: String) =
        number in People.EMERGENCY || contacts.isEmergencyNumber(number)

    private fun seen(id: String, session: CommandSession) = session.item<SeenElement>(id)
        ?: throw ToolError("not_found", "I need to read the screen again first.")

    // Calendar

    private fun resolveUpdate(action: UpdateCalendarEvent, session: CommandSession): Action {
        val event = session.item<CalendarEvent>(action.eventId)
            ?: throw ToolError("not_found", "I need to read your calendar again first.")
        if (event.hasGuests) {
            throw ToolError("not_allowed", "Other people are invited to that event, so I leave it alone.")
        }
        if (event.repeats || event.isAllDay) {
            throw ToolError("not_allowed", "I only change single events that have a start time.")
        }
        val start = action.start ?: event.start
        // Moving the start moves the whole event.
        val length = java.time.Duration.between(event.start, event.end)
        val end = action.end ?: if (action.start != null) start.plus(length) else event.end
        if (!end.isAfter(start)) throw badTimes()
        return action.copy(start = start, end = end, event = event)
    }

    private fun badTimes() = ToolError("invalid_arguments", "The end has to be after the start.")

    private companion object {
        val HIDDEN_CHARACTERS = Regex("[\\p{Cc}\\p{Cf}]")
    }
}

/** Choosing the right phone number. */
internal object People {
    val EMERGENCY = setOf(
        "112", "911", "999", "000", "100", "101", "102", "108", "1091", "1098", "1930",
    )

    /** Digits only, with an optional plus. Null for anything else. */
    fun plainNumber(text: String): String? =
        text.replace(Regex("[\\s().-]"), "").takeIf { Regex("\\+?[0-9]{3,15}").matches(it) }

    /** The best kind of match first: the whole name, whole words, then beginnings. */
    fun bestMatches(name: String, contacts: List<Person>): List<Person> {
        val wanted = words(name).ifEmpty { return emptyList() }
        val kinds = listOf<(List<String>) -> Boolean>(
            { it == wanted },
            { it.containsAll(wanted) },
            { found -> wanted.all { word -> found.any { it.startsWith(word) } } },
        )
        return kinds.firstNotNullOfOrNull { fits ->
            contacts.filter { fits(words(it.name)) }.ifEmpty { null }
        }.orEmpty().distinctBy { it.contact to plainNumber(it.number) }
    }

    /**
     * The contacts whose name is written almost like [name], because speech
     * recognition spells names its own way: "Rasgulle" for Rasgulla.
     */
    fun soundingLike(name: String, contacts: List<Person>): List<Person> {
        val wanted = words(name).joinToString("")
        // Short names differ by a letter and still belong to other people.
        val most = when (wanted.length) {
            in 0..4 -> return emptyList()
            in 5..7 -> 1
            else -> 2
        }
        val close = contacts.mapNotNull { person ->
            val parts = words(person.name)
            // Any words next to each other: "Ras Gulla" in "Ras Gulla College".
            val differences = parts.indices.flatMap { from ->
                (from + 1..parts.size).map { to -> parts.subList(from, to).joinToString("") }
            }.filter { it.first() == wanted.first() }.minOfOrNull { differences(wanted, it) }
            differences?.takeIf { it <= most }?.let { person to it }
        }
        val least = close.minOfOrNull { it.second }
        return close.filter { it.second == least }.map { it.first }
            .distinctBy { it.contact to plainNumber(it.number) }
    }

    /** How many letters to change, add or leave out. */
    private fun differences(one: String, other: String): Int {
        var row = IntArray(other.length + 1) { it }
        for (i in one.indices) {
            val next = IntArray(other.length + 1)
            next[0] = i + 1
            for (j in other.indices) {
                val changed = row[j] + if (one[i] == other[j]) 0 else 1
                next[j + 1] = minOf(changed, row[j + 1] + 1, next[j] + 1)
            }
            row = next
        }
        return row[other.length]
    }

    /** The number to use, if all of them belong to one contact and one stands out. */
    fun onlyChoice(people: List<Person>): Person? {
        if (people.size == 1) return people.single()
        if (people.distinctBy { it.contact }.size > 1) return null
        return people.singleOrNull { it.isMain }
            ?: people.singleOrNull { it.label.equals("mobile", ignoreCase = true) }
    }

    fun words(text: String) =
        text.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }
}
