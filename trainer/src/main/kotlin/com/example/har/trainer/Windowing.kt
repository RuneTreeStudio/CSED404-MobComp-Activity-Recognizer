package com.example.har.trainer

import com.example.har.HarConfig
import com.example.har.WindowFeaturizer

/** One labelled window. [block] identifies the 20-s block it lies in (used for split + grouped CV). */
class LabeledWindow(
    val label: Int,
    val startUs: Long,
    val block: Int,
    val isTest: Boolean,
    val features: DoubleArray,
)

class WindowingStats {
    var segments = 0
    var blocks = 0
    var candidateWindows = 0
    var rejectedLowCoverage = 0
}

/**
 * Cuts the continuous recordings into labelled windows with a leakage-free 8:2 train/test split.
 *
 * 1. Segments: each class's recording is split wherever linear-accel timestamps jump by > [MAX_GAP_US]
 *    (pause/resume or separate sessions), so no window ever spans a gap.
 * 2. Blocks: each segment is cut into [BLOCK_US] blocks; every [TEST_EVERY]-th block of a class
 *    (offset by class id) is a TEST block, the rest TRAIN blocks -> ~20 % test, spread over time.
 * 3. Windows (W = 2 s, stride Δ = 1 s) must lie entirely inside one block, so overlapping windows can
 *    never straddle train and test (no leakage through the 50 % window overlap).
 */
object Windowing {
    const val MAX_GAP_US = 100_000L
    const val BLOCK_US = 20_000_000L
    const val TEST_EVERY = 5

    fun build(data: Map<Int, ClassData>, stats: WindowingStats = WindowingStats()): List<LabeledWindow> {
        val out = ArrayList<LabeledWindow>()
        val featurizer = WindowFeaturizer()
        var blockId = 0
        for ((classId, cd) in data) {
            var classBlock = 0
            for ((segStart, segEnd) in segments(cd.sensors[HarConfig.SENSOR_LINEAR].ts)) {
                stats.segments++
                var blockStart = segStart
                while (blockStart + HarConfig.WINDOW_US <= segEnd) {
                    val blockEnd = minOf(blockStart + BLOCK_US, segEnd)
                    val isTest = (classBlock + classId) % TEST_EVERY == 0
                    stats.blocks++
                    var ws = blockStart
                    while (ws + HarConfig.WINDOW_US <= blockEnd) {
                        stats.candidateWindows++
                        val f = featurize(featurizer, cd, ws)
                        if (f == null) stats.rejectedLowCoverage++
                        else out += LabeledWindow(classId, ws, blockId, isTest, f)
                        ws += HarConfig.STRIDE_US
                    }
                    blockStart += BLOCK_US
                    classBlock++
                    blockId++
                }
            }
        }
        return out
    }

    /** Contiguous [start, end] spans of a timestamp series, split at gaps > MAX_GAP_US. */
    fun segments(ts: LongArray): List<Pair<Long, Long>> {
        if (ts.isEmpty()) return emptyList()
        val segs = ArrayList<Pair<Long, Long>>()
        var start = ts[0]
        for (i in 1 until ts.size) {
            val d = ts[i] - ts[i - 1]
            if (d > MAX_GAP_US || d < 0) {
                segs += start to ts[i - 1]
                start = ts[i]
            }
        }
        segs += start to ts[ts.size - 1]
        return segs
    }

    private fun featurize(f: WindowFeaturizer, cd: ClassData, ws: Long): DoubleArray? {
        val we = ws + HarConfig.WINDOW_US
        f.begin(ws)
        for (s in 0 until HarConfig.SENSOR_COUNT) {
            val st = cd.sensors[s]
            val to = st.lowerBound(we)
            for (i in st.lowerBound(ws) until to) f.add(s, st.ts[i], st.x[i], st.y[i], st.z[i])
        }
        return f.features()
    }
}
