package com.jarvis.jarvis_device

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.jarvis.jarvis_device.policy.ToolError
import java.time.LocalDateTime
import java.time.ZoneId

/** Shows a notification at a set time, even if the app is closed or the phone restarts. */
internal class Reminders(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    /** Id to "time in milliseconds|text". */
    private val saved = context.getSharedPreferences("jarvis_reminders", Context.MODE_PRIVATE)

    fun schedule(text: String, at: LocalDateTime) {
        if (!notifications.areNotificationsEnabled()) {
            throw ToolError("needs_permission", "Allow notifications in JARVIS setup first.")
        }
        if (!alarms.canScheduleExactAlarms()) {
            throw ToolError("needs_permission", "Allow alarms and reminders for JARVIS first.")
        }
        // Never reused, so a new reminder cannot replace one still on screen.
        val last = saved.all.keys.maxOfOrNull { it.toInt() } ?: 0
        val id = maxOf(last + 1, (System.currentTimeMillis() / 1000).toInt())
        val time = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (!saved.edit().putString("$id", "$time|$text").commit()) {
            throw ToolError("not_saved", "I could not save that reminder.")
        }
        setAlarm(id, time)
    }

    fun show(id: Int) {
        val text = saved.getString("$id", null)?.substringAfter('|') ?: return
        saved.edit().remove("$id").apply()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH),
        )
        notifications.notify(
            id,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("Reminder")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .build(),
        )
    }

    /** Android forgets alarms on restart. Missed reminders are shown at once. */
    fun restore() {
        for ((id, value) in saved.all) {
            setAlarm(id.toInt(), (value as String).substringBefore('|').toLong())
        }
    }

    private fun setAlarm(id: Int, time: Long) {
        val intent = Intent(context, ReminderReceiver::class.java).putExtra(EXTRA_ID, id)
        alarms.setExactAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP, time,
            PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_IMMUTABLE),
        )
    }

    companion object {
        const val EXTRA_ID = "id"
        private const val CHANNEL = "reminders"
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reminders = Reminders(context)
        when (intent.action) {
            null -> reminders.show(intent.getIntExtra(Reminders.EXTRA_ID, 0))
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                reminders.restore()
                // Listening cannot start from here, so this says how to start it.
                Safety.get(context).showNotification()
            }
        }
    }
}
