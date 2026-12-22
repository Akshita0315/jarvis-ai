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

/** Keeps one text encrypted, with a key that cannot leave this phone. */
internal class SecretStore(context: Context, private val name: String) {
    private val saved = context.getSharedPreferences("jarvis_secrets", Context.MODE_PRIVATE)

    var value: String?
        get() = try {
            saved.getString(name, null)?.split(".")?.let { (iv, text) ->
                val cipher = Cipher.getInstance(CIPHER)
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, decode(iv)))
                String(cipher.doFinal(decode(text)), Charsets.UTF_8)
            }
        } catch (_: GeneralSecurityException) {
            // Its key is gone, so nobody can read it any more.
            null
        }
        set(new) {
            val text = new?.let {
                val cipher = Cipher.getInstance(CIPHER)
                cipher.init(Cipher.ENCRYPT_MODE, key())
                encode(cipher.iv) + "." + encode(cipher.doFinal(it.toByteArray(Charsets.UTF_8)))
            }
            saved.edit().putString(name, text).commit()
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

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val KEY = "jarvis_secrets"
        const val CIPHER = "AES/GCM/NoPadding"
    }
}
