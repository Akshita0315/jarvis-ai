package com.jarvis.jarvis_device.policy

import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Carries out actions. Only [PolicyEngine] may call it. */
internal class ActionRunner(
    private val apps: AppGate,
    private val phone: PhoneControls,
    private val screen: ScreenControl,
    private val notifications: NotificationControl,
    private val chats: ChatControl,
    private val memories: Memories,
    private val now: () -> LocalDateTime = LocalDateTime::now,
) {
    /** Reports what happened, under the names the app uses to word its reply. */
    fun run(
        action: Action, session: CommandSession, done: (Result<Map<String, Any?>>) -> Unit,
    ) = when (action) {
        is ScreenAction -> screen.run(action, session, done)
        is ChatAction -> chats.run(action, done)
        else -> done(runCatching { runNow(action, session) })
    }

    val isScrolling get() = screen.isScrolling

    /** Whether it was scrolling. */
    fun stopScrolling() = screen.stopScrolling()

    private fun runNow(action: Action, session: CommandSession): Map<String, Any?> = when (action) {
        is SetFlashlight -> {
            phone.setFlashlight(action.on)
            mapOf("on" to action.on)
        }
        GetDeviceStatus -> phone.status()
        is SetVolume -> {
            val level = target(action.level, action.change) { phone.getVolume(action.stream) }
            mapOf(
                "stream" to action.stream.name.lowercase(),
                "level" to phone.setVolume(action.stream, level),
            )
        }
        is SetBrightness -> {
            val level = target(action.level, action.change, phone::getBrightness)
            mapOf("level" to phone.setBrightness(level))
        }
        is SetDoNotDisturb -> {
            phone.setDoNotDisturb(action.on)
            mapOf("on" to action.on)
        }
        is MediaControl -> {
            // "Stop it" and "pause" mean the scrolling as well.
            if (action.key == MediaKey.STOP || action.key == MediaKey.PAUSE) screen.stopScrolling()
            phone.press(action.key)
            mapOf("action" to action.key.name.lowercase())
        }
        is OpenApp -> {
            val app = checkNotNull(action.app) { "The engine did not check this app" }
            phone.openApp(app)
            session.opening = app
            session.workingIn = app
            mapOf("opened" to app.label)
        }
        is OpenPanel -> {
            phone.openPanel(action.panel)
            mapOf("panel" to action.panel.name.lowercase())
        }
        is SetAlarm -> {
            phone.setAlarm(action.hour, action.minute, action.label, action.days)
            mapOf(
                "hour" to action.hour, "minute" to action.minute,
                "days" to action.days.map { it.name.lowercase() },
            )
        }
        is SetTimer -> {
            phone.setTimer(action.seconds, action.label)
            mapOf("seconds" to action.seconds)
        }
        is SetReminder -> {
            if (!action.at.isAfter(now())) {
                throw ToolError("in_the_past", "That time has already passed.")
            }
            phone.remind(action.text, action.at)
            mapOf("text" to action.text, "at" to action.at.toString())
        }
        is WebSearch -> {
            phone.openInBrowser("https://www.google.com/search?q=${encode(action.query)}")
            mapOf("query" to action.query)
        }
        is NavigateTo -> {
            val mode = action.mode?.let { "&travelmode=${it.name.lowercase()}" } ?: ""
            phone.openInMaps(
                "https://www.google.com/maps/dir/?api=1" +
                    "&destination=${encode(action.destination)}$mode&dir_action=navigate",
            )
            mapOf("destination" to action.destination)
        }
        is OpenUrl -> {
            phone.openInBrowser(action.url)
            mapOf("url" to action.url)
        }
        PracticeConfirmation -> emptyMap()
        GetTime -> mapOf(
            "time" to now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")),
            "weekday" to now().dayOfWeek.name.lowercase(),
            "time_zone" to ZoneId.systemDefault().id,
        )
        is FindContact -> {
            val exact = People.bestMatches(action.name, phone.contactsLike(action.name))
            val found = exact.ifEmpty { People.soundingLike(action.name, phone.allContacts()) }
            mapOf(
                "contacts" to found.take(20).map {
                    mapOf("contact_id" to session.remember(it), "name" to it.name, "label" to it.label)
                },
                "only_similar" to (exact.isEmpty() && found.isNotEmpty()),
            )
        }
        is SearchPhone -> {
            val words = action.query.split(Regex("[\\s,.?!]+")).filter {
                it.isNotEmpty() && it.lowercase() !in UNSAID
            }
            if (words.isEmpty()) throw ToolError("no_name", "Tell me what name to look for.")
            val name = words.joinToString(" ")
            mapOf(
                "query" to name,
                "apps" to apps.named(words).take(MOST_FOUND),
                "contacts" to contactsNamed(name),
                "pictures" to phone.picturesNamed(words).map(Sensitive::redact),
            )
        }
        is PlaceCall -> {
            val person = checkNotNull(action.person)
            if (action.isEmergency) phone.openDialler(person.number) else phone.call(person.number)
            mapOf("to" to person.shown, "only_opened_dialler" to action.isEmergency)
        }
        is SendSms -> {
            val person = checkNotNull(action.person)
            phone.sendSms(person, action.message)
            mapOf("to" to person.shown)
        }
        is ListCalendarEvents -> {
            val events = phone.events(action.from, action.to)
            mapOf(
                "events" to events.take(MOST_EVENTS).map {
                    mapOf(
                        "event_id" to session.remember(it), "title" to Sensitive.redact(it.title),
                        "start" to it.start.toString(), "end" to it.end.toString(),
                        "all_day" to it.isAllDay,
                        "location" to it.location?.let(Sensitive::redact),
                    )
                },
                "more" to (events.size > MOST_EVENTS),
            )
        }
        is CreateCalendarEvent -> {
            phone.addEvent(action.title, action.start, action.end, action.location)
            mapOf("title" to action.title, "start" to action.start.toString())
        }
        is UpdateCalendarEvent -> {
            val event = checkNotNull(action.event)
            phone.changeEvent(
                event, action.title ?: event.title, checkNotNull(action.start),
                checkNotNull(action.end), action.location ?: event.location,
            )
            mapOf("title" to (action.title ?: event.title), "start" to action.start.toString())
        }
        is NotificationAction -> notifications.run(action, session)
        is ShareFile -> {
            phone.share(checkNotNull(action.file))
            mapOf("which" to action.which.name.lowercase())
        }
        is SaveMemory -> {
            memories.add(action.content)
            mapOf("saved" to true)
        }
        is SearchMemories -> mapOf("memories" to memories.search(action.query))
        // The app looks it up, once it gets this answer.
        is GetWeather -> emptyMap()
        is ScreenAction, is ChatAction -> error("Handled in run")
    }

    /** Null when the user did not allow contacts: the rest can still be searched. */
    private fun contactsNamed(name: String) = try {
        People.bestMatches(name, phone.contactsLike(name)).map { it.name }.distinct().take(MOST_FOUND)
    } catch (_: ToolError) {
        null
    }

    private fun target(level: Int?, change: Int?, current: () -> Int) =
        level ?: (current() + change!!).coerceIn(0, 100)

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    private companion object {
        const val MOST_EVENTS = 50
        const val MOST_FOUND = 10

        /** Words around a name, which are not in it. */
        val UNSAID = setOf(
            "a", "an", "the", "my", "file", "files", "photo", "photos", "picture", "pictures", "app", "contact", "called", "named", "any", "some",
        )
    }
}
