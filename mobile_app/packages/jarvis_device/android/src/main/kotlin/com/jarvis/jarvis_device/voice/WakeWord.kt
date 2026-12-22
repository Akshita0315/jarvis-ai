package com.jarvis.jarvis_device.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.util.Random

/**
 * Finds "Hey JARVIS" in 16 kHz audio, on the phone. This is openWakeWord's
 * streaming method: sound to spectrum, spectrum to speech features, and
 * features to a score. Not safe to use from two threads at once.
 */
internal class WakeWord(loadModel: (String) -> ByteArray) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val spectrumModel = open(loadModel("melspectrogram.onnx"))
    private val featureModel = open(loadModel("embedding_model.onnx"))
    private val phraseModel = open(loadModel("hey_jarvis_v0.1.onnx"))

    private val samples = FloatArray(OVERLAP + FRAME)
    private val spectrum = FloatArray(SPECTRUM_ROWS * BANDS)
    private val features = FloatArray(FEATURE_ROWS * FEATURE_SIZE)

    /** What the features look like when nobody has spoken. */
    private val quiet = FloatArray(features.size)
    private var framesHeard = 0

    init {
        val noise = Random(0)
        reset()
        repeat(FEATURE_ROWS + SPECTRUM_ROWS / ROWS_PER_FRAME) {
            addFeatures(ShortArray(FRAME) { (noise.nextInt(2000) - 1000).toShort() })
        }
        features.copyInto(quiet)
        reset()
    }

    /** Forgets everything heard so far. */
    fun reset() {
        samples.fill(0f)
        spectrum.fill(1f)
        quiet.copyInto(features)
        framesHeard = 0
    }

    /** How sure it is, from 0 to 1, that [frame] ends the phrase. */
    fun score(frame: ShortArray): Float {
        require(frame.size == FRAME)
        addFeatures(frame)
        val score = phraseModel.run(features, 1, FEATURE_ROWS.toLong(), FEATURE_SIZE.toLong())[0]
        return if (++framesHeard <= WARM_UP) 0f else score
    }

    private fun addFeatures(frame: ShortArray) {
        samples.copyInto(samples, 0, FRAME)
        for (i in frame.indices) samples[OVERLAP + i] = frame[i].toFloat()
        val rows = spectrumModel.run(samples, 1, samples.size.toLong())
        for (i in rows.indices) rows[i] = rows[i] / 10 + 2
        spectrum.push(rows)
        features.push(featureModel.run(spectrum, 1, SPECTRUM_ROWS.toLong(), BANDS.toLong(), 1))
    }

    /** Moves everything back and puts [new] at the end. */
    private fun FloatArray.push(new: FloatArray) {
        copyInto(this, 0, new.size)
        new.copyInto(this, size - new.size)
    }

    private fun OrtSession.run(input: FloatArray, vararg shape: Long): FloatArray =
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), shape).use { tensor ->
            run(mapOf(inputNames.first() to tensor)).use { result ->
                val output = (result[0] as OnnxTensor).floatBuffer
                FloatArray(output.remaining()).also { output.get(it) }
            }
        }

    private fun open(model: ByteArray): OrtSession = OrtSession.SessionOptions().use {
        // One small job every 80 ms: more threads would only cost battery.
        it.setIntraOpNumThreads(1)
        it.setInterOpNumThreads(1)
        environment.createSession(model, it)
    }

    override fun close() {
        spectrumModel.close()
        featureModel.close()
        phraseModel.close()
    }

    companion object {
        const val SAMPLE_RATE = 16_000

        /** 80 milliseconds. */
        const val FRAME = 1280

        /** Slightly stricter than on Windows, where "Hey Travis" can reach 0.5. */
        const val THRESHOLD = 0.6f

        private const val OVERLAP = 480
        private const val BANDS = 32
        private const val ROWS_PER_FRAME = 8
        private const val SPECTRUM_ROWS = 76
        private const val FEATURE_ROWS = 16
        private const val FEATURE_SIZE = 96
        private const val WARM_UP = 5
    }
}
