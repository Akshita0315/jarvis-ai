package com.jarvis.jarvis_device.policy

import com.jarvis.jarvis_device.learning.Learning
import com.jarvis.jarvis_device.learning.PlanCheck
import com.jarvis.jarvis_device.learning.Replay
import com.jarvis.jarvis_device.learning.Replayed
import java.time.LocalDate
import java.time.LocalDateTime

internal class FakeStore : SafetyStore {
    override var stopped = false
    override var dryRun = false
    override var allowedApps = setOf("com.whatsapp")
    override var limitHistory = ""
    override var usesAppsFreely = false
    override var keepsTalking = true
    override var knowsVoice = false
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
    var onOpenApp: (App) -> Unit = {}
    override fun openApp(app: App) {
        record("open ${app.packageName}")
        onOpenApp(app)
    }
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
    override fun allContacts() = contacts
    override fun contactWith(number: String) =
        contacts.find { People.plainNumber(it.number)?.takeLast(10) == number.takeLast(10) }
    override fun isEmergencyNumber(number: String) = number == "118"
    override fun call(number: String) = record("call $number")
    override fun openDialler(number: String) = record("dialler $number")
    override fun sendSms(person: Person, message: String) = record("sms ${person.number} $message")
    var onOpenChat: (String, String?) -> Unit = { _, _ -> }
    override fun openChat(app: App, number: String, message: String?) {
        record("chat ${app.packageName} $number $message")
        onOpenChat(number, message)
    }
    override fun events(from: LocalDate, to: LocalDate) = events
    override fun addEvent(
        title: String, start: LocalDateTime, end: LocalDateTime, location: String?,
    ) = record("add $title $start $end $location")
    override fun changeEvent(
        event: CalendarEvent, title: String, start: LocalDateTime, end: LocalDateTime,
        location: String?,
    ) = record("change ${event.id} $title $start $end $location")

    var pictures = mapOf(
        SharedKind.LATEST_PHOTO to SharedFile(7, LocalDateTime.of(2026, 12, 21, 18, 5)),
    )
    override fun newest(kind: SharedKind) = pictures[kind]
    var pictureNames = listOf<String>()
    override fun picturesNamed(words: List<String>) =
        pictureNames.filter { file -> words.all { file.contains(it, ignoreCase = true) } }
    override fun share(file: SharedFile) = record("share ${file.id}")
}

internal class FakeNotifications : NotificationAccess {
    val calls = mutableListOf<String>()
    var all = listOf<PhoneNotification>()
    var players = listOf<Player>()

    /** Keys whose text was looked at. */
    val reads = mutableListOf<String>()

    override fun posted() = all.map { PostedNotification(it.key, it.app) }
    override fun read(key: String): PhoneNotification? {
        reads += key
        return all.find { it.key == key }
    }

    override fun open(notification: PhoneNotification) {
        calls += "open ${notification.key}"
    }
    override fun reply(notification: PhoneNotification, message: String) {
        calls += "reply ${notification.key} $message"
    }
    override fun dismiss(notification: PhoneNotification) {
        calls += "dismiss ${notification.key}"
    }
    override fun players() = players
}

/** A screen in WhatsApp, until a test changes it. */
internal class FakeScreen : ScreenAccess {
    val calls = mutableListOf<String>()
    var app: App? = App("WhatsApp", "com.whatsapp")
    var elements = listOf<ScreenElement>()
    var secure: Boolean? = false
    var answers = true
    var works = true
    var reads = 0

    private fun record(call: String): Boolean {
        if (works) calls += call
        return works
    }

    override var canRead = true
    override fun requireReading() {
        if (!canRead) throw ToolError("needs_permission", "Turn on screen control.")
    }
    var tree: () -> ScreenTree? = { null }
    var onTap: (ScreenElement) -> Unit = {}
    override fun tree() = tree.invoke()

