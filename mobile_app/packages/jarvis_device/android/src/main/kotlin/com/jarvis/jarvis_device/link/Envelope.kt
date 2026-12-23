package com.jarvis.jarvis_device.link

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONException
import org.json.JSONObject

/** What the phone and its one laptop derive from the secret in the QR code. */
internal class LinkKeys(secret: ByteArray) {
    /** One for each direction, so a message can never be sent back as a new one. */
    val toPhone = derive(secret, "jarvis to phone")
    val toLaptop = derive(secret, "jarvis to laptop")

    /** Where the phone leaves its answers. Nobody else can guess the name. */
    val box = derive(secret, "jarvis box").joinToString("") { "%02x".format(it) }

    private fun derive(secret: ByteArray, name: String): ByteArray {
        require(secret.size == 32)
        return Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret, "HmacSHA256"))
            doFinal(name.toByteArray())
        }
    }
}

/**
 * Encrypts what travels through Google's servers, so that they can neither
 * read nor change it. voice/phone_link.py does the same on the laptop, and
 * shared/link_cases.json keeps the two equal.
 */
internal object Envelope {
    private const val NONCE = 12

    fun seal(key: ByteArray, message: JSONObject, nonce: ByteArray = newNonce()): String {
        val cipher = cipher(Cipher.ENCRYPT_MODE, key, nonce)
        val sealed = nonce + cipher.doFinal(message.toString().toByteArray())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sealed)
    }

    /** Null for anything that was not sealed with this key. */
    fun open(key: ByteArray, text: String): JSONObject? = try {
        val sealed = Base64.getUrlDecoder().decode(text)
        val cipher = cipher(Cipher.DECRYPT_MODE, key, sealed.copyOf(NONCE))
        JSONObject(String(cipher.doFinal(sealed, NONCE, sealed.size - NONCE)))
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun newNonce() = ByteArray(NONCE).also(SecureRandom()::nextBytes)

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        }
}

/**
 * Lets each message from the laptop in once, and only while it is fresh.
 * [lastTime] must survive a restart: it is what keeps old messages out.
 */
internal class Inbox(
    private val key: ByteArray,
    private val clock: () -> Long,
    private val lastTime: () -> Long,
    private val saveLastTime: (Long) -> Unit,
) {
    fun open(text: String): JSONObject? {
        val message = Envelope.open(key, text) ?: return null
        val sentAt = message.optLong("time")
        if (clock() - sentAt !in -CLOCK_DIFFERENCE_MS..OLDEST_MS || sentAt <= lastTime()) return null
        saveLastTime(sentAt)
        return message
    }

    companion object {
        /** The two clocks may differ a little, so this is more than the few seconds it takes. */
        const val OLDEST_MS = 20_000L
        const val CLOCK_DIFFERENCE_MS = 10_000L
    }
}
