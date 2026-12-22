package com.jarvis.jarvis_device.policy

import java.time.LocalDateTime

/** Settings that must survive a restart. Writes are saved before returning. */
internal interface SafetyStore {
    var stopped: Boolean
    var dryRun: Boolean
    var allowedApps: Set<String>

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

/** Direct control of the phone. Only [ActionRunner] may use it. */
internal interface PhoneControls {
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
