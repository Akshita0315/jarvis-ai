package com.jarvis.jarvis_device.policy

import java.time.LocalDate
import java.time.LocalDateTime

/** Settings that must survive a restart. Writes are saved before returning. */
internal interface SafetyStore {
    var stopped: Boolean
    var dryRun: Boolean
    var allowedApps: Set<String>

    /** Whether ordinary taps and searches in those apps need no yes. */
    var usesAppsFreely: Boolean

    /** Whether JARVIS listens on after a reply, without its name being said again. */
    var keepsTalking: Boolean

    /** Whether JARVIS learned the user's voice, and obeys nobody else. */
    var knowsVoice: Boolean

    /** [ConfirmedActionLimit]'s history, in its own format. */
    var limitHistory: String
}

internal enum class Outcome { STARTED, DONE, DRY_RUN, REFUSED, FAILED, UNKNOWN }

internal data class LogEntry(
    val time: Long,
    val tool: String,
    val summary: String,
    val tier: Int?,
    val origin: Origin?,
    val confirmed: Boolean,
    val outcome: Outcome,
    val code: String? = null,
)

/** The activity log. It stays on the phone. */
internal interface ActivityLog {
    /** Throws if it cannot be saved, in which case the action must not run. */
    fun add(entry: LogEntry): Long
    fun finish(id: Long, outcome: Outcome, code: String?)

    /** Marks actions that were cut off by a crash. They are never retried. */
    fun markInterrupted()
}

/** Asks the user, outside Flutter's reach. */
internal interface Confirmer {
    fun ask(confirmation: Confirmation)

    /** The question is over: answered, expired or cancelled. */
    fun dismiss()
}

/** What [Resolver] may use: it looks things up and can change nothing. */
internal interface ContactLookup {
    /** Contacts that could be [name]. [People] chooses between them. */
    fun contactsLike(name: String): List<Person>

    /** Everyone with a number, for a name that was heard wrongly. */
    fun allContacts(): List<Person>
    fun contactWith(number: String): Person?
    fun isEmergencyNumber(number: String): Boolean
}

internal interface ContactAccess : ContactLookup {
    fun call(number: String)
    fun openDialler(number: String)
    fun sendSms(person: Person, message: String)

    /** Opens the WhatsApp chat of [number], with [message] in its text box. */
    fun openChat(app: App, number: String, message: String?)
}

internal interface CalendarAccess {
    fun events(from: LocalDate, to: LocalDate): List<CalendarEvent>
    fun addEvent(title: String, start: LocalDateTime, end: LocalDateTime, location: String?)
    fun changeEvent(
        event: CalendarEvent, title: String, start: LocalDateTime, end: LocalDateTime,
        location: String?,
    )
}

/** Finds pictures for [Resolver], which cannot open or share them. */
internal interface FileLookup {
    fun newest(kind: SharedKind): SharedFile?

    /**
     * Names of pictures that hold every one of [words], the newest first. Other
     * files would need access to all of them, which is ruled out.
     */
    fun picturesNamed(words: List<String>): List<String>
}

internal interface FileAccess : FileLookup {
    fun share(file: SharedFile)
}

/** Direct control of the phone. Only [ActionRunner] may use it. */
internal interface PhoneControls : ContactAccess, CalendarAccess, FileAccess {
    fun setFlashlight(on: Boolean)
    fun status(): Map<String, Any?>
    fun getVolume(stream: Stream): Int
    fun setVolume(stream: Stream, percent: Int): Int
    fun getBrightness(): Int
    fun setBrightness(percent: Int): Int
    fun setDoNotDisturb(on: Boolean)
    fun press(key: MediaKey)
    fun openApp(app: App)
    fun openPanel(panel: Panel)
    fun openInBrowser(url: String)
    fun openInMaps(url: String)
    fun setAlarm(hour: Int, minute: Int, label: String?, days: List<Day>)
    fun setTimer(seconds: Int, label: String?)
    fun remind(text: String, at: LocalDateTime)
}
