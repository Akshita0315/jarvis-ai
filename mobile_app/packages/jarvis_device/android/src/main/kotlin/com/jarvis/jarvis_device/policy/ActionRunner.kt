package com.jarvis.jarvis_device.policy

import java.net.URLEncoder
import java.time.LocalDateTime

/** Carries out actions. Only [PolicyEngine] may call it. */
internal class ActionRunner(
    private val phone: PhoneControls,
    private val now: () -> LocalDateTime = LocalDateTime::now,
) {
    /** What happened, under the names the app uses to word its reply. */
    fun run(action: Action): Map<String, Any?> = when (action) {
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
            phone.press(action.key)
            mapOf("action" to action.key.name.lowercase())
        }
        is OpenApp -> {
            val app = checkNotNull(action.app) { "The engine did not check this app" }
            phone.openApp(app)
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
    }

    private fun target(level: Int?, change: Int?, current: () -> Int) =
        level ?: (current() + change!!).coerceIn(0, 100)

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")
}
