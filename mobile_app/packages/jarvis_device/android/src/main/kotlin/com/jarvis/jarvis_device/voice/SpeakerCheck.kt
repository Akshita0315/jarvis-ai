package com.jarvis.jarvis_device.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/** Whose voice it was. [SURE] is needed for a yes to something risky. */
internal enum class Speaker { OTHER, UNSURE, USER, SURE }

/** What is kept of the user's voice: numbers and no sound. */
internal class Voiceprint(val vector: FloatArray, val limit: Float) {
    fun toJson() = JSONObject()
        .put("vector", JSONArray(vector.map { it.toDouble() })).put("limit", limit.toDouble())
        .toString()

    companion object {
        /** Similarity runs from -1 to 1. The limit fits the user's own recordings. */
        private const val LOWEST_LIMIT = 0.40f
        private const val HIGHEST_LIMIT = 0.55f

        fun of(json: String): Voiceprint = JSONObject(json).let { saved ->
            val vector = saved.getJSONArray("vector")
            Voiceprint(
                FloatArray(vector.length()) { vector.getDouble(it).toFloat() },
                saved.getDouble("limit").toFloat(),
            )
        }

        /** From several recordings of the user. */
        fun from(voices: List<FloatArray>): Voiceprint {
            // How well each recording is recognized from the others.
            val scores = voices.map { one -> one dot mean(voices.filter { it !== one }) }
            val average = scores.average()
            val spread = sqrt(scores.sumOf { (it - average) * (it - average) } / scores.size)
            val limit = (average - 2.5 * spread - 0.05).toFloat()
            return Voiceprint(mean(voices), limit.coerceIn(LOWEST_LIMIT, HIGHEST_LIMIT))
        }

        fun mean(voices: List<FloatArray>) =
            FloatArray(voices.first().size) { i -> voices.map { it[i] }.average().toFloat() }
                .normalized()
    }
}

internal infix fun FloatArray.dot(other: FloatArray): Float {
    require(size == other.size)
    var sum = 0f
    for (i in indices) sum += this[i] * other[i]
    return sum
}

private fun FloatArray.normalized(): FloatArray {
    val length = sqrt(this dot this)
    return FloatArray(size) { this[it] / length }
}

/**
 * Decides whether a recording is the user's voice, on the phone. The laptop's
 * voice/speaker_check.py does the same with the same limits. A good recording
 * of the user can fool it, so it never replaces asking before something risky.
 */
internal class SpeakerCheck(private val user: Voiceprint, private val model: (FloatArray) -> FloatArray) {
    /** How alike the last voice was. For the log, to see why someone was not heard. */
    @Volatile var lastScore = 0f
        private set

    fun check(sound: ShortArray): Speaker {
        lastScore = 0f
        val speech = VoiceFeatures.speechOnly(sound)
        val seconds = speech.size.toFloat() / WakeWord.SAMPLE_RATE
        if (seconds < SHORTEST_COMMAND) return Speaker.OTHER
        lastScore = model(speech) dot user.vector
        return judge(lastScore, seconds)
    }

    fun judge(score: Float, seconds: Float): Speaker = when {
        // A cough or a door gets no answer.
        seconds < SHORTEST_COMMAND -> Speaker.OTHER
        // A lone "yes" is too short to be sure about anyone.
        score >= user.limit + STRICTER_BY && seconds >= SHORTEST_YES -> Speaker.SURE
        score >= user.limit -> Speaker.USER
        score >= user.limit - UNSURE_WITHIN -> Speaker.UNSURE
        else -> Speaker.OTHER
    }

    private companion object {
        const val STRICTER_BY = 0.08f
        const val UNSURE_WITHIN = 0.12f
        const val SHORTEST_COMMAND = 0.3f
        const val SHORTEST_YES = 0.6f
    }
}

/** WeSpeaker ResNet34-LM: turns speech into a vector of length 1 that tells voices apart. */
internal class SpeakerModel(model: String) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(2)
        environment.createSession(model, it)
    }

    fun voiceIn(speech: FloatArray): FloatArray {
        val features = VoiceFeatures.of(speech)
        val shape = longArrayOf(1, features.size.toLong() / VoiceFeatures.BANDS, VoiceFeatures.BANDS.toLong())
        return OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), shape).use { input ->
            session.run(mapOf("feats" to input)).use { result ->
                val output = (result[0] as OnnxTensor).floatBuffer
                FloatArray(output.remaining()).also { output.get(it) }.normalized()
            }
        }
    }

    override fun close() = session.close()
}

