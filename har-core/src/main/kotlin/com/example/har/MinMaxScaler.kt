package com.example.har

import java.io.BufferedReader
import java.io.Reader
import java.io.Writer

/**
 * Per-feature linear scaling f' = a_i * f + b_i into [lower, upper] (default [-1, +1]).
 * a_i / b_i come from the min/max of the TRAINING split only and are reused unchanged at runtime
 * (runtime values may fall slightly outside the range; that is expected).
 *
 * Serialised in LibSVM's svm-scale range-file format:
 *     x
 *     <lower> <upper>
 *     <index> <min> <max>      (1-based index, one line per feature)
 * Constant features (min == max) are mapped to 0, matching svm-scale's behaviour of dropping them.
 */
class MinMaxScaler(
    val min: DoubleArray,
    val max: DoubleArray,
    val lower: Double = -1.0,
    val upper: Double = 1.0,
) {
    init {
        require(min.size == max.size) { "min/max size mismatch" }
    }

    val size: Int get() = min.size

    fun transform(features: DoubleArray): DoubleArray {
        require(features.size == size) { "expected $size features, got ${features.size}" }
        return DoubleArray(size) { i ->
            val lo = min[i]; val hi = max[i]
            if (hi == lo) 0.0 else lower + (upper - lower) * (features[i] - lo) / (hi - lo)
        }
    }

    fun write(writer: Writer) {
        val sb = StringBuilder()
        sb.append("x\n").append(lower).append(' ').append(upper).append('\n')
        for (i in 0 until size) sb.append(i + 1).append(' ').append(min[i]).append(' ').append(max[i]).append('\n')
        writer.write(sb.toString())
        writer.flush()
    }

    companion object {
        fun fit(rows: List<DoubleArray>, lower: Double = -1.0, upper: Double = 1.0): MinMaxScaler {
            require(rows.isNotEmpty()) { "cannot fit scaler on an empty set" }
            val n = rows[0].size
            val mn = DoubleArray(n) { Double.POSITIVE_INFINITY }
            val mx = DoubleArray(n) { Double.NEGATIVE_INFINITY }
            for (r in rows) for (i in 0 until n) {
                if (r[i] < mn[i]) mn[i] = r[i]
                if (r[i] > mx[i]) mx[i] = r[i]
            }
            return MinMaxScaler(mn, mx, lower, upper)
        }

        /** Reads an svm-scale range file. [featureCount] sizes the scaler; missing indices are treated as constant. */
        fun read(reader: Reader, featureCount: Int): MinMaxScaler {
            val lines = BufferedReader(reader).readLines().map { it.trim() }.filter { it.isNotEmpty() }
            require(lines.size >= 2 && lines[0] == "x") { "not an svm-scale range file (x-scaling header expected)" }
            val (lo, hi) = lines[1].split(Regex("\\s+")).map { it.toDouble() }
            val mn = DoubleArray(featureCount)
            val mx = DoubleArray(featureCount)
            for (line in lines.drop(2)) {
                val parts = line.split(Regex("\\s+"))
                val idx = parts[0].toInt() - 1
                require(idx in 0 until featureCount) { "feature index ${idx + 1} out of range 1..$featureCount" }
                mn[idx] = parts[1].toDouble()
                mx[idx] = parts[2].toDouble()
            }
            return MinMaxScaler(mn, mx, lo, hi)
        }
    }
}
