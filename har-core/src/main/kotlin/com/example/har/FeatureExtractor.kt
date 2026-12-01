package com.example.har

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Computes the feature vector of one window from the resampled 9-axis grid
 * (lin x/y/z, grav x/y/z, gyro x/y/z; each [HarConfig.BINS] points at [HarConfig.GRID_HZ]).
 *
 * Layout (81 features):
 *  - 12 channels = for each sensor (lin, grav, gyro): x, y, z and the vector magnitude |s|.
 *    Per channel, 6 features: mean, std, min, max, spectral entropy, dominant frequency  -> 72
 *  - per sensor, Pearson correlation of the axis pairs (x,y), (x,z), (y,z)                -> 9
 *
 * Spectral features use a DFT of the mean-removed series over bins k = 1..N/2:
 *  P[k] = |X[k]|^2,  p[k] = P[k] / sum(P),
 *  spectral entropy = -sum p[k] ln p[k] / ln(N/2)   (normalised to [0, 1]),
 *  dominant frequency = argmax_k P[k] * (GRID_HZ / N)  (0.5 Hz resolution).
 * Note: by Parseval, mean and std together carry the "total energy" feature of Bao & Intille.
 *
 * The extractor is stateless apart from precomputed tables and scratch buffers, so one instance must
 * not be shared between threads (each thread creates its own).
 */
class FeatureExtractor {
    companion object {
        private const val PER_CHANNEL = 6
        const val CHANNELS = 12
        const val FEATURE_COUNT = CHANNELS * PER_CHANNEL + HarConfig.SENSOR_COUNT * 3 // 81

        private val CHANNEL_STATS = listOf("mean", "std", "min", "max", "spec_entropy", "dom_freq_hz")
        private val AXES = listOf("x", "y", "z", "mag")
        private val PAIRS = listOf("xy", "xz", "yz")

        /** Human-readable name of every feature, index i -> LibSVM feature index i+1. */
        val featureNames: List<String> = buildList {
            for (s in HarConfig.SENSOR_NAMES) for (a in AXES) for (st in CHANNEL_STATS) add("${s}_${a}_$st")
            for (s in HarConfig.SENSOR_NAMES) for (p in PAIRS) add("${s}_corr_$p")
        }

        private const val EPS = 1e-12
    }

    private val n = HarConfig.BINS
    private val half = n / 2
    private val cosTable = DoubleArray(n) { cos(2.0 * PI * it / n) }
    private val sinTable = DoubleArray(n) { sin(2.0 * PI * it / n) }
    private val centered = DoubleArray(n)
    private val power = DoubleArray(half + 1)
    private val magnitude = Array(HarConfig.SENSOR_COUNT) { DoubleArray(n) }

    /** @param grid 9 arrays in sensor-major order: lin x,y,z, grav x,y,z, gyro x,y,z. */
    fun extract(grid: Array<DoubleArray>): DoubleArray {
        require(grid.size == HarConfig.SENSOR_COUNT * 3) { "expected 9 axes, got ${grid.size}" }
        val out = DoubleArray(FEATURE_COUNT)
        var k = 0
        for (s in 0 until HarConfig.SENSOR_COUNT) {
            val x = grid[s * 3]; val y = grid[s * 3 + 1]; val z = grid[s * 3 + 2]
            val mag = magnitude[s]
            for (i in 0 until n) mag[i] = sqrt(x[i] * x[i] + y[i] * y[i] + z[i] * z[i])
            for (channel in arrayOf(x, y, z, mag)) {
                k = channelFeatures(channel, out, k)
            }
        }
        for (s in 0 until HarConfig.SENSOR_COUNT) {
            val x = grid[s * 3]; val y = grid[s * 3 + 1]; val z = grid[s * 3 + 2]
            out[k++] = pearson(x, y)
            out[k++] = pearson(x, z)
            out[k++] = pearson(y, z)
        }
        check(k == FEATURE_COUNT)
        return out
    }

    private fun channelFeatures(v: DoubleArray, out: DoubleArray, start: Int): Int {
        var k = start
        var sum = 0.0
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        for (value in v) {
            sum += value
            if (value < min) min = value
            if (value > max) max = value
        }
        val mean = sum / n
        var sq = 0.0
        for (i in 0 until n) {
            val d = v[i] - mean
            centered[i] = d
            sq += d * d
        }
        val std = sqrt(sq / n)

        // Power spectrum of the mean-removed series, bins 1..N/2 (plain DFT: 200 x 100 per channel).
        var total = 0.0
        var domBin = 0
        var domPower = 0.0
        for (f in 1..half) {
            var re = 0.0
            var im = 0.0
            var idx = 0
            for (t in 0 until n) {
                re += centered[t] * cosTable[idx]
                im -= centered[t] * sinTable[idx]
                idx += f
                if (idx >= n) idx -= n
            }
            val p = re * re + im * im
            power[f] = p
            total += p
            if (p > domPower) { domPower = p; domBin = f }
        }
        var entropy = 0.0
        if (total > EPS) {
            for (f in 1..half) {
                val p = power[f] / total
                if (p > 0.0) entropy -= p * ln(p)
            }
            entropy /= ln(half.toDouble())
        } else {
            domBin = 0
        }

        out[k++] = mean
        out[k++] = std
        out[k++] = min
        out[k++] = max
        out[k++] = entropy
        out[k++] = domBin * HarConfig.GRID_HZ / n
        return k
    }

    private fun pearson(a: DoubleArray, b: DoubleArray): Double {
        var ma = 0.0; var mb = 0.0
        for (i in 0 until n) { ma += a[i]; mb += b[i] }
        ma /= n; mb /= n
        var cov = 0.0; var va = 0.0; var vb = 0.0
        for (i in 0 until n) {
            val da = a[i] - ma; val db = b[i] - mb
            cov += da * db; va += da * da; vb += db * db
        }
        val denom = sqrt(va) * sqrt(vb)
        return if (denom < EPS) 0.0 else cov / denom
    }
}
