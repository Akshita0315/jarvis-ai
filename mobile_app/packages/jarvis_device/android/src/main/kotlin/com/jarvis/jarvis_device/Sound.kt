package com.jarvis.jarvis_device

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import com.jarvis.jarvis_device.policy.MediaKey
import com.jarvis.jarvis_device.policy.Stream
import com.jarvis.jarvis_device.policy.ToolError
import kotlin.math.roundToInt

/** Volume, Do Not Disturb and media keys. */
internal class Sound(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    fun getVolume(stream: Stream): Int {
        val id = stream.id
        val min = audio.getStreamMinVolume(id)
        val range = audio.getStreamMaxVolume(id) - min
        return ((audio.getStreamVolume(id) - min) * 100.0 / range).roundToInt()
    }

    fun setVolume(stream: Stream, percent: Int): Int {
        val id = stream.id
        val min = audio.getStreamMinVolume(id)
        val max = audio.getStreamMaxVolume(id)
        var index = min + ((max - min) * percent / 100.0).roundToInt()
        // Phones have few steps, so a small percentage must not become silence.
        if (percent > 0 && index == min) index = min + 1
        try {
            audio.setStreamVolume(id, index, AudioManager.FLAG_SHOW_UI)
        } catch (_: SecurityException) {
            // Silencing the ringer counts as changing Do Not Disturb.
            throw noDndAccess()
        }
        return getVolume(stream)
    }

    fun setDoNotDisturb(on: Boolean) {
        if (!notifications.isNotificationPolicyAccessGranted) throw noDndAccess()
        notifications.setInterruptionFilter(
            if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY
            else NotificationManager.INTERRUPTION_FILTER_ALL,
        )
    }

    fun press(mediaKey: MediaKey) {
        val key = when (mediaKey) {
            MediaKey.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaKey.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaKey.TOGGLE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaKey.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaKey.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MediaKey.STOP -> KeyEvent.KEYCODE_MEDIA_STOP
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }

    private fun noDndAccess() = ToolError(
        "needs_permission", "Allow Do Not Disturb access in JARVIS setup first.",
    )

    private val Stream.id
        get() = when (this) {
            Stream.MEDIA -> AudioManager.STREAM_MUSIC
            Stream.RING -> AudioManager.STREAM_RING
            Stream.ALARM -> AudioManager.STREAM_ALARM
            Stream.CALL -> AudioManager.STREAM_VOICE_CALL
        }
}
