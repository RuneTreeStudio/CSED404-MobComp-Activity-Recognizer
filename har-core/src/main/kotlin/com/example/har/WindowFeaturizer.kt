package com.example.har

/**
 * Turns the raw samples of one window into a feature vector. Used identically by the trainer
 * (samples come from the CSV dataset) and by the phone (samples come from two triple-buffer chunks):
 *
 *     begin(windowStartUs); add(...) for every raw sample; features()
 *
 * Not thread-safe: create one per thread.
 */
class WindowFeaturizer {
    private val resamplers = Array(HarConfig.SENSOR_COUNT) { BinResampler() }
    private val grid = Array(HarConfig.SENSOR_COUNT * 3) { DoubleArray(HarConfig.BINS) }
    private val extractor = FeatureExtractor()

    var windowStartUs = 0L
        private set

    fun begin(windowStartUs: Long) {
        this.windowStartUs = windowStartUs
        for (r in resamplers) r.reset(windowStartUs)
    }

    fun add(sensor: Int, tsUs: Long, x: Float, y: Float, z: Float) {
        resamplers[sensor].add(tsUs, x, y, z)
    }

    /** Adds every sample of a triple-buffer chunk (samples outside the window are ignored). */
    fun addChunk(chunk: Chunk) {
        for (s in 0 until HarConfig.SENSOR_COUNT) {
            val ts = chunk.ts[s]; val x = chunk.x[s]; val y = chunk.y[s]; val z = chunk.z[s]
            for (i in 0 until chunk.count[s]) resamplers[s].add(ts[i], x[i], y[i], z[i])
        }
    }

    /** Raw samples accepted for [sensor] in the current window. */
    fun sampleCount(sensor: Int): Int = resamplers[sensor].sampleCount

    fun coverage(sensor: Int): Double = resamplers[sensor].coverage()

    /** The feature vector, or null if any sensor has too little coverage in this window. */
    fun features(): DoubleArray? {
        for (s in 0 until HarConfig.SENSOR_COUNT) {
            if (!resamplers[s].resample(grid[s * 3], grid[s * 3 + 1], grid[s * 3 + 2])) return null
        }
        return extractor.extract(grid)
    }
}
