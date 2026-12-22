package com.jarvis.jarvis_device

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import java.util.Calendar

/** Everything that works by opening another app or a settings screen. */
internal class Launcher(private val context: Context) {
    fun installedApps(): List<InstalledApp> {
        val packages = context.packageManager
        val launchable = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packages.queryIntentActivities(launchable, 0)
            .map { InstalledApp(it.loadLabel(packages).toString(), it.activityInfo.packageName) }
            .distinct()
    }

    fun openApp(packageName: String) = start(
        context.packageManager.getLaunchIntentForPackage(packageName)
            ?: throw FlutterError("app_not_found", "That app is not installed."),
    )

    fun openUrl(url: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    fun openPanel(panel: SettingsPanel) = start(
        Intent(
            when (panel) {
                SettingsPanel.WIFI -> Settings.Panel.ACTION_WIFI
                SettingsPanel.INTERNET -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                SettingsPanel.NFC -> Settings.Panel.ACTION_NFC
                SettingsPanel.VOLUME -> Settings.Panel.ACTION_VOLUME
                SettingsPanel.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
                SettingsPanel.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
                SettingsPanel.BATTERY -> Intent.ACTION_POWER_USAGE_SUMMARY
                SettingsPanel.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                SettingsPanel.APPS -> Settings.ACTION_APPLICATION_SETTINGS
            },
        ),
    )

    fun setAlarm(hour: Long, minute: Long, label: String?, days: List<Long>) {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour.toInt())
            .putExtra(AlarmClock.EXTRA_MINUTES, minute.toInt())
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        label?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        if (days.isNotEmpty()) {
            // Monday is 1 here; Calendar counts from Sunday = 1.
            val calendarDays = days.map { if (it == 7L) Calendar.SUNDAY else it.toInt() + 1 }
            intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(calendarDays))
        }
        start(intent)
    }

    fun setTimer(seconds: Long, label: String?) {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds.toInt())
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        label?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        start(intent)
    }

    private fun start(intent: Intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            throw FlutterError("no_app", "No app on this phone can do that.")
        } catch (_: SecurityException) {
            throw FlutterError("not_allowed", "Android did not allow that.")
        }
    }
}
