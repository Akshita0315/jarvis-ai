package com.jarvis.jarvis_device

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.SQLException
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.jarvis.jarvis_device.link.LaptopConversation
import com.jarvis.jarvis_device.learning.Learning
import com.jarvis.jarvis_device.learning.PlanCheck
import com.jarvis.jarvis_device.learning.Replay
import com.jarvis.jarvis_device.link.LaptopLink
import com.jarvis.jarvis_device.policy.ActionRunner
import com.jarvis.jarvis_device.policy.AppGate
import com.jarvis.jarvis_device.policy.ChatControl
import com.jarvis.jarvis_device.policy.Confirmation
import com.jarvis.jarvis_device.policy.Confirmer
import com.jarvis.jarvis_device.policy.LogEntry
import com.jarvis.jarvis_device.policy.Memories
import com.jarvis.jarvis_device.policy.NotificationControl
import com.jarvis.jarvis_device.policy.Outcome
import com.jarvis.jarvis_device.policy.PolicyEngine
import com.jarvis.jarvis_device.policy.Resolver
import com.jarvis.jarvis_device.policy.SafetyStore
import com.jarvis.jarvis_device.policy.ScreenControl
import com.jarvis.jarvis_device.voice.ListeningService
import com.jarvis.jarvis_device.voice.UserVoice
import com.jarvis.jarvis_device.voice.VoiceLoop
import com.jarvis.jarvis_device.voice.isPlayingAloud

/** The one policy engine of this app, and what belongs to it. */
internal class Safety private constructor(private val context: Context) {
    private val preferences = PreferencesStore(context)
    val store: SafetyStore = preferences
    val log = DatabaseLog(context)
    val brightness = Brightness(context)
    private val launcher = Launcher(context)
    val apps = AppGate(store, launcher::installedApps, launcher::paymentApps)

    private val phone = AndroidPhone(context, launcher, brightness)
    private val isLocked: () -> Boolean =
        context.getSystemService(KeyguardManager::class.java)::isKeyguardLocked

    /** The user's own key for the language model, if they added one. */
    val aiKey = SecretStore(context, "nvidia_key")

    val userVoice = UserVoice(context, store)

    private val savedMemories = SecretStore(context, "memories")
    val memories = Memories({ savedMemories.value }, { savedMemories.value = it })

    /** It can only propose what it learned: see [Replay]. */
    private val learningFile = LearningFile(context)
    val learning = Learning(
        learningFile::load, learningFile::save, System::currentTimeMillis, SystemClock::elapsedRealtime,
        apps::allowed, launcher::versionOf, PlanCheck(apps)::problem, ::logSummary,
    )

    private val screen = AndroidScreen(context)
    private val notifications = NotificationControl(apps, AndroidNotifications(context))

    val engine = PolicyEngine(
        store, log,
        apps = apps,
        resolver = Resolver(apps, phone, phone, notifications::newestFrom, isLocked, learning::contactFor),
        confirmer = WhereAsked(ScreenConfirmer(context)),
        runner = ActionRunner(
            apps,
            phone,
            ScreenControl(apps, screen, { store.stopped }, isLocked, phone::openApp, ::later),
            notifications,
            ChatControl(apps, phone, screen, { store.stopped }, ::later),
            memories,
        ),
        isLocked = isLocked,
        uptime = SystemClock::elapsedRealtime,
        clock = System::currentTimeMillis,
        isMediaPlaying = { isPlayingAloud(context) },
        onStoppedChanged = ::stoppedChanged,
        learning = learning,
    )
    val replay = Replay(learning, engine::submit, ::later)

    /** Set while the microphone is on. */
    var voice: VoiceLoop? = null

    /** The user's laptop, and what it is asking for now. */
    val link = LaptopLink(context)
    var laptop: LaptopConversation? = null

    /** Asks on the laptop if the command came from there, and on the screen otherwise. */
    private inner class WhereAsked(private val screen: Confirmer) : Confirmer {
        override fun ask(confirmation: Confirmation) {
            val asker = laptop?.takeIf { it.owns(confirmation.session.id) }
            if (asker != null) asker.ask(confirmation) else screen.ask(confirmation)
        }

        override fun dismiss() {
            screen.dismiss()
            laptop?.questionClosed()
        }
    }

