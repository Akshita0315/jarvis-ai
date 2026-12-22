package com.jarvis.jarvis_device.policy

import java.time.LocalDate
import java.time.LocalDateTime

internal class FakeStore : SafetyStore {
    override var stopped = false
    override var dryRun = false
    override var allowedApps = setOf("com.whatsapp")
    override var limitHistory = ""
}

internal class FakeLog : ActivityLog {
    val entries = mutableListOf<LogEntry>()
    var broken = false

    override fun add(entry: LogEntry): Long {
        if (broken) error("disk full")
        entries += entry
        return entries.size - 1L
    }

    override fun finish(id: Long, outcome: Outcome, code: String?) {
        entries[id.toInt()] = entries[id.toInt()].copy(outcome = outcome, code = code)
    }

    override fun markInterrupted() = entries.replaceAll {
        if (it.outcome == Outcome.STARTED) it.copy(outcome = Outcome.UNKNOWN) else it
    }
}

/** Records what would have happened on a phone. */
internal class FakePhone : PhoneControls {
    val calls = mutableListOf<String>()
    var volume = 50
    var screenLevel = 50
    var failure: Exception? = null

    private fun record(call: String) {
        failure?.let { throw it }
        calls += call
    }

    override fun setFlashlight(on: Boolean) = record("torch $on")
    override fun status() = mapOf("battery_percent" to 64)
    override fun getVolume(stream: Stream) = volume
    override fun setVolume(stream: Stream, percent: Int): Int {
        record("volume ${stream.name} $percent")
        volume = percent
        return percent
    }

    override fun getBrightness() = screenLevel
    override fun setBrightness(percent: Int): Int {
        record("brightness $percent")
        screenLevel = percent
        return percent
    }

    override fun setDoNotDisturb(on: Boolean) = record("dnd $on")
    override fun press(key: MediaKey) = record("press ${key.name}")
    override fun openApp(app: App) = record("open ${app.packageName}")
    override fun openPanel(panel: Panel) = record("panel ${panel.name}")
    override fun openInBrowser(url: String) = record("browser $url")
    override fun openInMaps(url: String) = record("maps $url")
    override fun setAlarm(hour: Int, minute: Int, label: String?, days: List<Day>) =
        record("alarm $hour:$minute $days")
    override fun setTimer(seconds: Int, label: String?) = record("timer $seconds")
    override fun remind(text: String, at: LocalDateTime) = record("remind $text $at")

    var contacts = listOf(
        Person("Mom", "+91 98765 43210", "Mobile", contact = 1),
        Person("Mom", "011-2345678", "Home", contact = 1),
        Person("Asha Rao", "9811111111", "Mobile", contact = 2),
        Person("Asha Jain", "9822222222", "Mobile", contact = 3),
        Person("Recharge", "*121#", "Mobile", contact = 4),
    )
    var events = listOf<CalendarEvent>()

    override fun contactsLike(name: String) = contacts
    override fun contactWith(number: String) =
        contacts.find { People.plainNumber(it.number)?.takeLast(10) == number.takeLast(10) }
    override fun isEmergencyNumber(number: String) = number == "118"
    override fun call(number: String) = record("call $number")
    override fun openDialler(number: String) = record("dialler $number")
    override fun sendSms(person: Person, message: String) = record("sms ${person.number} $message")
    override fun openChat(app: App, number: String, message: String) =
        record("chat ${app.packageName} $number $message")
    override fun events(from: LocalDate, to: LocalDate) = events
    override fun addEvent(
        title: String, start: LocalDateTime, end: LocalDateTime, location: String?,
    ) = record("add $title $start $end $location")
    override fun changeEvent(
        event: CalendarEvent, title: String, start: LocalDateTime, end: LocalDateTime,
        location: String?,
    ) = record("change ${event.id} $title $start $end $location")
}

/** A phone, its engine, and shortcuts to talk to it. */
internal class Bench(
    val store: FakeStore = FakeStore(),
    val log: FakeLog = FakeLog(),
) : Confirmer {
    val phone = FakePhone()
    val asked = mutableListOf<Confirmation>()
    val replies = mutableListOf<Reply>()
    var dismissed = 0
    var locked = false
    var mediaPlaying = false
    var onAsk: (Confirmation) -> Unit = {}
    var onDismiss = {}
    var onStopped = {}
    var time = 1_000_000_000L
    var installed = listOf(
        App("WhatsApp", "com.whatsapp"), App("WhatsApp Business", "com.whatsapp.w4b"),
        App("Google Pay", "com.google.android.apps.nbu.paisa.user"),
        App("Settings", "com.android.settings"), App("City Bank", "com.example.city"),
        App("ShopEasy", "com.example.shop"), App("Camera", "com.example.camera"),
    )

    val engine = PolicyEngine(
        store, log, Resolver(gate(), phone) { locked },
        this, ActionRunner(phone) { NOW }, { locked }, { time }, { time }, { mediaPlaying },
        { onStopped() },
    )

    private fun gate() =
        AppGate(store, { installed }, { setOf("com.whatsapp", "com.example.shop") })

    override fun ask(confirmation: Confirmation) {
        asked += confirmation
        onAsk(confirmation)
    }

    override fun dismiss() {
        dismissed++
        onDismiss()
    }

    /** Runs one tool as part of a command the user spoke or typed. */
    fun command(
        tool: String, arguments: String = "{}", words: String = "", origin: Origin = Origin.VOICE,
        afterReading: Boolean = false, mediaWasPlaying: Boolean = false,
    ): Reply? {
        val id = engine.beginCommand(origin, words, mediaWasPlaying) ?: error("stopped")
        if (afterReading) sessionOf(id).hasReadOutsideText = true
        return submit(id, tool, arguments)
    }

    /** The reply, or null while the user is being asked. */
    fun submit(session: String, tool: String, arguments: String = "{}"): Reply? {
        val before = replies.size
        engine.submit(session, tool, arguments) { replies += it }
        return replies.getOrNull(before)
    }

    /** Starts an action that needs a yes and shows its question. */
    fun question(url: String = "https://example.com/a"): Confirmation {
        check(command("open_url", """{"url":"$url"}""") == null) { replies.last().code.orEmpty() }
        return asked.last().also { engine.shown(it.id) }
    }

    /** Says yes to the question that is open. */
    fun yes() = asked.last().id.let {
        engine.shown(it)
        engine.answer(it, true)
    }

    @Suppress("UNCHECKED_CAST")
    private fun sessionOf(id: String): CommandSession {
        val field = PolicyEngine::class.java.getDeclaredField("sessions").apply { isAccessible = true }
        return (field.get(engine) as Map<String, CommandSession>).getValue(id)
    }

    companion object {
        val NOW: LocalDateTime = LocalDateTime.of(2026, 12, 22, 10, 0)
    }
}
