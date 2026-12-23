package com.jarvis.jarvis_device.policy

import java.net.URI
import java.net.URISyntaxException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Something the user can be told about. [message] is written to be spoken. */
internal class ToolError(val code: String, override val message: String) : Exception(message)

/** Turns a proposed tool call into an [Action], or refuses it. */
internal object Tools {
    private val parsers = mapOf<String, (Arguments) -> Action>(
        "set_flashlight" to { SetFlashlight(it.boolean("on")) },
        "get_device_status" to { GetDeviceStatus },
        "set_volume" to {
            val (level, change) = it.levelOrChange()
            SetVolume(it.choice<Stream>("stream"), level, change)
        },
        "set_brightness" to {
            val (level, change) = it.levelOrChange()
            SetBrightness(level, change)
        },
        "set_do_not_disturb" to { SetDoNotDisturb(it.boolean("on")) },
        "media_control" to { MediaControl(it.choice("action")) },
        "open_app" to { OpenApp(it.text("name", 100)) },
        "open_settings_panel" to { OpenPanel(it.choice("panel")) },
        "set_alarm" to {
            SetAlarm(
                it.int("hour", 0..23), it.int("minute", 0..59),
                it.optional("label") { key -> it.text(key, 100) },
                it.optional("days") { key -> it.days(key) }.orEmpty(),
            )
        },
        "set_timer" to {
            SetTimer(
                it.int("seconds", 1..86_400), it.optional("label") { key -> it.text(key, 100) },
            )
        },
        "set_reminder" to { SetReminder(it.text("text", 500), it.time("at")) },
        "web_search" to { WebSearch(it.text("query", 500)) },
        "navigate_to" to {
            NavigateTo(
                it.text("destination", 300),
                it.optional("mode") { key -> it.choice<TravelMode>(key) },
            )
        },
        "open_url" to { it.url("url") },
        "get_time" to { GetTime },
        "get_weather" to { GetWeather(it.text("place", 100)) },
        "search_phone" to { SearchPhone(it.text("query", 100)) },
        "find_contact" to { FindContact(it.text("name", 100)) },
        "place_call" to { PlaceCall(it.text("to", 100)) },
        "send_sms" to { SendSms(it.text("to", 100), it.text("message", 1000)) },
        "send_chat_message" to { SendChatMessage(it.text("to", 100), it.text("message", 1000)) },
        "list_calendar_events" to {
            val from = it.date("start")
            val to = it.date("end")
            if (to < from || to > from.plusDays(62)) throw invalid("not a usable range of days")
            ListCalendarEvents(from, to)
        },
        "create_calendar_event" to {
            CreateCalendarEvent(
                it.text("title", 200), it.time("start"), it.time("end"),
                it.optional("location") { key -> it.text(key, 200) },
            )
        },
        "update_calendar_event" to {
            UpdateCalendarEvent(
                it.text("event_id", 20),
                it.optional("title") { key -> it.text(key, 200) },
                it.optional("start") { key -> it.time(key) },
                it.optional("end") { key -> it.time(key) },
                it.optional("location") { key -> it.text(key, 200) },
            )
        },
        "read_chat" to { ReadChat(it.text("from", 100)) },
        "save_memory" to { SaveMemory(it.text("content", 1000)) },
        "search_memories" to {
            SearchMemories(it.optional("query") { key -> it.text(key, 200) })
        },
        "read_screen" to { ReadScreen },
        "tap_element" to { TapElement(it.text("element_id", 20)) },
        "type_text" to {
            TypeText(
                it.text("element_id", 20), it.text("text", 1000),
                it.optional("search") { key -> it.boolean(key) } ?: false,
            )
        },
        "scroll" to { Scroll(it.choice("direction")) },
        "keep_scrolling" to { keepScrolling(it) },
        "stop_scrolling" to { StopScrolling },
        "open_feed" to {
            val feed: Feed = it.choice("feed")
            val name = it.optional("app") { key -> it.text(key, 100) } ?: feed.usualApp
            val goesOn = it.optional("keep_scrolling") { key -> it.boolean(key) } ?: false
            val scrolling = keepScrolling(it)
            OpenFeed(feed, name, scrolling.takeIf { goesOn })
        },
        "wait_for_element" to { WaitForElement(it.text("text", 200), it.int("seconds", 1..10)) },
        "take_screenshot" to { TakeScreenshot },
        "global_action" to { GlobalAction(it.choice("action")) },
        "list_notifications" to {
            ListNotifications(
                it.optional("app") { key -> it.text(key, 100) },
                it.optional("from") { key -> it.text(key, 100) },
            )
        },
        "open_notification" to { OpenNotification(it.text("notification_id", 20)) },
        "reply_to_notification" to {
            val id = it.optional("notification_id") { key -> it.text(key, 20) }
            val from = it.optional("from") { key -> it.text(key, 100) }
            if ((id == null) == (from == null)) throw invalid("give either notification_id or from")
            ReplyToNotification(id, from, it.text("message", 1000))
        },
        "dismiss_notifications" to { DismissNotifications(it.texts("notification_ids", 50, 20)) },
        "get_now_playing" to { GetNowPlaying },
        "share_file" to { ShareFile(it.choice("which")) },
    )

