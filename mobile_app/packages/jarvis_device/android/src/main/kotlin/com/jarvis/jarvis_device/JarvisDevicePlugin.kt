package com.jarvis.jarvis_device

import android.content.Context
import com.jarvis.jarvis_device.policy.Origin
import com.jarvis.jarvis_device.policy.Status
import io.flutter.embedding.engine.plugins.FlutterPlugin
import org.json.JSONObject

/** Connects Flutter to the policy engine. It must never reach the phone directly. */
class JarvisDevicePlugin : FlutterPlugin, JarvisDeviceApi {
    private lateinit var context: Context
    private val safety get() = Safety.get(context)

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        safety.showNotification()
        JarvisDeviceApi.setUp(binding.binaryMessenger, this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) =
        JarvisDeviceApi.setUp(binding.binaryMessenger, null)

    override fun beginCommand(words: String) = safety.engine.beginCommand(Origin.APP, words)

    override fun submit(
        session: String, tool: String, argumentsJson: String,
        callback: (Result<PolicyResult>) -> Unit,
    ) = safety.engine.submit(session, tool, argumentsJson) { reply ->
        val status = when (reply.status) {
            Status.DONE -> PolicyStatus.DONE
            Status.DRY_RUN -> PolicyStatus.DRY_RUN
            Status.REFUSED -> PolicyStatus.REFUSED
            Status.FAILED -> PolicyStatus.FAILED
        }
        val data = JSONObject(reply.data).toString()
        callback(Result.success(PolicyResult(status, reply.code, reply.message, data)))
    }

    override fun forBackend(session: String): SmartRequest {
        val request = safety.engine.forBackend(session)
        return SmartRequest(
            request.words, request.tools.toList(), request.isLocked, request.problem,
        )
    }

    override fun say(session: String, sentence: String) {
        safety.voice?.say(session, sentence)
    }

    override fun readConnection() = safety.connection.value

    override fun saveConnection(connection: String?) {
        safety.connection.value = connection
    }

    override fun stopEverything() = safety.engine.stop()
    override fun openSafety() = context.startActivity(SafetyActivity.intent(context))
    override fun canSetBrightness() = safety.brightness.isAllowed
    override fun openBrightnessPermission() = safety.brightness.openPermission()
    override fun appOpened() = safety.appOpened()
    override fun isListening() = safety.isListening
    override fun setListening(on: Boolean) = safety.setListening(on)
}
