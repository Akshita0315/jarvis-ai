package com.jarvis.jarvis_device.voice

import kotlin.math.sqrt

/**
 * Notices that someone talks over JARVIS. The phone removes most of JARVIS's
 * own voice from the microphone, but not all of it, so this first learns how
 * loud the rest is and then waits for something clearly louder. Where the
 * phone removes too little, it hears nothing and "Hey JARVIS" still works.
 *
 * It only says that someone spoke, never what they said. Keep one for as long
 * as JARVIS runs: what it learned in one sentence counts in the next, so that
 * short ones can be interrupted too.
 */
internal class Interruption {
    private val levels = ArrayDeque<Float>()

    /** The loudest moment of this sentence, and of the last ones. */
    private var loudest = 0f
    private val before = ArrayDeque<Float>()
    private var learned = 0
    private var frames = 0

    /** Call it when JARVIS starts another sentence. */
    fun nextSentence() {
        if (frames > 0) {
            before.addLast(loudest)
            if (before.size > SENTENCES) before.removeFirst()
            learned += frames
        }
        restart()
    }

    /** The speaker or its volume has changed, so the echo has too. */
    fun forget() {
        before.clear()
        learned = 0
        restart()
    }

    private fun restart() {
        levels.clear()
        loudest = 0f
        frames = 0
    }

    /** Takes the next 80 ms of sound. */
    fun hears(frame: ShortArray): Boolean {
        val level = sqrt(frame.sumOf { it.toDouble() * it } / frame.size).toFloat()
        levels.addLast(level)
        if (levels.size > REMEMBERED) levels.removeFirst()
        frames++
        loudest = maxOf(loudest, level)
        if (levels.size < RECENT || learned + frames < LEARNING + RECENT) return false
        val echo = maxOf(
            levels.subList(0, levels.size - RECENT).maxOrNull() ?: 0f,
            before.maxOrNull() ?: 0f,
        )
        val needed = maxOf(QUIETEST, echo * LOUDER)
        val hears = levels.subList(levels.size - RECENT, levels.size).count { it > needed } >= ENOUGH
        // The user's voice says nothing about the echo.
        if (hears) restart()
        return hears
    }

    /**
     * Measured on synthetic speech: JARVIS's own voice set it off in none of
     * 312 tries, and the user always did when five times as loud as the echo.
     */
    private companion object {
        const val REMEMBERED = 45

        /** Two seconds in all, because a sentence can begin quietly. */
        const val LEARNING = 25
        const val RECENT = 4
        const val SENTENCES = 4

        /** So that a single click is not enough. */
        const val ENOUGH = 2
        const val LOUDER = 2f
        const val QUIETEST = 500f
    }
}
