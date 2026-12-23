package com.jarvis.jarvis_device.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.jarvis.jarvis_device.Safety
import com.jarvis.jarvis_device.ScreenConfirmer
import com.jarvis.jarvis_device.StopReceiver
import com.jarvis.jarvis_device.voice.FlutterBrain
import java.util.concurrent.ConcurrentLinkedQueue
import org.json.JSONObject

/**
 * Runs while the phone carries out a command from the laptop, and shows a
 * notification with a Stop button meanwhile. Android allows it for up to three
 * minutes; it ends itself soon after the last command.
 */
class LinkService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var safety: Safety
    private lateinit var brain: FlutterBrain

    /** Numbers the parts of an answer, for [command]. */
    private var command = ""
    private var part = 0

    override fun onCreate() {
        super.onCreate()
        safety = Safety.get(this)
        brain = FlutterBrain(this, safety.engine)
        val screen = ScreenConfirmer(this)
        safety.laptop = LaptopConversation(
            safety.engine, brain, ::send, screen::ask,
        ) { delay, step -> main.postDelayed(step, delay) }
    }

    private fun send(message: JSONObject) {
        val id = message.getString("command")
        part = if (id == command) part + 1 else 1
        command = id
        safety.link.send(message.put("part", part))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE
            }
            startForeground(NOTIFICATION_ID, notification(), type)
        } catch (_: RuntimeException) {
            // It still has the few seconds that Firebase gives every message.
        }
        while (true) safety.laptop?.receive(waiting.poll() ?: break)
        stopWhenIdle()
        return START_NOT_STICKY
    }

    /** Stays a little, because the user may go on with another command. */
    private fun stopWhenIdle() {
        main.removeCallbacksAndMessages(IDLE)
        main.postDelayed({ if (isBusy) stopWhenIdle() else stopSelf() }, IDLE, IDLE_MS)
    }

    private val isBusy get() = safety.laptop?.isBusy == true

    /** The three minutes are over. */
    override fun onTimeout(startId: Int) {
        safety.laptop?.outOfTime()
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        safety.laptop?.end()
        safety.laptop = null
        main.removeCallbacksAndMessages(null)
        brain.release()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Commands from your laptop", NotificationManager.IMPORTANCE_LOW),
        )
        val stop = PendingIntent.getBroadcast(
            this, 0, Intent(this, StopReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("JARVIS is working for your laptop")
            .setContentText(safety.link.laptop?.name)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    internal companion object {
        private const val CHANNEL = "laptop"
        private const val NOTIFICATION_ID = 2
        private const val IDLE_MS = 30_000L
        private val IDLE = Any()

        /** Messages that were decrypted and checked, until the service takes them. */
        private val waiting = ConcurrentLinkedQueue<JSONObject>()

        fun receive(context: Context, message: JSONObject) {
            waiting += message
            val intent = Intent(context, LinkService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (_: RuntimeException) {
                // Android refuses it at times. Nothing may be left to run later, by surprise.
                waiting.clear()
                val id = message.optString("command")
                if (message.optString("type") != "command") return
                Safety.get(context).link.send(
                    JSONObject().put("command", id).put("type", "reply").put("part", 1).put(
                        "text", "Android did not let JARVIS start on your phone. Open JARVIS there once.",
                    ),
                )
            }
        }
    }
}
