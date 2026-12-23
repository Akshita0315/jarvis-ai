package com.jarvis.jarvis_device.link

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.jarvis.jarvis_device.SecretStore
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Base64
import java.util.concurrent.Executors
import org.json.JSONException
import org.json.JSONObject

/** The one laptop that may send commands, if the user linked one in Safety. */
internal class LaptopLink(private val context: Context) {
    private val saved = SecretStore(context, "laptop")
    private val lastTime = SecretStore(context, "laptop_time")

    /** One after the other, so that answers arrive in order. */
    private val network = Executors.newSingleThreadExecutor()
    private var cached: LaptopCode? = null

    val laptop: LaptopCode?
        @Synchronized get() = cached ?: saved.value?.let(LaptopCode::of)?.also { cached = it }

    /** Null unless it is from the linked laptop, new and only seconds old. */
    @Synchronized
    fun open(text: String): JSONObject? = if (laptop == null) null else inbox().open(text)

    private fun inbox() = Inbox(
        checkNotNull(laptop).keys.toPhone, System::currentTimeMillis,
        { lastTime.value?.toLongOrNull() ?: 0 }, { lastTime.value = it.toString() },
    )

    /**
     * Links this laptop in place of any other. [done] gets null, or what went
     * wrong. Only for the native screen, after a fingerprint or PIN.
     */
    fun link(code: LaptopCode, done: (String?) -> Unit) = stopFirebase { linkNow(code, done) }

    private fun linkNow(code: LaptopCode, done: (String?) -> Unit) {
        startFirebase(code)
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                Log.w("Jarvis", "No Firebase token", task.exception)
                stopFirebase()
                return@addOnCompleteListener done("Firebase did not answer. Check the internet and try again.")
            }
            network.execute {
                val sent = put(code, "pair/r1", address(task.result))
                if (sent) {
                    synchronized(this) {
                        lastTime.value = System.currentTimeMillis().toString()
                        saved.value = code.json
                        cached = code
                    }
                } else {
                    stopFirebase()
                }
                done(if (sent) null else "I could not reach the laptop's Firebase database.")
            }
        }
    }

    @Synchronized
    fun unlink() {
        // First, so that nothing gets in any more, whatever happens next.
        saved.value = null
        cached = null
        stopFirebase()
    }

    /** Safe to call often. Without a linked laptop, Firebase is never started. */
    fun start() {
        laptop?.let(::startFirebase)
    }

    private fun startFirebase(code: LaptopCode) {
        if (FirebaseApp.getApps(context).isNotEmpty()) return
        FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder().setProjectId(code.project).setApplicationId(code.app)
                .setApiKey(code.apiKey).setGcmSenderId(code.sender).build(),
        )
        FirebaseMessaging.getInstance().isAutoInitEnabled = true
    }

    /** Also has Firebase forget this phone's address, if there is internet. */
    private fun stopFirebase(then: () -> Unit = {}) {
        val app = FirebaseApp.getApps(context).firstOrNull() ?: return then()
        val messaging = FirebaseMessaging.getInstance()
        messaging.isAutoInitEnabled = false
        messaging.deleteToken().addOnCompleteListener {
            app.delete()
            then()
        }
    }

    /** Android gave this phone a new address. The laptop looks for it here. */
    fun addressChanged(token: String) {
        val code = laptop ?: return
        network.execute { put(code, "address/r${System.currentTimeMillis()}", address(token)) }
    }

    private fun address(token: String) = JSONObject().put("token", token)
        .put("time", System.currentTimeMillis()).put("phone", Build.MODEL)

    /** Sends one part of an answer. The laptop reads them in the order of "part". */
    fun send(message: JSONObject) {
        val code = laptop ?: return
        network.execute { put(code, "${message.getString("command")}/r${message.getInt("part")}", message) }
    }

    private fun put(code: LaptopCode, path: String, message: JSONObject): Boolean {
        val url = URL("${code.database}/boxes/${code.keys.box}/$path.json?print=silent")
        val connection = url.openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "PUT"
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.doOutput = true
            val sealed = JSONObject.quote(Envelope.seal(code.keys.toLaptop, message))
            connection.outputStream.use { it.write(sealed.toByteArray()) }
            (connection.responseCode in 200..299).also {
                if (!it) Log.w("Jarvis", "Firebase answered ${connection.responseCode}")
            }
        } catch (error: IOException) {
            Log.w("Jarvis", "Could not answer the laptop: ${error.javaClass.simpleName}")
            false
        } finally {
            connection.disconnect()
        }
    }
}

/** What the QR code on the laptop says. */
internal class LaptopCode private constructor(val json: String, data: JSONObject) {
    val name: String = data.getString("name").take(40)
    val database: String = data.getString("database").trimEnd('/')
    val project: String = data.getString("project")
    val app: String = data.getString("app")
    val apiKey: String = data.getString("key")
    val sender: String = data.getString("sender")
    val keys = LinkKeys(Base64.getUrlDecoder().decode(data.getString("secret")))

    companion object {
        private val HOSTS = listOf(".firebaseio.com", ".firebasedatabase.app")

        /** Null for any other QR code. */
        fun of(text: String): LaptopCode? = try {
            LaptopCode(text, JSONObject(text)).takeIf { isFirebase(it.database) }
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun isFirebase(address: String) = URI.create(address).run {
            scheme == "https" && path.isNullOrEmpty() && query == null && userInfo == null &&
                port == -1 && HOSTS.any { host?.endsWith(it) == true }
        }
    }
}
