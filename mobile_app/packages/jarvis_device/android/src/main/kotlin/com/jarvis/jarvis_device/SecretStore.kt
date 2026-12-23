package com.jarvis.jarvis_device

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps one text encrypted. */
internal class SecretStore(context: Context, private val name: String) {
    private val saved = context.getSharedPreferences("jarvis_secrets", Context.MODE_PRIVATE)

    var value: String?
        get() = saved.getString(name, null)?.let(Vault::open)
        set(new) {
            saved.edit().putString(name, new?.let(Vault::seal)).commit()
        }
}

/** Encrypts texts with a key that cannot leave this phone. */
internal object Vault {
    fun seal(text: String): String {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return encode(cipher.iv) + "." + encode(cipher.doFinal(text.toByteArray(Charsets.UTF_8)))
    }

    /** Null when its key is gone, so that nobody can read it any more. */
    fun open(sealed: String): String? = try {
        val (iv, text) = sealed.split(".")
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, decode(iv)))
        String(cipher.doFinal(decode(text)), Charsets.UTF_8)
    } catch (_: GeneralSecurityException) {
        null
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
            .apply { init(spec) }.generateKey()
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(text: String) = Base64.decode(text, Base64.NO_WRAP)

    private const val STORE = "AndroidKeyStore"
    private const val KEY = "jarvis_secrets"
    private const val CIPHER = "AES/GCM/NoPadding"
}
