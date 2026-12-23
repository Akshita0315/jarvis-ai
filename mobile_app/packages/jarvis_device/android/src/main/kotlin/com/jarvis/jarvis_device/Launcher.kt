package com.jarvis.jarvis_device

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import com.jarvis.jarvis_device.policy.App
import com.jarvis.jarvis_device.policy.Day
import com.jarvis.jarvis_device.policy.Panel
import com.jarvis.jarvis_device.policy.ToolError
import java.util.Calendar

/**
 * Android silently drops screens opened from the background, unless the app may
 * draw over others or has screen control.
 */
internal fun Context.requireCanShow() {
    val process = ActivityManager.RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(process)
    val isInFront = process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    if (!isInFront && ScreenService.current == null && !Settings.canDrawOverlays(this)) {
        throw ToolError(
            "needs_permission", "Allow JARVIS to display over other apps first, in JARVIS setup.",
        )
    }
}

internal fun Context.appOf(packageName: String): App {
    val label = try {
        packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }
    return App(label, packageName)
}

/** Everything that works by opening another app or a settings screen. */
internal class Launcher(private val context: Context) {
    fun installedApps(): List<App> {
        val packages = context.packageManager
        val launchable = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packages.queryIntentActivities(launchable, 0)
            .map { App(it.loadLabel(packages).toString(), it.activityInfo.packageName) }
            .distinct()
    }

    fun versionOf(packageName: String): String? = try {
        context.packageManager.getPackageInfo(packageName, 0).versionName
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Apps that can open a UPI payment link. */
    fun paymentApps(): Set<String> = context.packageManager
        .queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay")), 0)
        .map { it.activityInfo.packageName }.toSet()

    fun openApp(app: App) = start(
        context.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: throw ToolError("app_not_found", "That app is not installed."),
    )

    /** Always a browser: other apps can claim web links, including payment apps. */
    fun openInBrowser(url: String) = start(
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).apply {
            selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null))
                .addCategory(Intent.CATEGORY_BROWSABLE)
        },
    )

    fun openInMaps(url: String) = try {
        context.requireCanShow()
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(GOOGLE_MAPS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: ActivityNotFoundException) {
        openInBrowser(url)
    }

    fun openPanel(panel: Panel) = start(
        Intent(
            when (panel) {
                Panel.WIFI -> Settings.Panel.ACTION_WIFI
                Panel.INTERNET -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                Panel.NFC -> Settings.Panel.ACTION_NFC
                Panel.VOLUME -> Settings.Panel.ACTION_VOLUME
                Panel.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
                Panel.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
                Panel.BATTERY -> Intent.ACTION_POWER_USAGE_SUMMARY
                Panel.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            },
        ),
    )

    fun setAlarm(hour: Int, minute: Int, label: String?, days: List<Day>) {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        label?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        if (days.isNotEmpty()) {
            // Calendar counts from Sunday = 1.
            val calendarDays = days.map { if (it == Day.SUN) Calendar.SUNDAY else it.ordinal + 2 }
            intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(calendarDays))
        }
        start(intent)
    }

    fun setTimer(seconds: Int, label: String?) {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        label?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        start(intent)
    }

    fun start(intent: Intent) {
        context.requireCanShow()
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            throw ToolError("no_app", "No app on this phone can do that.")
        } catch (_: SecurityException) {
            throw ToolError("not_allowed", "Android did not allow that.")
        }
    }

    private companion object {
        const val GOOGLE_MAPS = "com.google.android.apps.maps"
    }
}