    /** Once a week. It holds numbers and names of apps, but none of the user's words. */
    private fun logSummary(text: String) {
        try {
            val now = System.currentTimeMillis()
            log.add(LogEntry(now, "weekly_summary", text, null, null, false, Outcome.DONE))
        } catch (_: SQLException) {
            // The next one comes in a week.
        }
    }

    private fun later(delay: Long, step: () -> Unit) {
        Handler(Looper.getMainLooper()).postDelayed(step, delay)
    }

    private fun stoppedChanged() {
        if (store.stopped) {
            voice?.stop()
            ListeningService.stop(context)
        }
        appOpened()
    }

    /** Starts what Android only allows while JARVIS is on screen. */
    fun appOpened() {
        link.start()
        if (preferences.wantsListening && !store.stopped && voice == null && mayListen()) {
            ListeningService.start(context)
        }
        showNotification()
    }

    /** Returns why it could not be turned on, or null. */
    fun setListening(on: Boolean): String? {
        if (on && store.stopped) return PolicyEngine.STOPPED
        if (on && !mayListen()) return "Allow the microphone first."
        preferences.wantsListening = on
        if (on) appOpened() else ListeningService.stop(context)
        return null
    }

    val isListening get() = preferences.wantsListening && !store.stopped && mayListen()

    private fun mayListen() = context.has(Manifest.permission.RECORD_AUDIO)

    fun showNotification() = context.getSystemService(NotificationManager::class.java)
        .notify(NOTIFICATION_ID, notification())

    /** Always visible while JARVIS is on, so it can be stopped from anywhere. */
    fun notification(): Notification {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Stop button", NotificationManager.IMPORTANCE_LOW),
        )
        val openSafety = PendingIntent.getActivity(
            context, 0, SafetyActivity.intent(context), PendingIntent.FLAG_IMMUTABLE,
        )
        val openApp = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 1, it, PendingIntent.FLAG_IMMUTABLE)
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openSafety)
        if (store.stopped) {
            notification.setContentTitle("JARVIS is stopped")
                .setContentText("Tap to turn it back on")
        } else {
            val stop = PendingIntent.getBroadcast(
                context, 0, Intent(context, StopReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
            )
            if (voice != null) {
                notification.setContentTitle("Listening for \"Hey JARVIS\"")
            } else {
                notification.setContentTitle("JARVIS is on")
                if (isListening) {
                    notification.setContentText("Tap to start listening").setContentIntent(openApp)
                }
            }
            notification.setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
        }
        return notification.build()
    }

    companion object {
        private const val CHANNEL = "safety"
        const val NOTIFICATION_ID = 1

        @Volatile private var instance: Safety? = null

        fun get(context: Context): Safety = instance ?: synchronized(this) {
            instance ?: Safety(context.applicationContext).also { instance = it }
        }
    }
}

/** The Stop button in the notification. */
class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Safety.get(context).engine.stop()
}

private class PreferencesStore(context: Context) : SafetyStore {
    private val saved = context.getSharedPreferences("jarvis_safety", Context.MODE_PRIVATE)

    override var stopped: Boolean
        get() = saved.getBoolean("stopped", false)
        set(value) = save { putBoolean("stopped", value) }
    override var dryRun: Boolean
        get() = saved.getBoolean("dry_run", false)
        set(value) = save { putBoolean("dry_run", value) }
    override var allowedApps: Set<String>
        get() = saved.getStringSet("allowed_apps", null)?.toSet().orEmpty()
        set(value) = save { putStringSet("allowed_apps", value) }
    override var usesAppsFreely: Boolean
        get() = saved.getBoolean("uses_apps_freely", false)
        set(value) = save { putBoolean("uses_apps_freely", value) }
    override var keepsTalking: Boolean
        get() = saved.getBoolean("keeps_talking", true)
        set(value) = save { putBoolean("keeps_talking", value) }
    override var knowsVoice: Boolean
        get() = saved.getBoolean("knows_voice", false)
        set(value) = save { putBoolean("knows_voice", value) }
    override var limitHistory: String
        get() = saved.getString("limit_history", null).orEmpty()
        set(value) = save { putString("limit_history", value) }

    /** Whether the user wants "Hey JARVIS" to work. It is not a safety rule. */
    var wantsListening: Boolean
        get() = saved.getBoolean("listening", false)
        set(value) = save { putBoolean("listening", value) }

    /** Waits for the disk, so a crash cannot undo a safety setting. */
    private fun save(change: android.content.SharedPreferences.Editor.() -> Unit) {
        saved.edit().apply(change).commit()
    }
}
