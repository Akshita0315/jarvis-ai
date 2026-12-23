package com.jarvis.jarvis_device.voice

import kotlin.math.sqrt

/**
 * Notices that someone talks over JARVIS. The phone removes most of JARVIS's
 * own voice from the microphone, but not all of it, so this first learns how
 * loud the rest is and then waits for something clearly louder. Where the
 * phone removes too little, it hears nothing and "Hey JARVIS" still works.
 *
 * It only says that someone spoke, never what they said.
 */
internal class Interruption {
    private val levels = ArrayDeque<Float>()

    /** Takes the next 80 ms of sound. */
    fun hears(frame: ShortArray): Boolean {
        levels.addLast(sqrt(frame.sumOf { it.toDouble() * it } / frame.size).toFloat())
        if (levels.size > REMEMBERED) levels.removeFirst()
        if (levels.size < LEARNING + RECENT) return false
        val echo = levels.subList(0, levels.size - RECENT).max()
        val needed = maxOf(QUIETEST, echo * LOUDER)
        return levels.subList(levels.size - RECENT, levels.size).count { it > needed } >= ENOUGH
    }

    /**
     * Measured on synthetic speech: JARVIS's own voice set it off in none of
     * 312 tries, and the user always did when five times as loud as the echo.
     */
    private companion object {
        const val REMEMBERED = 45

        /** Two seconds, because a sentence can begin quietly. */
        const val LEARNING = 25
        const val RECENT = 4

        /** So that a single click is not enough. */
        const val ENOUGH = 2
        const val LOUDER = 2f
        const val QUIETEST = 500f
    }
}
