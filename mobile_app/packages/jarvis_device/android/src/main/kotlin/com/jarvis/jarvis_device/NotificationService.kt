package com.jarvis.jarvis_device

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.os.Process
import android.provider.Settings
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.jarvis_device.policy.Message
import com.jarvis.jarvis_device.policy.NotificationAccess
import com.jarvis.jarvis_device.policy.PhoneNotification
import com.jarvis.jarvis_device.policy.Player
import com.jarvis.jarvis_device.policy.PostedNotification
import com.jarvis.jarvis_device.policy.ToolError
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Lets JARVIS see notifications. Android announces every new one here, and
 * JARVIS ignores that: it only looks when [AndroidNotifications] is asked.
 */
class NotificationService : NotificationListenerService() {
    override fun onListenerConnected() {
        current = this
    }

    override fun onListenerDisconnected() {
        if (current === this) current = null
    }

    override fun onDestroy() {
        super.onDestroy()
        if (current === this) current = null
    }

    internal companion object {
        /** Null while the user has not turned it on in Android's settings. */
        var current: NotificationService? = null
            private set

        fun name(context: Context) = ComponentName(context, NotificationService::class.java)

        fun isAllowed(context: Context) = context.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(name(context))

        fun settings(context: Context): Intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                name(context).flattenToString(),
            )
    }
}

internal class AndroidNotifications(private val context: Context) : NotificationAccess {
    private fun service(): NotificationService {
        if (!NotificationService.isAllowed(context)) throw noAccess()
        return NotificationService.current ?: run {
            NotificationListenerService.requestRebind(NotificationService.name(context))
            throw ToolError("not_ready", "Notification access is still starting. Try again in a moment.")
        }
    }

    private fun noAccess() = ToolError(
        "needs_permission", "Turn on notification access for JARVIS first, in JARVIS setup.",
    )

    /** Uses only who posted it and Android's own flags, never the text. */
    override fun posted(): List<PostedNotification> {
        val all = service().activeNotifications.orEmpty()
            .filter { isUsable(it) && it.packageName != context.packageName }
        val groups = all.filter { !it.isSummary }.map { it.groupKey }.toSet()
        return all.filter { !it.isSummary || it.groupKey !in groups }
            .sortedByDescending { it.postTime }
            .map { PostedNotification(it.key, context.appOf(it.packageName)) }
    }

    /** Leaves out running things, such as music and calls, and work profiles. */
    private fun isUsable(notification: StatusBarNotification) =
        notification.isClearable && notification.user == Process.myUserHandle()

    private val StatusBarNotification.isSummary
        get() = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0

    private fun find(key: String): StatusBarNotification? =
        service().getActiveNotifications(arrayOf(key)).orEmpty().firstOrNull()?.takeIf(::isUsable)

    override fun read(key: String): PhoneNotification? {
        val found = find(key) ?: return null
        val extras = found.notification.extras
        fun text(name: String) = extras.getCharSequence(name)?.toString()?.trim().orEmpty()

        val title = text(Notification.EXTRA_CONVERSATION_TITLE)
            .ifEmpty { text(Notification.EXTRA_TITLE) }
        val messages = chat(extras, title).ifEmpty {
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty()
                .map { it.toString() }
            val whole = text(Notification.EXTRA_BIG_TEXT).ifEmpty { text(Notification.EXTRA_TEXT) }
            lines.ifEmpty { listOf(whole) }.filter { it.isNotBlank() }.map { Message(null, it) }
        }
        return PhoneNotification(
            key = key,
            app = context.appOf(found.packageName),
            title = title,
            messages = messages.takeLast(MOST_MESSAGES),
            at = LocalDateTime.ofInstant(Instant.ofEpochMilli(found.postTime), ZoneId.systemDefault()),
            canReply = replyAction(found.notification) != null,
            canOpen = found.notification.contentIntent != null,
            isSms = found.packageName == Telephony.Sms.getDefaultSmsPackage(context),
        )
    }

    /** The messages of a chat, where Android knows who wrote each one. */
    @Suppress("DEPRECATION") // The replacement needs Android 13.
    private fun chat(extras: Bundle, title: String): List<Message> {
        val bundles: Array<Parcelable> =
            extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return emptyList()
        return Notification.MessagingStyle.Message.getMessagesFromBundleArray(bundles).mapNotNull {
            val text = it.text?.toString()?.trim().orEmpty().ifEmpty { return@mapNotNull null }
            // Without a sender, the user wrote it.
            val sender = it.senderPerson?.name?.toString() ?: "You"
            Message(sender.takeIf { name -> name != title }, text)
        }
    }

    private fun replyAction(notification: Notification): Notification.Action? =
        notification.actions.orEmpty().firstOrNull { action ->
            action.actionIntent?.isActivity == false &&
                action.remoteInputs.orEmpty().any { it.allowFreeFormInput } &&
                action.semanticAction in
                listOf(Notification.Action.SEMANTIC_ACTION_NONE, Notification.Action.SEMANTIC_ACTION_REPLY)
        }

    override fun open(notification: PhoneNotification) {
        context.requireCanShow()
        val found = find(notification.key) ?: throw gone()
        val options = ActivityOptions.makeBasic()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            options.pendingIntentBackgroundActivityStartMode =
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            options.pendingIntentBackgroundActivityStartMode =
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        }
        send {
            (found.notification.contentIntent ?: throw gone())
                .send(context, 0, null, null, null, null, options.toBundle())
        }
        if (found.notification.flags and Notification.FLAG_AUTO_CANCEL != 0) {
            service().cancelNotification(notification.key)
        }
    }

    override fun reply(notification: PhoneNotification, message: String) {
        val action = find(notification.key)?.notification?.let(::replyAction) ?: throw gone()
        val inputs = action.remoteInputs
        val answers = Bundle()
        inputs.first { it.allowFreeFormInput }.let { answers.putCharSequence(it.resultKey, message) }
        val intent = Intent()
        RemoteInput.addResultsToIntent(inputs, intent, answers)
        RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
        send { action.actionIntent.send(context, 0, intent) }
    }

    private fun send(block: () -> Unit) = try {
        block()
    } catch (_: PendingIntent.CanceledException) {
        throw gone()
    }

    private fun gone() = ToolError("notification_changed", "That notification is gone, so I did nothing.")

    override fun dismiss(notification: PhoneNotification) =
        service().cancelNotification(notification.key)

    override fun players(): List<Player> {
        val sessions = try {
            context.getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(NotificationService.name(context))
        } catch (_: SecurityException) {
            throw noAccess()
        }
        return sessions.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }.map {
            fun text(vararg names: String) =
                names.firstNotNullOfOrNull { name -> it.metadata?.getString(name) }.orEmpty()
            Player(
                context.appOf(it.packageName),
                title = text(MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
                artist = text(MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            )
        }
    }

    private companion object {
        const val MOST_MESSAGES = 10
    }
}