    override fun currentApp() = app
    override fun read(): Screen {
        reads++
        return Screen(app!!, 0, elements)
    }

    override fun isSecure(window: Int, done: (Boolean?) -> Unit) {
        if (answers) done(secure)
    }

    /** [ScreenElement.handle] says which element it is, as Android's node does. */
    override fun refresh(element: ScreenElement) = elements.find { it.handle == element.handle }
    override fun tap(element: ScreenElement) =
        record("tap ${element.label}").also { if (it) onTap(element) }
    override fun type(element: ScreenElement, text: String) = record("type ${element.label}: $text")
    override fun search(element: ScreenElement) = record("search ${element.label}")

    /** False for an app that accepts scrolling but does not move, as Instagram did. */
    var moves = true
    var place = 0
    override fun scroll(direction: Direction, done: (Boolean) -> Unit) {
        val worked = record("scroll ${direction.name}")
        if (worked && moves) place++
        done(worked)
    }
    override fun layout(): Any? = place.takeIf { canRead }
    override fun takeScreenshot() = record("screenshot")
    var onPress: () -> Unit = {}
    override fun press(key: GlobalKey) = record("press ${key.name}").also { if (it) onPress() }
}

/** A phone, its engine, and shortcuts to talk to it. */
internal class Bench(
    val store: FakeStore = FakeStore(),
    val log: FakeLog = FakeLog(),
) : Confirmer {
    val phone = FakePhone()
    val screen = FakeScreen()
    val notifications = FakeNotifications()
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

    private val waiting = mutableListOf<Pair<Long, () -> Unit>>()

    /** Lets time pass until nothing is waiting. [meanwhile] runs before each step. */
    fun runLater(meanwhile: () -> Unit = {}) {
        while (waiting.isNotEmpty()) {
            val next = waiting.minBy { it.first }
            waiting -= next
            time = maxOf(time, next.first)
            meanwhile()
            next.second()
        }
    }

    /** Lets [milliseconds] pass. */
    fun pass(milliseconds: Long) {
        val end = time + milliseconds
        while (true) {
            val next = waiting.filter { it.first <= end }.minByOrNull { it.first } ?: break
            waiting -= next
            time = maxOf(time, next.first)
            next.second()
        }
        time = end
    }

    private var savedMemories: String? = null
    val memories = Memories({ savedMemories }, { savedMemories = it })

    var savedLearning: String? = null
    var appVersion = "1"
    val summaries = mutableListOf<String>()
    val learning = newLearning()

    /** What learning is after a restart. */
    fun newLearning() = Learning(
        { savedLearning }, { savedLearning = it }, { time }, { time }, gate()::allowed, { appVersion },
        PlanCheck(gate())::problem, { summaries += it },
    )

    val engine = PolicyEngine(
        store, log, gate(),
        Resolver(gate(), phone, phone, notificationControl()::newestFrom, { locked }, { learning.contactFor(it) }), this,
        ActionRunner(
            gate(),
            phone, screenControl(), notificationControl(),
            ChatControl(gate(), phone, screen, { store.stopped }, ::later), memories,
        ) { NOW },
        { locked }, { time }, { time }, { mediaPlaying },
        { onStopped() }, learning,
    )

    private val replay = Replay(learning, engine::submit, ::later)

    /** Repeats what was learned for the command. Null while the user is being asked. */
    fun replay(session: String): Replayed? {
        var result: Replayed? = null
        replay.run(engine.session(session)!!) { result = it }
        runLater()
        return result.also { lastReplay = { result } }
    }

    /** The outcome of [replay], once a question was answered. */
    var lastReplay: () -> Replayed? = { null }

    private fun screenControl() = ScreenControl(
        gate(), screen, { store.stopped }, { locked }, phone::openApp, ::later,
    )
    private fun notificationControl() = NotificationControl(gate(), notifications)
    private fun later(delay: Long, step: () -> Unit) {
        waiting += time + delay to step
    }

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
