package com.jarvis.jarvis_device

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/** What JARVIS learned: one encrypted file, which is left out of backups. */
internal class LearningFile(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "learning"))
    private val saver = Executors.newSingleThreadExecutor()
    private val waiting = AtomicReference<String?>()

    fun load(): String? = try {
        Vault.open(String(file.readFully(), Charsets.UTF_8))
    } catch (_: IOException) {
        null
    }

    /** Encrypting a lot of text takes a moment, so not while JARVIS should be answering. */
    fun save(text: String) {
        waiting.set(text)
        saver.execute {
            val newest = waiting.getAndSet(null) ?: return@execute
            try {
                val sealed = Vault.seal(newest).toByteArray(Charsets.UTF_8)
                val stream = file.startWrite()
                try {
                    stream.write(sealed)
                    file.finishWrite(stream)
                } catch (_: IOException) {
                    file.failWrite(stream)
                }
            } catch (_: Exception) {
                // The last version stays. Learning less is better than stopping JARVIS.
            }
        }
    }
}
