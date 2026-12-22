package com.jarvis.jarvis_device.voice

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs the real models. Each .wav is synthetic speech; the .txt beside it holds
 * the scores that openWakeWord 0.6.0 gave for it in Python, one per frame.
 */
class WakeWordTest {
    private val clips = File("src/test/resources/wakeword")
    private val wakeWord = WakeWord { File("src/main/assets/wakeword/$it").readBytes() }

    private fun scores(name: String): List<Float> {
        val sound = File(clips, "$name.wav").readBytes()
        val samples = ByteBuffer.wrap(sound, HEADER, sound.size - HEADER)
            .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return List(samples.remaining() / WakeWord.FRAME) {
            wakeWord.score(ShortArray(WakeWord.FRAME).also { samples.get(it) })
        }
    }

    @Test fun `it agrees with openWakeWord, also after a reset`() {
        for (name in listOf("hey_jarvis", "other_speech", "hey_travis", "hey_jarvis_2")) {
            wakeWord.reset()
            val expected = File(clips, "$name.txt").readLines().map { it.toFloat() }
            val actual = scores(name)
            assertEquals(name, expected.size, actual.size)
            // Before that, scores still depend on the random noise they start from.
            for (i in 20 until actual.size) assertEquals("$name $i", expected[i], actual[i], 0.01f)
        }
    }

    @Test fun `it wakes for its name only`() {
        for ((name, wakes) in mapOf(
            "hey_jarvis" to true, "hey_jarvis_2" to true, "hey_travis" to false, "other_speech" to false,
        )) {
            wakeWord.reset()
            assertEquals(name, wakes, scores(name).max() >= WakeWord.THRESHOLD)
        }
    }

    @Test fun `it is fast enough to listen all the time`() {
        scores("other_speech")
        val start = System.nanoTime()
        val frames = scores("other_speech").size
        val each = (System.nanoTime() - start) / 1e6 / frames
        println("wake word: %.2f ms for every 80 ms of sound".format(each))
        assertTrue("$each ms", each < 40)
    }

    private companion object {
        const val HEADER = 44
    }
}
