package com.example.har

/**
 * Resamples one 3-axis sensor stream inside a window [startUs, startUs + W) onto a uniform grid of
 * [HarConfig.BINS] bins (10 ms each, i.e. 100 Hz):
 *
 *  1. every sample is averaged into the bin its timestamp falls in (a box filter, which also acts as
 *     a cheap anti-aliasing step for the ~500 Hz gyroscope),
 *  2. empty bins are filled by linear interpolation between the nearest filled bins (held constant
 *     at the window edges).
 *
 * Because every feature is later computed on this fixed-size grid, feature scales are independent of
 * how many raw samples N fell into the window (slide 7 requirement), and the 100 Hz linear/gravity
 * and 500 Hz gyro streams become directly comparable.
 */
class BinResampler {
    private val sumX = DoubleArray(HarConfig.BINS)
    private val sumY = DoubleArray(HarConfig.BINS)
    private val sumZ = DoubleArray(HarConfig.BINS)
    private val counts = IntArray(HarConfig.BINS)
    private var startUs = 0L

    /** Number of raw samples accepted since [reset]. */
    var sampleCount = 0
        private set

    fun reset(windowStartUs: Long) {
        startUs = windowStartUs
        sumX.fill(0.0); sumY.fill(0.0); sumZ.fill(0.0)
        counts.fill(0)
        sampleCount = 0
    }

    /** Adds one raw sample; samples outside the window are ignored. */
    fun add(tsUs: Long, x: Float, y: Float, z: Float) {
        if (tsUs < startUs) return
        val bin = (tsUs - startUs) / HarConfig.BIN_US
        if (bin >= HarConfig.BINS) return
        val b = bin.toInt()
        sumX[b] += x; sumY[b] += y; sumZ[b] += z
        counts[b]++
        sampleCount++
    }

    /** Fraction of bins that received at least one sample. */
    fun coverage(): Double = counts.count { it > 0 }.toDouble() / HarConfig.BINS

    /**
     * Writes the resampled series into [outX]/[outY]/[outZ] (each of size [HarConfig.BINS]).
     * Returns false (leaving the outputs unspecified) when coverage is below [HarConfig.MIN_BIN_COVERAGE].
     */
    fun resample(outX: DoubleArray, outY: DoubleArray, outZ: DoubleArray): Boolean {
        if (coverage() < HarConfig.MIN_BIN_COVERAGE) return false
        val n = HarConfig.BINS
        var prevFilled = -1
        for (i in 0 until n) {
            if (counts[i] == 0) continue
            val c = counts[i].toDouble()
            outX[i] = sumX[i] / c; outY[i] = sumY[i] / c; outZ[i] = sumZ[i] / c
            if (prevFilled == -1) {
                // Leading empty bins: hold the first value.
                for (j in 0 until i) { outX[j] = outX[i]; outY[j] = outY[i]; outZ[j] = outZ[i] }
            } else if (i - prevFilled > 1) {
                // Interior gap: linear interpolation between the two neighbouring filled bins.
                val span = (i - prevFilled).toDouble()
                for (j in prevFilled + 1 until i) {
                    val t = (j - prevFilled) / span
                    outX[j] = outX[prevFilled] + t * (outX[i] - outX[prevFilled])
                    outY[j] = outY[prevFilled] + t * (outY[i] - outY[prevFilled])
                    outZ[j] = outZ[prevFilled] + t * (outZ[i] - outZ[prevFilled])
                }
            }
            prevFilled = i
        }
        // Trailing empty bins: hold the last value.
        for (j in prevFilled + 1 until n) { outX[j] = outX[prevFilled]; outY[j] = outY[prevFilled]; outZ[j] = outZ[prevFilled] }
        return true
    }
}
