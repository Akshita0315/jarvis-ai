package com.jarvis.jarvis_device.voice

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The expected numbers come from the laptop's voice/speaker_check.py. */
class SpeakerCheckTest {
    private val expected = File("src/test/resources/speaker/other_speech.txt").readLines()
    private val speech = VoiceFeatures.speechOnly(clip("other_speech"))

    private fun clip(name: String): ShortArray {
        val sound = File("src/test/resources/wakeword/$name.wav").readBytes()
        val samples = ByteBuffer.wrap(sound, 44, sound.size - 44)
            .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(samples.remaining()).also { samples.get(it) }
    }

    private fun numbers(line: Int) = expected[line].split(" ").map { it.toFloat() }.toFloatArray()

    @Test fun `it hears the same as the laptop`() {
        assertEquals(expected[0].toInt(), speech.size)
        val features = VoiceFeatures.of(speech)
        val rows = expected[1].toInt()
        assertEquals(rows * VoiceFeatures.BANDS, features.size)
        for ((line, row) in listOf(2 to 0, 3 to rows / 2)) {
            val start = row * VoiceFeatures.BANDS
            assertArrayEquals(
                numbers(line), features.copyOfRange(start, start + VoiceFeatures.BANDS), 0.002f,
            )
        }
    }

    @Test fun `the real model tells voices apart`() {
        // Not in git, because it is large: python -m voice.speaker_check download
        val file = File("../../../../voice/models/speaker.onnx")
        assumeTrue(file.exists())
        SpeakerModel(file.path).use { model ->
            val other = model.voiceIn(speech)
            assertArrayEquals(numbers(4), other, 0.002f)
            val jarvis = model.voiceIn(VoiceFeatures.speechOnly(clip("hey_jarvis")))
            val check = SpeakerCheck(Voiceprint(jarvis, 0.5f), model::voiceIn)
            assertEquals(Speaker.SURE, check.check(clip("hey_travis")))
            assertEquals(Speaker.OTHER, check.check(clip("other_speech")))
        }
    }

    @Test fun `how sure it must be`() {
        val check = SpeakerCheck(Voiceprint(floatArrayOf(1f, 0f), 0.5f)) { floatArrayOf(1f, 0f) }
        assertEquals(Speaker.USER, check.judge(0.50f, 2f))
        assertEquals(Speaker.USER, check.judge(0.55f, 2f))
        assertEquals(Speaker.SURE, check.judge(0.60f, 2f))
        assertEquals("a lone yes", Speaker.USER, check.judge(0.90f, 0.4f))
        assertEquals(Speaker.UNSURE, check.judge(0.45f, 2f))
        assertEquals(Speaker.OTHER, check.judge(0.20f, 2f))
        assertEquals("a cough", Speaker.OTHER, check.judge(0.90f, 0.1f))
        assertEquals("silence", Speaker.OTHER, check.check(ShortArray(16_000)))
        assertEquals("nothing", Speaker.OTHER, check.check(ShortArray(0)))
    }

    @Test fun `the limit follows the user's own recordings, within a range`() {
        val same = Voiceprint.from(List(5) { floatArrayOf(1f, 0f) })
        assertEquals(0.55f, same.limit, 0.001f)
        val mixed = Voiceprint.from(
            listOf(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), floatArrayOf(0.6f, 0.8f)),
        )
        assertEquals(0.40f, mixed.limit, 0.001f)
        assertEquals(1f, mixed.vector dot mixed.vector, 0.001f)

        val read = Voiceprint.of(mixed.toJson())
        assertArrayEquals(mixed.vector, read.vector, 0f)
        assertEquals(mixed.limit, read.limit, 0f)
    }

    @Test fun `a sentence ends after a pause, and silence gives up`() {
        fun states(vararg parts: Pair<Int, Int>): List<SentenceEnd.State> {
            val end = SentenceEnd()
            return parts.flatMap { (level, frames) ->
                List(frames) { end.next(ShortArray(WakeWord.FRAME) { level.toShort() }) }
            }
        }
        val spoken = states(40 to 10, 3_000 to 20, 40 to 5, 3_000 to 10, 40 to 11)
        assertEquals(SentenceEnd.State.SPEAKING, spoken.last())
        assertEquals(SentenceEnd.State.ENDED, states(40 to 10, 3_000 to 20, 40 to 12).last())
        assertEquals(SentenceEnd.State.NOTHING, states(40 to 62).last())
        assertEquals("a fan", SentenceEnd.State.NOTHING, states(400 to 62).last())
        assertTrue(SentenceEnd.State.ENDED in states(40 to 5, 3_000 to 175))
    }

    @Test fun `the beep does not pass for a sentence`() {
        val end = SentenceEnd()
        fun hear(level: Int, frames: Int) =
            List(frames) { end.next(ShortArray(WakeWord.FRAME) { level.toShort() }) }.last()
        hear(40, 4)
        end.ignoreBeep()
        assertTrue(end.isBeeping)
        hear(40, 1)
        hear(3_000, 2)
        // Two seconds to think, and it still waits for the first word.
        assertEquals(SentenceEnd.State.WAITING, hear(40, 25))
        assertFalse(end.isBeeping)
        assertEquals(SentenceEnd.State.SPEAKING, hear(3_000, 15))
        assertEquals(SentenceEnd.State.ENDED, hear(40, 12))
    }
}
