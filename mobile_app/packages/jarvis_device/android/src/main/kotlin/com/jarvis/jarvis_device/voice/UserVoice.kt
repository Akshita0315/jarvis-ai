package com.jarvis.jarvis_device.voice

import android.content.Context
import android.os.Build
import com.jarvis.jarvis_device.SecretStore
import com.jarvis.jarvis_device.policy.SafetyStore
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.MessageDigest

/** The user's voice as JARVIS learned it, and the model that recognizes it. */
internal class UserVoice(context: Context, private val store: SafetyStore) {
    private val file = File(context.filesDir, "speaker.onnx")
    private val saved = SecretStore(context, "voiceprint")
    private var loaded: SpeakerCheck? = null
    private var model: SpeakerModel? = null

    /** Whether only the user may give commands. */
    val isLearned get() = store.knowsVoice
    val hasModel get() = file.exists()

    /**
     * Null when anyone may give commands. Throws when a voice was learned but
     * cannot be checked: going on without would let everyone in.
     */
    @Synchronized
    fun check(): SpeakerCheck? {
        if (!isLearned) return null
        return loaded ?: SpeakerCheck(Voiceprint.of(checkNotNull(saved.value)), model()::voiceIn)
            .also { loaded = it }
    }

    @Synchronized
    fun model(): SpeakerModel = model ?: SpeakerModel(file.path).also { model = it }

    @Synchronized
    fun learn(print: Voiceprint) {
        // First, so that a crash in between locks everyone out instead of letting them in.
        store.knowsVoice = true
        saved.value = print.toJson()
        loaded = null
    }

    @Synchronized
    fun forget() {
        store.knowsVoice = false
        saved.value = null
        loaded = null
    }

    /** Fetches the model once. Not on the main thread. */
    @Throws(IOException::class)
    fun download() {
        if (hasModel) return
        val connection = URL(MODEL).openConnection()
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        val new = File(file.path + ".new")
        val digest = MessageDigest.getInstance("SHA-256")
        connection.getInputStream().use { input ->
            new.outputStream().use { output ->
                val part = ByteArray(65_536)
                while (true) {
                    val size = input.read(part).takeIf { it > 0 } ?: break
                    digest.update(part, 0, size)
                    output.write(part, 0, size)
                }
            }
        }
        val sum = digest.digest().joinToString("") { "%02x".format(it) }
        if (sum != SHA256 || !new.renameTo(file)) {
            new.delete()
            throw IOException("The download was damaged")
        }
    }

    companion object {
        /** Older versions cannot pass recorded sound to speech recognition. */
        val isPossible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        const val MEGABYTES = 27

        /** WeSpeaker ResNet34-LM (VoxCeleb), CC BY 4.0, as packaged by sherpa-onnx. */
        private const val MODEL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/" +
            "speaker-recongition-models/wespeaker_en_voxceleb_resnet34_LM.onnx"
        private const val SHA256 = "ce2c5db3fb2c438f1d58de35577c951bc27ea0d41ef74968de4a480a1a59e39b"
    }
}
