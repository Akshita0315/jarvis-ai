package com.jarvis.jarvis_device.voice

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.widget.Toast
import com.jarvis.jarvis_device.Safety

/**
 * Keeps listening while other apps are open or the screen is off. Android only
 * lets it start while JARVIS is on screen, so after a restart or a crash it
 * stays off until the user opens the app.
 */
class ListeningService : Service() {
    private lateinit var safety: Safety
    private lateinit var microphone: Microphone
    private lateinit var voice: Voice
    private lateinit var brain: FlutterBrain

    override fun onCreate() {
        super.onCreate()
        safety = Safety.get(this)
        microphone = Microphone(this, safety.userVoice) {
            safety.setListening(false)
            Toast.makeText(this, "JARVIS cannot listen on this phone", Toast.LENGTH_LONG).show()
        }
        voice = Voice(this)
        brain = FlutterBrain(this, safety.engine)
        safety.voice = VoiceLoop(
            safety.engine, microphone, voice, brain,
            isMediaPlaying = { isPlayingAloud(this) },
            mayListenOn = { safety.store.keepsTalking && !isInCall(this) },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(
                Safety.NOTIFICATION_ID, safety.notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
            safety.voice?.start()
        } catch (_: RuntimeException) {
            // Android no longer allows it, for example without the microphone permission.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        safety.voice?.stop()
        safety.voice = null
        microphone.release()
        voice.release()
        brain.release()
        stopForeground(STOP_FOREGROUND_DETACH)
        safety.showNotification()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    internal companion object {
        /** False when Android does not allow it now. */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, ListeningService::class.java))
            true
        } catch (_: RuntimeException) {
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ListeningService::class.java))
        }
    }
}
