package com.jarvis.jarvis_device.voice

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uses real speech clips: one as JARVIS's own voice, another as the user. */
class InterruptionTest {
    private val jarvis = loud(clip("other_speech"), 1f)
    private val user = loud(clip("hey_travis"), 1f)

    private fun clip(name: String): FloatArray {
        val sound = File("src/test/resources/wakeword/$name.wav").readBytes()
        val samples = ByteBuffer.wrap(sound, 44, sound.size - 44)
            .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val all = FloatArray(samples.remaining()) { samples.get(it).toFloat() }
        // The clips begin and end with two seconds of silence.
        return all.copyOfRange(
            all.indexOfFirst { kotlin.math.abs(it) > 200 }, all.indexOfLast { kotlin.math.abs(it) > 200 },
        )
    }

    /** Scaled so that its loudest sample is [peak]. */
    private fun loud(sound: FloatArray, peak: Float): FloatArray {
        val now = sound.maxOf { kotlin.math.abs(it) }
        return FloatArray(sound.size) { sound[it] / now * peak }
    }

    /** Whether [echo] of JARVIS's voice, with the user from 4 seconds on, interrupts it. */
    private fun interrupts(echo: Float, voice: Float, noise: Float = 30f): Boolean {
        val random = Random(1)
        val detector = Interruption()
        val start = 4 * WakeWord.SAMPLE_RATE
        val sound = ShortArray(start + user.size) { i ->
            val spoken = if (i >= start) user[i - start] * voice else 0f
            val sum = jarvis[i % jarvis.size] * echo + spoken + random.nextGaussian() * noise
            sum.coerceIn(-32768.0, 32767.0).toInt().toShort()
        }
        return sound.toList().chunked(WakeWord.FRAME).filter { it.size == WakeWord.FRAME }
            .any { detector.hears(it.toShortArray()) }
    }

    @Test fun `its own voice never interrupts it, however loud`() {
        for (echo in listOf(0f, 200f, 1_000f, 4_000f, 12_000f, 30_000f)) {
            assertFalse("echo $echo", interrupts(echo, voice = 0f))
        }
    }

    @Test fun `the user does, when most of the echo is removed`() {
        for (echo in listOf(0f, 500f, 2_000f)) {
            assertTrue("echo $echo", interrupts(echo, voice = 12_000f))
        }
        assertTrue("with a fan on", interrupts(500f, voice = 12_000f, noise = 200f))
    }

    @Test fun `it stays quiet when the echo drowns the user, and for a click`() {
        assertFalse(interrupts(20_000f, voice = 4_000f))
        val detector = Interruption()
        val quiet = ShortArray(WakeWord.FRAME)
        val click = ShortArray(WakeWord.FRAME) { 9_000 }
        repeat(40) { assertFalse(detector.hears(quiet)) }
        assertFalse(detector.hears(click))
        repeat(20) { assertFalse(detector.hears(quiet)) }
    }
}
