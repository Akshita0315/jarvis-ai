package com.jarvis.jarvis_device.voice

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import com.jarvis.jarvis_device.Safety
import com.jarvis.jarvis_device.SpokenReply
import com.jarvis.jarvis_device.VoiceCommands
import com.jarvis.jarvis_device.policy.PolicyEngine
import io.flutter.FlutterInjector
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor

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

/** Runs `voiceMain` in lib/main.dart without a screen, to match commands. */
private class FlutterBrain(context: Context, private val policy: PolicyEngine) : Brain {
    private val main = Handler(Looper.getMainLooper())
    private val flutter = FlutterEngine(context)
    private val commands = VoiceCommands(flutter.dartExecutor.binaryMessenger)

    init {
        val app = FlutterInjector.instance().flutterLoader().findAppBundlePath()
        flutter.dartExecutor.executeDartEntrypoint(DartExecutor.DartEntrypoint(app, "voiceMain"))
    }

    override fun handle(session: String, words: String, onReply: (String, Boolean) -> Unit) {
        var isOpen = true
        fun finish(reply: SpokenReply) {
            if (!isOpen) return
            isOpen = false
            onReply(reply.text, reply.ok)
        }
        commands.handle(session, words) { finish(it.getOrDefault(FAILED)) }

        fun giveUpLater() {
            main.postDelayed(
                {
                    // The user may still be answering a question, or the language model thinking.
                    if (isOpen) {
                        if (policy.isAsking || policy.isAlive(session)) giveUpLater()
                        else finish(FAILED)
                    }
                },
                CHECK_MS,
            )
        }
        giveUpLater()
    }

    fun release() {
        main.removeCallbacksAndMessages(null)
        flutter.destroy()
    }

    private companion object {
        val FAILED = SpokenReply("Something went wrong.", ok = false)
        const val CHECK_MS = 5_000L
    }
}