/** Kaldi-style log mel features, as the model was trained on. */
internal object VoiceFeatures {
    const val BANDS = 80
    private const val WINDOW = 400
    private const val STEP = 160
    private const val SIZE = 512
    private const val SMALLEST = 1.1920929e-7

    private val hamming = DoubleArray(WINDOW) { 0.54 - 0.46 * cos(2 * PI * it / (WINDOW - 1)) }
    private val filters: Array<DoubleArray> = run {
        fun mel(hertz: Double) = 1127.0 * ln(1.0 + hertz / 700.0)
        val low = mel(20.0)
        val high = mel(8000.0)
        val edges = DoubleArray(BANDS + 2) { low + (high - low) * it / (BANDS + 1) }
        Array(BANDS) { band ->
            DoubleArray(SIZE / 2 + 1) { bin ->
                val at = mel(bin.toDouble() * WakeWord.SAMPLE_RATE / SIZE)
                val rise = (at - edges[band]) / (edges[band + 1] - edges[band])
                val fall = (edges[band + 2] - at) / (edges[band + 2] - edges[band + 1])
                max(0.0, min(rise, fall))
            }
        }
    }

    /** Leaves out the quiet parts. */
    fun speechOnly(sound: ShortArray): FloatArray {
        val size = WakeWord.SAMPLE_RATE / 50
        val count = sound.size / size
        if (count == 0) return FloatArray(0)
        val levels = DoubleArray(count) { frame ->
            sqrt((0 until size).sumOf { i -> sound[frame * size + i].toDouble().let { it * it } } / size)
        }
        val sorted = levels.sortedArray()
        val place = 0.95 * (count - 1)
        val below = sorted[place.toInt()]
        val loudest = below + (sorted[min(place.toInt() + 1, count - 1)] - below) * (place - place.toInt())
        val limit = max(60.0, 0.08 * loudest)
        // Three frames more on each side keep the soft starts and ends of words.
        val kept = (0 until count).filter { frame ->
            (max(0, frame - 3)..min(count - 1, frame + 3)).any { levels[it] > limit }
        }
        return FloatArray(kept.size * size) { sound[kept[it / size] * size + it % size].toFloat() }
    }

    /** One row of [BANDS] numbers for every 10 ms. */
    fun of(speech: FloatArray): FloatArray {
        val rows = if (speech.size < WINDOW) 0 else (speech.size - WINDOW) / STEP + 1
        val result = Array(rows) { row -> bands(speech, row * STEP) }
        val average = DoubleArray(BANDS) { band -> result.sumOf { it[band] } / max(rows, 1) }
        return FloatArray(rows * BANDS) { (result[it / BANDS][it % BANDS] - average[it % BANDS]).toFloat() }
    }

    private fun bands(speech: FloatArray, start: Int): DoubleArray {
        var average = 0.0
        for (i in 0 until WINDOW) average += speech[start + i]
        average /= WINDOW
        val real = DoubleArray(SIZE)
        for (i in 0 until WINDOW) {
            val now = speech[start + i] - average
            val before = speech[start + max(i - 1, 0)] - average
            real[i] = (now - 0.97 * before) * hamming[i]
        }
        val imaginary = DoubleArray(SIZE)
        transform(real, imaginary)
        return DoubleArray(BANDS) { band ->
            var sum = 0.0
            for (bin in 0..SIZE / 2) {
                val weight = filters[band][bin]
                if (weight > 0) sum += weight * (real[bin] * real[bin] + imaginary[bin] * imaginary[bin])
            }
            ln(max(sum, SMALLEST))
        }
    }

    /** A Fourier transform in place, for sizes that are a power of two. */
    private fun transform(real: DoubleArray, imaginary: DoubleArray) {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                real[i] = real[j].also { real[j] = real[i] }
                imaginary[i] = imaginary[j].also { imaginary[j] = imaginary[i] }
            }
        }
        var length = 2
        while (length <= SIZE) {
            for (k in 0 until length / 2) {
                val angle = -2 * PI * k / length
                val c = cos(angle)
                val s = sin(angle)
                for (i in k until SIZE step length) {
                    val other = i + length / 2
                    val re = real[other] * c - imaginary[other] * s
                    val im = real[other] * s + imaginary[other] * c
                    real[other] = real[i] - re
                    imaginary[other] = imaginary[i] - im
                    real[i] += re
                    imaginary[i] += im
                }
            }
            length *= 2
        }
    }
}
