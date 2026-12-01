package com.example.har

/**
 * Majority vote over the last [size] predictions (ties go to the most recent label).
 * With the default size of 3, a new label is reported once 2 of the last 3 predictions agree.
 * Suppresses single-window flickers at the cost of ~1 stride of extra latency.
 */
class MajoritySmoother(private val size: Int = HarConfig.SMOOTHING_WINDOW) {
    private val recent = ArrayDeque<Int>()

    fun push(label: Int): Int {
        recent.addLast(label)
        if (recent.size > size) recent.removeFirst()
        val counts = recent.groupingBy { it }.eachCount()
        val best = counts.values.max()
        for (i in recent.indices.reversed()) {
            val l = recent[i]
            if (counts[l] == best) return l
        }
        return label
    }

    fun reset() = recent.clear()
}
