package com.jarvis.jarvis_device.policy

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One phone number. [name] is empty when it is not in the contacts. */
internal data class Person(
    val name: String,
    val number: String,
    val label: String = "",
    val isMain: Boolean = false,
    val contact: Long = 0,
) {
    /** For the confirmation: always the number too, since a name can mislead. */
    fun describe(number: String = this.number) =
        if (name.isEmpty()) "$number, which is not in your contacts"
        else listOf(name, label, number).filter { it.isNotEmpty() }.joinToString(", ")

    /** Digit by digit, or it would be read as one huge number. */
    val spoken get() = describe(number.toList().joinToString(" "))

    /** What the language model may see: never the number. */
    val shown get() = name.ifEmpty { "the number you said" }
}

internal data class CalendarEvent(
    val id: Long,
    val title: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val location: String?,
    val isAllDay: Boolean = false,
    val hasGuests: Boolean = false,
    val repeats: Boolean = false,
)

internal data object GetTime : Action {
    override val tool = "get_time"
    override val tier = Tier.READ_ONLY
    override val description = "Read the time"
    override val summary = ""
}

/** The backend looks it up, so the name of the place leaves the phone. */
internal data class GetWeather(val place: String) : Action {
    override val tool = "get_weather"
    override val tier = Tier.READ_ONLY
    override val description = "Look up the weather in $place"
    override val summary = ""
    override val texts = listOf(place)
    override val leavesPhone = true
}

internal data class FindContact(val name: String) : Action {
    override val tool = "find_contact"
    override val tier = Tier.READ_ONLY
    override val description = "Look up $name in your contacts"
    override val summary = ""
    override val texts = listOf(name)
    override val needsUnlock = true
}

/** [person] is filled in by [Resolver], from the user's own contacts. */
internal data class PlaceCall(
    val to: String, val person: Person? = null, val isEmergency: Boolean = false,
) : Action {
    override val tool = "place_call"
    // Only opens the dialler with the number, so help is never held up.
    override val tier = if (isEmergency) Tier.REVERSIBLE else Tier.CONFIRM
    override val description =
        if (isEmergency) "Open the dialler with ${person?.number}" else "Call ${person?.describe()}"
    override val spoken get() = "Call ${person?.spoken}"
    override val verb = "call"
    override val summary = if (isEmergency) "emergency number" else ""
}

internal data class SendSms(
    val to: String, val message: String, val person: Person? = null,
) : Action {
    override val tool = "send_sms"
    override val tier = Tier.CONFIRM
    override val description = "Send an SMS to ${person?.describe()}. The message is: $message"
    override val spoken get() = "Send an SMS to ${person?.spoken}. The message is: $message"
    override val verb = "send"
    override val summary = ""
    override val texts = listOf(message)
}

/** Android gives apps no way to send in WhatsApp, so the user presses Send. */
internal data class SendChatMessage(
    val to: String, val message: String, val person: Person? = null, val app: App? = null,
) : Action {
    override val tool = "send_chat_message"
    override val tier = Tier.CONFIRM
    override val description =
        "Write to ${person?.describe()} in ${app?.label}. The message is: $message"
    override val spoken get() =
        "Write to ${person?.spoken} in ${app?.label}. The message is: $message"
    override val verb = "write"
    override val summary = app?.packageName ?: ""
    override val texts = listOf(message)
}

internal data class ListCalendarEvents(val from: LocalDate, val to: LocalDate) : Action {
    override val tool = "list_calendar_events"
    override val tier = Tier.READ_ONLY
    override val description = "Read your calendar from $from to $to"
    override val summary = "$from to $to"
    override val needsUnlock = true
    // Anyone can send an invitation.
    override val readsOutsideText = true
}

internal data class CreateCalendarEvent(
    val title: String, val start: LocalDateTime, val end: LocalDateTime, val location: String?,
) : Action {
    override val tool = "create_calendar_event"
    override val tier = Tier.CONFIRM
    override val description = "Add to your calendar: ${describeEvent(title, start, end, location)}"
    override val verb = "add"
    override val summary = "at $start"
    override val texts = listOfNotNull(title, location)
}

/** [event] is filled in by [Resolver]. Values that stay the same are null. */
internal data class UpdateCalendarEvent(
    val eventId: String, val title: String?, val start: LocalDateTime?, val end: LocalDateTime?,
    val location: String?, val event: CalendarEvent? = null,
) : Action {
    override val tool = "update_calendar_event"
    override val tier = Tier.CONFIRM
    override val description = event?.let {
        "Change ${it.title} in your calendar to: " +
            describeEvent(title ?: it.title, start ?: it.start, end ?: it.end, location ?: it.location)
    }.orEmpty()
    override val verb = "change"
    override val summary = ""
    override val texts = listOfNotNull(title, location)
}

/** Kept by the backend, which saves it only after this was confirmed. */
internal data class SaveMemory(val content: String) : Action {
    override val tool = "save_memory"
    override val tier = Tier.CONFIRM
    override val description = "Remember this: $content"
    override val verb = "save"
    override val summary = ""
    override val texts = listOf(content)
}

internal data class SearchMemories(val query: String) : Action {
    override val tool = "search_memories"
    override val tier = Tier.READ_ONLY
    override val description = "Look through what you asked JARVIS to remember"
    override val summary = ""
    override val texts = listOf(query)
    override val needsUnlock = true
}

private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH)
private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

private fun describeEvent(
    title: String, start: LocalDateTime, end: LocalDateTime, location: String?,
): String {
    val lastDay = if (end.toLocalDate() == start.toLocalDate()) "" else "${DAY.format(end)} "
    val place = location?.let { ", at $it" }.orEmpty()
    return "$title, ${DAY.format(start)} ${CLOCK.format(start)} to $lastDay${CLOCK.format(end)}$place"
}