    val names: Set<String> get() = parsers.keys

    /** Tools in the confirm tier. A test compares this with each [Action]. */
    val needYes = setOf(
        "open_url", "place_call", "send_sms", "send_chat_message", "create_calendar_event",
        "update_calendar_event", "save_memory", "tap_element", "type_text",
        "reply_to_notification", "dismiss_notifications", "share_file",
    )

    fun parse(tool: String, argumentsJson: String): Action {
        val parser = parsers[tool] ?: throw ToolError("not_allowed", "I am not able to do that.")
        val arguments = try {
            Arguments(JSONObject(argumentsJson))
        } catch (_: JSONException) {
            throw invalid("not a JSON object")
        }
        return parser(arguments).also { arguments.rejectUnused() }
    }
}

private fun keepScrolling(from: Arguments) = KeepScrolling(
    (from.optional("direction") { from.choice<Direction>(it) } ?: Direction.DOWN).also {
        if (it != Direction.UP && it != Direction.DOWN) throw invalid("only up or down")
    },
    from.optional("seconds") { from.int(it, 2..60) } ?: KeepScrolling.EVERY,
)

private fun invalid(problem: String) =
    ToolError("invalid_arguments", "I could not understand that request ($problem).")

/** Strict reader: wrong types, unknown names and odd characters are refused. */
private class Arguments(private val json: JSONObject) {
    private val used = mutableSetOf<String>()

    private fun value(key: String): Any {
        used += key
        return json.opt(key)?.takeIf { it != JSONObject.NULL } ?: throw invalid("$key is missing")
    }

    fun <T> optional(key: String, read: (String) -> T): T? = if (json.has(key)) read(key) else null

    fun boolean(key: String) =
        value(key) as? Boolean ?: throw invalid("$key must be true or false")

    fun int(key: String, range: IntRange) =
        (value(key) as? Int)?.takeIf { it in range } ?: throw invalid("$key is out of range")

    fun text(key: String, maxLength: Int) = text(value(key), key, maxLength)

    fun texts(key: String, most: Int, maxLength: Int): List<String> {
        val list = value(key) as? JSONArray ?: throw invalid("$key must be a list")
        if (list.length() !in 1..most) throw invalid("$key has the wrong length")
        return (0 until list.length()).map { text(list.get(it), key, maxLength) }.distinct()
    }

    private fun text(value: Any, key: String, maxLength: Int): String {
        val text = value as? String ?: throw invalid("$key must be text")
        // Hidden and direction-changing characters could make the readback lie.
        if (text.isBlank() || text.length > maxLength || UNSAFE.containsMatchIn(text)) {
            throw invalid("$key is not usable text")
        }
        return text.trim()
    }

    inline fun <reified T : Enum<T>> choice(key: String): T = choice(value(key), key)

    inline fun <reified T : Enum<T>> choice(value: Any, key: String): T =
        enumValues<T>().find { it.name.lowercase() == value } ?: throw invalid("unknown $key")

    fun days(key: String): List<Day> {
        val list = value(key) as? JSONArray ?: throw invalid("$key must be a list")
        return (0 until list.length()).map { choice<Day>(list.get(it), key) }.distinct()
    }

    fun levelOrChange(): Pair<Int?, Int?> {
        val level = optional("level") { int(it, 0..100) }
        val change = optional("change") { int(it, -100..100) }
        if ((level == null) == (change == null)) throw invalid("give either level or change")
        return level to change
    }

    fun time(key: String): LocalDateTime = try {
        LocalDateTime.parse(text(key, 16))
    } catch (_: DateTimeParseException) {
        throw invalid("$key is not a date and time")
    }

    fun date(key: String): LocalDate = try {
        LocalDate.parse(text(key, 10))
    } catch (_: DateTimeParseException) {
        throw invalid("$key is not a date")
    }

    fun url(key: String): OpenUrl {
        val url = text(key, 2000)
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            throw invalid("$key is not a web address")
        }
        // Other schemes can dial, pay or install; names and ports can mislead.
        if (uri.scheme != "https" || uri.host == null || uri.userInfo != null || uri.port != -1) {
            throw ToolError("not_allowed", "I only open secure web addresses that start with https.")
        }
        return OpenUrl(url, uri.host.lowercase())
    }

    fun rejectUnused() {
        for (key in json.keys()) if (key !in used) throw invalid("unexpected $key")
    }

    private companion object {
        val UNSAFE = Regex("[\\p{Cc}\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")
    }
}
