package com.jarvis.jarvis_device.link

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.jarvis.jarvis_device.Safety

/** Where Firebase delivers what the laptop sent. Anything else is dropped unread. */
class PushService : FirebaseMessagingService() {
    private val safety get() = Safety.get(this)

    override fun onCreate() {
        super.onCreate()
        safety.link.start()
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val opened = message.data["m"]?.let(safety.link::open) ?: return
        LinkService.receive(this, opened)
    }

    override fun onNewToken(token: String) = safety.link.addressChanged(token)
}
