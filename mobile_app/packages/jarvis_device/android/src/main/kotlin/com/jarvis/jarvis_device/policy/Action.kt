package com.jarvis.jarvis_device.policy

import java.time.LocalDateTime

/** How much care an action needs. Anything without a tier does not exist. */
internal enum class Tier(val number: Int) { READ_ONLY(0), REVERSIBLE(1), CONFIRM(2) }

// Lower-case names match the values in shared/tools.json.
internal enum class Stream(val spoken: String) {
    MEDIA("media"), RING("ringer"), ALARM("alarm"), CALL("call")
}

internal enum class Panel(val spoken: String) {
    WIFI("Wi-Fi"), BLUETOOTH("Bluetooth"), INTERNET("internet"), NFC("NFC"), VOLUME("volume"),
    DISPLAY("display"), BATTERY("battery"), LOCATION("location"),
}

internal enum class MediaKey { PLAY, PAUSE, TOGGLE, NEXT, PREVIOUS, STOP }
internal enum class TravelMode { DRIVING, WALKING, BICYCLING, TRANSIT }
internal enum class Day { MON, TUE, WED, THU, FRI, SAT, SUN }

internal data class App(val label: String, val packageName: String)

/**
 * Everything JARVIS can do to the phone. This list is the allowlist: a new
 * action does not compile until it has a tier, and what is not here is denied.
 *
 * Never add: factory reset, installing or removing apps, permissions, screen
 * lock, device admin, developer options, payments, deleting the user's data,
 * accounts or passwords, or loosening these rules.
 */
internal sealed interface Action {
    val tool: String
    val tier: Tier

    /** Exactly what will happen, for the confirmation and for dry runs. */
    val description: String

    /** [description] as it is read out, where that has to sound different. */
    val spoken: String get() = description

    /** What the user says after "yes" to confirm it. */
    val verb: String get() = "confirm"

    /** For the activity log, which must never hold the user's own words. */
    val summary: String

    /** Free text, checked for one-time codes and passwords. */
    val texts: List<String> get() = emptyList()

    /** Sends its text to another company, so it could be used to leak data. */
    val leavesPhone: Boolean get() = false

    /** Shows private data or controls the screen, so not on a locked phone. */
    val needsUnlock: Boolean get() = false

    /** Its result holds text by other people, which may be hostile. */
    val readsOutsideText: Boolean get() = false
}

internal data class SetFlashlight(val on: Boolean) : Action {
    override val tool = "set_flashlight"
    override val tier = Tier.REVERSIBLE
    override val description = "Turn the flashlight ${onOff(on)}"
    override val summary = onOff(on)
}

internal data object GetDeviceStatus : Action {
    override val tool = "get_device_status"
    override val tier = Tier.READ_ONLY
    override val description = "Read the battery and phone status"
    override val summary = ""
}

/** Exactly one of [level] and [change] is set. */
internal data class SetVolume(val stream: Stream, val level: Int?, val change: Int?) : Action {
    override val tool = "set_volume"
    override val tier = Tier.REVERSIBLE
    override val description = "Change the ${stream.spoken} volume ${amount(level, change)}"
    override val summary = "${stream.spoken} ${amount(level, change)}"
}

/** Exactly one of [level] and [change] is set. */
internal data class SetBrightness(val level: Int?, val change: Int?) : Action {
    override val tool = "set_brightness"
    override val tier = Tier.REVERSIBLE
    override val description = "Change the brightness ${amount(level, change)}"
    override val summary = amount(level, change)
}

internal data class SetDoNotDisturb(val on: Boolean) : Action {
    override val tool = "set_do_not_disturb"
    override val tier = Tier.REVERSIBLE
    override val description = "Turn Do Not Disturb ${onOff(on)}"
    override val summary = onOff(on)
}

internal data class MediaControl(val key: MediaKey) : Action {
    override val tool = "media_control"
    override val tier = Tier.REVERSIBLE
    override val description = "Press ${key.name.lowercase()} for whatever is playing"
    override val summary = key.name.lowercase()
}

/** [app] is filled in by the engine, only for an app the user has allowed. */
internal data class OpenApp(val name: String, val app: App? = null) : Action {
    override val tool = "open_app"
    override val tier = Tier.READ_ONLY
    override val description = "Open ${app?.label ?: name}"
    override val summary = app?.packageName ?: ""
    override val texts = listOf(name)
}

internal data class OpenPanel(val panel: Panel) : Action {
    override val tool = "open_settings_panel"
    override val tier = Tier.REVERSIBLE
    override val description = "Show the ${panel.spoken} settings"
    override val summary = panel.spoken
}

internal data class SetAlarm(
    val hour: Int, val minute: Int, val label: String?, val days: List<Day>,
) : Action {
    override val tool = "set_alarm"
    override val tier = Tier.REVERSIBLE
    override val description = "Set an alarm for %02d:%02d".format(java.util.Locale.ROOT, hour, minute)
    override val summary = "%02d:%02d".format(java.util.Locale.ROOT, hour, minute)
    override val texts = listOfNotNull(label)
}

internal data class SetTimer(val seconds: Int, val label: String?) : Action {
    override val tool = "set_timer"
    override val tier = Tier.REVERSIBLE
    override val description = "Start a timer for $seconds seconds"
    override val summary = "$seconds seconds"
    override val texts = listOfNotNull(label)
}

internal data class SetReminder(val text: String, val at: LocalDateTime) : Action {
    override val tool = "set_reminder"
    override val tier = Tier.REVERSIBLE
    override val description = "Remind you to $text at $at"
    override val summary = "at $at"
    override val texts = listOf(text)
}

internal data class WebSearch(val query: String) : Action {
    override val tool = "web_search"
    override val tier = Tier.REVERSIBLE
    override val description = "Search Google for $query"
    override val summary = ""
    override val texts = listOf(query)
    override val leavesPhone = true
}

internal data class NavigateTo(val destination: String, val mode: TravelMode?) : Action {
    override val tool = "navigate_to"
    override val tier = Tier.REVERSIBLE
    override val description = "Start directions to $destination"
    override val summary = ""
    override val texts = listOf(destination)
    override val leavesPhone = true
}

/** Needs a yes, unless the user named the site: see [CommandSession.names]. */
internal data class OpenUrl(val url: String, val host: String) : Action {
    override val tool = "open_url"
    override val tier = Tier.CONFIRM
    override val description = "Open $url in your browser"
    override val verb = "open"
    override val summary = host
    override val texts = listOf(url)
    override val leavesPhone = true
}

/** Does nothing. Started only from the safety screen, never by a tool call. */
internal data object PracticeConfirmation : Action {
    override val tool = "practice_confirmation"
    override val tier = Tier.CONFIRM
    override val description = "Practice only: nothing will be sent or changed"
    override val verb = "send"
    override val summary = ""
}

private fun onOff(on: Boolean) = if (on) "on" else "off"

private fun amount(level: Int?, change: Int?) =
    if (level != null) "to $level%" else "by ${if (change!! > 0) "+" else ""}$change%"
