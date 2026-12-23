package com.jarvis.jarvis_device.policy

/** A notification of which only the app is known. */
internal class PostedNotification(val key: String, val app: App)

internal data class Player(val app: App, val title: String, val artist: String)

/** Android's notifications and players. Only [NotificationControl] may use it. */
internal interface NotificationAccess {
    /** Newest first, and only those the user could swipe away. */
    fun posted(): List<PostedNotification>

    /** The notification as it is now, or null when it is gone. */
    fun read(key: String): PhoneNotification?
    fun open(notification: PhoneNotification)
    fun reply(notification: PhoneNotification, message: String)
    fun dismiss(notification: PhoneNotification)

    /** What is playing now, not what is paused. */
    fun players(): List<Player>
}

/**
 * Carries out notification actions. Nothing is read before its app has been
 * checked, and everything is read again right before acting on it.
 */
internal class NotificationControl(
    private val apps: AppGate,
    private val access: NotificationAccess,
) {
    fun run(action: NotificationAction, session: CommandSession): Map<String, Any?> = when (action) {
        is ListNotifications -> list(action.app, action.from, session)
        is OpenNotification -> {
            val notification = unchanged(checkNotNull(action.target))
            access.open(notification)
            mapOf("app" to notification.app.label)
        }
        is ReplyToNotification -> {
            val target = checkNotNull(action.target)
            val notification = unchanged(target)
            NotificationRules.checkReply(notification, action.message)
            access.reply(notification, action.message)
            mapOf("to" to NotificationRules.sender(notification))
        }
        is DismissNotifications -> {
            // All are checked before the first one goes.
            val notifications = action.targets.map(::unchanged)
            notifications.forEach(access::dismiss)
            mapOf("count" to notifications.size)
        }
        GetNowPlaying -> nowPlaying()
    }

    /** The newest one from [name] that takes a reply. Looks only in allowed apps. */
    fun newestFrom(name: String): PhoneNotification? = access.posted().asSequence()
        .filter { apps.isAllowed(it.app) }.mapNotNull { access.read(it.key) }
        .find {
            NotificationRules.canReply(it) && NotificationRules.isFrom(it, name, titleOnly = true)
        }

    private fun list(app: App?, from: String?, session: CommandSession): Map<String, Any?> {
        val posted = access.posted().filter { app == null || it.app.packageName == app.packageName }
        val allowed = posted.map { it.app }.distinct().filter(apps::isAllowed).toSet()
        val read = posted.filter { it.app in allowed }.mapNotNull { access.read(it.key) }
        val readable = read.filter {
            NotificationRules.kind(it) != NotificationRules.Kind.AUTOMATED
        }
        val shown = readable.filter { from == null || NotificationRules.isFrom(it, from) }
        return mapOf(
            "notifications" to shown.take(MOST).map {
                NotificationRules.describe(it, session.remember(SeenNotification(it)))
            },
            "more" to (shown.size - MOST).coerceAtLeast(0),
            "not_read" to posted.count { it.app !in allowed } + read.size - readable.size,
        )
    }

    private fun unchanged(seen: SeenNotification): PhoneNotification {
        apps.check(seen.notification.app)
        val now = access.read(seen.notification.key)
        if (now == null || !now.saysTheSameAs(seen.notification)) {
            throw ToolError(
                "notification_changed", "That notification has changed or is gone, so I did nothing.",
            )
        }
        return now
    }

    private fun nowPlaying(): Map<String, Any?> {
        val player = access.players().firstOrNull { !apps.isProtected(it.app) }
            ?: return mapOf("playing" to false)
        return mapOf(
            "playing" to true, "app" to player.app.label,
            "title" to Sensitive.redact(player.title).take(LONGEST_TITLE),
            "artist" to Sensitive.redact(player.artist).take(LONGEST_TITLE),
        )
    }

    private companion object {
        const val MOST = 20
        const val LONGEST_TITLE = 200
    }
}
