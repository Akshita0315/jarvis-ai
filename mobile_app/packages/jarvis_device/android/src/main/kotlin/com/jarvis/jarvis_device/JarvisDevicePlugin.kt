package com.jarvis.jarvis_device

import android.content.Context
import android.content.Intent
import android.provider.Settings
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

    override fun forModel(session: String): SmartRequest {
        val request = safety.engine.forModel(session)
        return SmartRequest(
            request.words, request.tools.toList(), request.apps, request.isLocked,
            request.isFollowUp, request.isSurelyUser, request.problem,
        )
    }

    override fun say(session: String, sentence: String) {
        val laptop = safety.laptop?.takeIf { it.owns(session) }
        if (laptop != null) laptop.say(sentence) else safety.voice?.say(session, sentence)
    }

    override fun ask(session: String, question: String, callback: (Result<String?>) -> Unit) {
        safety.laptop?.takeIf { it.owns(session) }?.let { laptop ->
            return laptop.askMore(question) { callback(Result.success(it)) }
        }
        val voice = safety.voice ?: return callback(Result.success(null))
        voice.askMore(session, question) { callback(Result.success(it)) }
    }

    override fun readAiKey() = safety.aiKey.value

    override fun saveAiKey(key: String?) {
        safety.aiKey.value = key
    }

    override fun stopEverything() = safety.engine.stop()
    override fun openSafety() = context.startActivity(SafetyActivity.intent(context))
    override fun hasAccess(access: SpecialAccess) = when (access) {
        SpecialAccess.BRIGHTNESS -> safety.brightness.isAllowed
        SpecialAccess.SCREEN -> ScreenService.current != null
        SpecialAccess.NOTIFICATIONS -> NotificationService.isAllowed(context)
    }

    override fun openAccessSettings(access: SpecialAccess) = when (access) {
        SpecialAccess.BRIGHTNESS -> safety.brightness.openPermission()
        SpecialAccess.SCREEN -> openSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        SpecialAccess.NOTIFICATIONS -> openSettings(NotificationService.settings(context))
    }

    private fun openSettings(screen: Intent) =
        context.startActivity(screen.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    override fun appOpened() = safety.appOpened()
    override fun isListening() = safety.isListening
    override fun setListening(on: Boolean) = safety.setListening(on)
}
