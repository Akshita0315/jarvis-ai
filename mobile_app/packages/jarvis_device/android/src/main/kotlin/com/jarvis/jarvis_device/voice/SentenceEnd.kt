package com.jarvis.jarvis_device.voice

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Finds where one sentence ends, from how loud it is. */
internal class SentenceEnd {
    enum class State { WAITING, SPEAKING, ENDED, NOTHING }

    private var quietest = Double.MAX_VALUE
    private var frames = 0
    private var loud = 0
    private var silent = 0
    private var state = State.WAITING
    @Volatile private var beep = 0

    /** Whether the next sound may hold our own beep. */
    val isBeeping get() = beep > 0

    /** We are about to beep. That is not the user, and says nothing about them. */
    fun ignoreBeep() {
        beep = BEEP
    }

    /** Takes the next 80 ms of sound. */
    fun next(frame: ShortArray): State {
        if (isBeeping) {
            beep--
            return state
        }
        val level = sqrt(frame.sumOf { it.toDouble() * it } / frame.size)
        quietest = min(quietest, max(level, 1.0))
        val isLoud = level > max(LOWEST, quietest * LOUDER)
        frames++
        when (state) {
            State.WAITING -> {
                loud = if (isLoud) loud + 1 else 0
                if (loud >= 2) state = State.SPEAKING
                else if (frames >= PATIENCE) state = State.NOTHING
            }
            State.SPEAKING -> {
                silent = if (isLoud) 0 else silent + 1
                if (silent >= PAUSE || frames >= LONGEST) state = State.ENDED
            }
            State.ENDED, State.NOTHING -> Unit
        }
        return state
    }

    companion object {
        private const val LOWEST = 250.0
        private const val LOUDER = 3.0

        /** 5 seconds without a word, 1 second of silence after one, and 14 in all. */
        private const val PATIENCE = 62
        private const val PAUSE = 12
        const val LONGEST = 175

        /** 0.4 seconds: the beep takes 0.1, and a while to come out and be recorded. */
        const val BEEP = 5
    }
}
