package com.jarvis.jarvis_device

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import com.jarvis.jarvis_device.policy.App
import com.jarvis.jarvis_device.policy.CalendarAccess
import com.jarvis.jarvis_device.policy.ContactAccess
import com.jarvis.jarvis_device.policy.Day
import com.jarvis.jarvis_device.policy.FileAccess
import com.jarvis.jarvis_device.policy.MediaKey
import com.jarvis.jarvis_device.policy.Panel
import com.jarvis.jarvis_device.policy.PhoneControls
import com.jarvis.jarvis_device.policy.Stream
import java.time.LocalDateTime

/** The real phone. Reached only through the policy engine. */
internal class AndroidPhone(
    private val context: Context,
    private val launcher: Launcher,
    private val brightness: Brightness,
) : PhoneControls,
    ContactAccess by ContactsAndCalls(context, launcher),
    CalendarAccess by PhoneCalendar(context),
    FileAccess by Pictures(context, launcher) {
    private val flashlight = Flashlight(context)
    private val sound = Sound(context)
    private val reminders = Reminders(context)

    override fun status(): Map<String, Any?> {
        val battery = context.getSystemService(BatteryManager::class.java)
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return mapOf(
            // Left out when the phone does not report a level.
            "battery_percent" to percent.takeIf { it in 0..100 },
            "charging" to battery.isCharging,
            "has_flashlight" to flashlight.isAvailable,
            "flashlight_on" to flashlight.isOn,
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "android_version" to Build.VERSION.RELEASE,
        )
    }

    override fun setFlashlight(on: Boolean) = flashlight.set(on)
    override fun getVolume(stream: Stream) = sound.getVolume(stream)
    override fun setVolume(stream: Stream, percent: Int) = sound.setVolume(stream, percent)
    override fun getBrightness() = brightness.get()
    override fun setBrightness(percent: Int) = brightness.set(percent)
    override fun setDoNotDisturb(on: Boolean) = sound.setDoNotDisturb(on)
    override fun press(key: MediaKey) = sound.press(key)
    override fun openApp(app: App) = launcher.openApp(app)
    override fun openPanel(panel: Panel) = launcher.openPanel(panel)
    override fun openInBrowser(url: String) = launcher.openInBrowser(url)
    override fun openInMaps(url: String) = launcher.openInMaps(url)
    override fun setAlarm(hour: Int, minute: Int, label: String?, days: List<Day>) =
        launcher.setAlarm(hour, minute, label, days)
    override fun setTimer(seconds: Int, label: String?) = launcher.setTimer(seconds, label)
    override fun remind(text: String, at: LocalDateTime) = reminders.schedule(text, at)
}
