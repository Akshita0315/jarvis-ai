package com.jarvis.jarvis_device.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.jarvis.jarvis_device.SpokenReply
import com.jarvis.jarvis_device.VoiceCommands
import com.jarvis.jarvis_device.policy.PolicyEngine
import io.flutter.FlutterInjector
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor

/** Runs `voiceMain` in lib/main.dart without a screen, to match commands. */
internal class FlutterBrain(context: Context, private val policy: PolicyEngine) : Brain {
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
