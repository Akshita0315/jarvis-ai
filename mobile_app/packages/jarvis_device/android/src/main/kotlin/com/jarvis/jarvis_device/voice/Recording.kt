package com.jarvis.jarvis_device.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/**
 * Records one sentence, in memory only. [onFrame] gets the sound as it comes
 * and [onEnd] all of it, or null when nobody spoke or the microphone failed.
 * Both run on this thread. Nothing is called after [close].
 */
internal class Recording(
    private val onFrame: (ShortArray) -> Unit = {},
    private val onEnd: (ShortArray?) -> Unit,
) : Thread("sentence") {
    @Volatile private var isOpen = true
    private val sound = ShortArray(SentenceEnd.LONGEST * WakeWord.FRAME)
    private var size = 0
    private val end = SentenceEnd()

    /** Keeps the beep that comes now out of [soFar], and from passing for speech. */
    fun ignoreBeep() = end.ignoreBeep()

    /** Everything recorded so far. */
    fun soFar(): ShortArray = synchronized(sound) { sound.copyOf(size) }

    fun close() {
        isOpen = false
    }

    @SuppressLint("MissingPermission") // Checked before JARVIS listens at all.
    override fun run() {
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, WakeWord.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, WakeWord.FRAME * 2 * 8,
        )
        var state = SentenceEnd.State.NOTHING
        try {
            if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                recorder.startRecording()
                state = record(recorder)
            }
        } catch (_: IllegalStateException) {
            state = SentenceEnd.State.NOTHING
        } finally {
            recorder.release()
        }
        if (isOpen) onEnd(if (state == SentenceEnd.State.ENDED) soFar() else null)
    }

    private fun record(recorder: AudioRecord): SentenceEnd.State {
        val frame = ShortArray(WakeWord.FRAME)
        while (isOpen && recorder.read(frame, 0, frame.size) == frame.size) {
            if (!end.isBeeping) synchronized(sound) {
                if (size + frame.size > sound.size) return SentenceEnd.State.ENDED
                frame.copyInto(sound, size)
                size += frame.size
            }
            onFrame(frame)
            val state = end.next(frame)
            if (state == SentenceEnd.State.ENDED || state == SentenceEnd.State.NOTHING) return state
        }
        return SentenceEnd.State.NOTHING
    }
}
