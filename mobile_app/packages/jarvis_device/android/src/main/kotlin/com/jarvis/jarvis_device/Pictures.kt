package com.jarvis.jarvis_device

import android.Manifest
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.MediaStore.Images.Media
import com.jarvis.jarvis_device.policy.FileAccess
import com.jarvis.jarvis_device.policy.SharedFile
import com.jarvis.jarvis_device.policy.SharedKind
import com.jarvis.jarvis_device.policy.ToolError
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Finds pictures by name, and hands the newest one to Android's share screen. */
internal class Pictures(private val context: Context, private val launcher: Launcher) : FileAccess {
    override fun newest(kind: SharedKind): SharedFile? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            throw ToolError("old_android", "Sharing pictures needs Android 13 or newer.")
        }
        // With access to only some photos, the newest one could be missing.
        context.require(Manifest.permission.READ_MEDIA_IMAGES, "all photos")
        val folder = when (kind) {
            SharedKind.LATEST_PHOTO -> "DCIM/Camera/%"
            SharedKind.LATEST_SCREENSHOT -> "%Screenshots/%"
        }
        val rows = context.contentResolver.query(
            Media.EXTERNAL_CONTENT_URI, arrayOf(Media._ID, Media.DATE_ADDED),
            "${Media.RELATIVE_PATH} LIKE ?", arrayOf(folder), "${Media.DATE_ADDED} DESC",
        ) ?: return null
        return rows.use {
            if (!it.moveToFirst()) return null
            val added = Instant.ofEpochSecond(it.getLong(1))
            SharedFile(it.getLong(0), LocalDateTime.ofInstant(added, ZoneId.systemDefault()))
        }
    }

    override fun picturesNamed(words: List<String>): List<String> {
        val name = Media.DISPLAY_NAME
        val rows = context.contentResolver.query(
            Media.EXTERNAL_CONTENT_URI, arrayOf(name),
            words.joinToString(" AND ") { "$name LIKE ? ESCAPE '!'" },
            words.map { "%${it.replace(Regex("[!%_]"), "!$0")}%" }.toTypedArray(),
            "${Media.DATE_MODIFIED} DESC",
        ) ?: return emptyList()
        return rows.use {
            buildList { while (size < MOST_NAMES && it.moveToNext()) it.getString(0)?.let(::add) }
        }
    }

    override fun share(file: SharedFile) {
        val picture = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, file.id)
        val send = Intent(Intent.ACTION_SEND)
            .setType(context.contentResolver.getType(picture) ?: "image/*")
            .putExtra(Intent.EXTRA_STREAM, picture)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The share screen passes the permission on to the app the user picks.
        send.clipData = ClipData.newRawUri(null, picture)
        launcher.start(Intent.createChooser(send, null))
    }

    private companion object {
        const val MOST_NAMES = 20
    }
}
