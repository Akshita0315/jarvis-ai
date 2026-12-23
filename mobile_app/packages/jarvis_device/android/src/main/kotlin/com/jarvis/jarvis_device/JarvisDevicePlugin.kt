package com.jarvis.jarvis_device

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.jarvis.jarvis_device.learning.How
import com.jarvis.jarvis_device.learning.Replayed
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
            request.isFollowUp, request.isSurelyUser, request.learned,
            request.problem,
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

    override fun correctionIn(session: String) =
        safety.engine.session(session)?.let(safety.learning::correctionIn)

    override fun replay(session: String, callback: (Result<ReplayResult>) -> Unit) {
        fun settle(status: ReplayStatus, tool: String? = null, message: String? = null, data: String = "{}") =
            callback(Result.success(ReplayResult(status, tool, message, data)))

        val command = safety.engine.session(session) ?: return settle(ReplayStatus.NONE)
        safety.replay.run(command) { result ->
            when (result) {
                Replayed.No -> settle(ReplayStatus.NONE)
                is Replayed.Over -> settle(ReplayStatus.OVER, message = result.message)
                is Replayed.Yes -> settle(
                    if (result.needsAnswer) ReplayStatus.NEEDS_ANSWER else ReplayStatus.DONE,
                    result.tool, data = JSONObject(result.data).toString(),
                )
            }
        }
    }

    override fun finishCommand(
        session: String, ok: Boolean, source: CommandSource, modelCalls: Long, reply: String,
        callback: (Result<String?>) -> Unit,
    ) {
        val how = when (source) {
            CommandSource.PHRASE -> How.PHRASE
            CommandSource.LEARNED -> How.LEARNED
            CommandSource.MODEL -> How.MODEL
        }
        val question = safety.learning.finished(session, ok, how, modelCalls.toInt(), reply)
            ?: return callback(Result.success(null))
        // The answer comes from the microphone and not from Flutter, so only the user can agree.
        var couldAsk = false
        ask(session, "$reply ${question.text}") { words ->
            val answer = if (couldAsk) safety.learning.answered(question, words.getOrNull()) ?: "Okay." else null
            callback(Result.success(answer))
        }
        couldAsk = true
    }

    override fun learnedThings() =
        safety.learning.items().map { LearnedThing(it.id, it.kind, it.title, it.detail) }

    override fun learningSummary() = safety.learning.summary()
    override fun forgetLearned(id: String) = safety.learning.forget(id)
    override fun resetLearning() = safety.learning.reset()
    override fun isLearning() = safety.learning.isOn
    override fun setLearning(on: Boolean) {
        safety.learning.isOn = on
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
