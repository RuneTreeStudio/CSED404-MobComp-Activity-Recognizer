package com.example.har

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class FeatureExtractorTest {

    private fun idx(name: String) = FeatureExtractor.featureNames.indexOf(name).also { require(it >= 0) { name } }

    /** Feeds synthetic signals sampled at the given per-sensor rates into a WindowFeaturizer. */
    private fun featurize(
        rateHz: IntArray = intArrayOf(100, 100, 500),
        startUs: Long = 1_000_000_000L,
        signal: (sensor: Int, axis: Int, tSec: Double) -> Double,
    ): DoubleArray? {
        val f = WindowFeaturizer()
        f.begin(startUs)
        for (s in 0 until HarConfig.SENSOR_COUNT) {
            val periodUs = 1_000_000L / rateHz[s]
            var ts = startUs + 3_000L * (s + 1) // small per-sensor phase offset, like real sensors
            while (ts < startUs + HarConfig.WINDOW_US) {
                val t = (ts - startUs) / 1e6
                f.add(s, ts, signal(s, 0, t).toFloat(), signal(s, 1, t).toFloat(), signal(s, 2, t).toFloat())
                ts += periodUs
            }
        }
        return f.features()
    }

    @Test
    fun featureCountAndNames() {
        assertEquals(81, FeatureExtractor.FEATURE_COUNT)
        assertEquals(81, FeatureExtractor.featureNames.size)
        assertEquals(81, FeatureExtractor.featureNames.toSet().size)
    }

    @Test
    fun sineGivesExpectedMeanStdAndDominantFrequency() {
        val amp = 3.0
        val f = featurize { s, axis, t -> if (s == 0 && axis == 0) 1.5 + amp * sin(2 * PI * 2.0 * t) else 0.0 }!!
        assertEquals(1.5, f[idx("lin_x_mean")], 0.02)
        assertEquals(amp / sqrt(2.0), f[idx("lin_x_std")], 0.05)
        assertEquals(2.0, f[idx("lin_x_dom_freq_hz")], 1e-9)
        // A pure tone concentrates the spectrum -> low normalised entropy.
        assertTrue(f[idx("lin_x_spec_entropy")] < 0.3)
        // Constant channel: no spectrum, entropy and dominant frequency reported as 0.
        assertEquals(0.0, f[idx("grav_x_spec_entropy")], 0.0)
        assertEquals(0.0, f[idx("grav_x_dom_freq_hz")], 0.0)
    }

    @Test
    fun correlationOfScaledAndNegatedAxes() {
        val f = featurize { _, axis, t ->
            val base = sin(2 * PI * 1.3 * t) + 0.3 * sin(2 * PI * 4.1 * t)
            when (axis) { 0 -> base; 1 -> 2 * base; else -> -base }
        }!!
        for (s in HarConfig.SENSOR_NAMES) {
            assertEquals(1.0, f[idx("${s}_corr_xy")], 1e-6)
            assertEquals(-1.0, f[idx("${s}_corr_xz")], 1e-6)
        }
    }

    @Test
    fun constantAxesHaveZeroCorrelation() {
        val f = featurize { _, _, _ -> 9.81 }!!
        assertEquals(0.0, f[idx("grav_corr_xy")], 0.0)
        assertEquals(0.0, f[idx("lin_x_std")], 1e-6)
    }

    @Test
    fun featuresAreIndependentOfSamplingRate() {
        // Same underlying motion, sampled at 100 Hz vs 500 Hz: features must agree (slide 7: no N-dependence).
        val signal = { s: Int, axis: Int, t: Double ->
            (s + 1) * sin(2 * PI * (1.0 + axis) * t + axis) + 0.5 * axis
        }
        val slow = featurize(intArrayOf(100, 100, 100), signal = signal)!!
        val fast = featurize(intArrayOf(500, 500, 500), signal = signal)!!
        for (i in slow.indices) {
            val name = FeatureExtractor.featureNames[i]
            val tol = if (name.endsWith("dom_freq_hz")) 1e-9 else 0.03 * maxOf(1.0, abs(slow[i]))
            assertEquals(name, slow[i], fast[i], tol)
        }
    }

    @Test
    fun windowWithMissingSensorIsRejected() {
        val f = WindowFeaturizer()
        f.begin(0L)
        // Only linear + gravity, gyro silent -> coverage 0 -> rejected.
        var ts = 0L
        while (ts < HarConfig.WINDOW_US) {
            f.add(HarConfig.SENSOR_LINEAR, ts, 1f, 1f, 1f)
            f.add(HarConfig.SENSOR_GRAVITY, ts, 1f, 1f, 1f)
            ts += 10_000L
        }
        assertNull(f.features())
    }

    @Test
    fun resamplerInterpolatesGapsAndHoldsEdges() {
        val r = BinResampler()
        r.reset(0L)
        // Fill every bin except 50..59 (a 100 ms gap) and the first 5 bins.
        for (b in 5 until HarConfig.BINS) {
            if (b in 50..59) continue
            r.add(b * HarConfig.BIN_US + 1, b.toFloat(), 0f, 0f)
        }
        val x = DoubleArray(HarConfig.BINS); val y = DoubleArray(HarConfig.BINS); val z = DoubleArray(HarConfig.BINS)
        assertTrue(r.resample(x, y, z))
        assertEquals(5.0, x[0], 1e-9) // leading hold
        for (b in 50..59) assertEquals(b.toDouble(), x[b], 1e-9) // linear ramp reconstructed exactly
        assertNotNull(x)
    }
}
