package com.example.har

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * One Δ-long (1 s) slice of raw samples for all three sensors. Arrays are preallocated, so the sensor
 * thread never allocates while sampling.
 */
class Chunk internal constructor(capacity: IntArray) {
    val ts: Array<LongArray> = Array(HarConfig.SENSOR_COUNT) { LongArray(capacity[it]) }
    val x: Array<FloatArray> = Array(HarConfig.SENSOR_COUNT) { FloatArray(capacity[it]) }
    val y: Array<FloatArray> = Array(HarConfig.SENSOR_COUNT) { FloatArray(capacity[it]) }
    val z: Array<FloatArray> = Array(HarConfig.SENSOR_COUNT) { FloatArray(capacity[it]) }
    val count = IntArray(HarConfig.SENSOR_COUNT)

    /** Monotonic sequence number; consecutive numbers + touching time ranges => contiguous chunks. */
    var seq: Long = -1L
        private set
    var startUs: Long = 0L
        private set
    var endUs: Long = 0L
        private set

    internal fun reset(seq: Long, startUs: Long, endUs: Long) {
        this.seq = seq; this.startUs = startUs; this.endUs = endUs
        count.fill(0)
    }

    internal fun add(sensor: Int, tsUs: Long, vx: Float, vy: Float, vz: Float): Boolean {
        val i = count[sensor]
        if (i >= ts[sensor].size) return false
        ts[sensor][i] = tsUs; x[sensor][i] = vx; y[sensor][i] = vy; z[sensor][i] = vz
        count[sensor] = i + 1
        return true
    }
}

/**
 * Triple buffering between the sensor (monitoring) thread and the inference (processing) thread.
 *
 * Exactly three chunks exist. In steady state the sensor thread fills one ("monitoring") while the
 * inference thread processes the window formed by the other two ("processing" = previous + latest
 * chunk = W = 2 s, advanced by Δ = 1 s each time):
 *
 *     buf#1 buf#2 | buf#3      ->      buf#2 buf#3 | buf#1      ->  ...
 *     processing  | monitoring         processing  | monitoring
 *
 * Hand-off happens only through two lock-free-for-the-producer queues (`ready`, `free`), which also
 * give the happens-before ordering between threads; a chunk is owned by exactly one thread at a time.
 *
 * The sensor thread NEVER blocks: when the processor falls behind and no free chunk is available at a
 * chunk boundary, the oldest unprocessed chunk is reclaimed and overwritten (a frame drop). The
 * consumer detects the resulting discontinuity and skips that window instead of mixing data.
 */
class TripleBuffer(
    private val chunkUs: Long = HarConfig.STRIDE_US,
    capacity: IntArray = intArrayOf(1024, 1024, 4096),
) {
    private val chunks = List(3) { Chunk(capacity) }
    private val free = ArrayBlockingQueue<Chunk>(3).apply { addAll(chunks) }
    private val ready = ArrayBlockingQueue<Chunk>(3)

    // ---- producer (sensor thread) state; touched only by the sensor thread ----
    private var active: Chunk? = null
    private var nextSeq = 0L
    private var lastEndUs = Long.MIN_VALUE

    /** Chunks overwritten before processing because the processor was behind (frame drops). */
    val droppedChunks = AtomicLong()

    /** Samples discarded because a chunk's per-sensor capacity was exhausted (should stay 0). */
    val overflowSamples = AtomicLong()

    // ------------------------------------------------------------------ producer side

    /** Called from the sensor thread for every sensor event. O(1), allocation-free, never blocks. */
    fun write(sensor: Int, tsUs: Long, x: Float, y: Float, z: Float) {
        var a = active
        if (a != null && tsUs >= a.endUs) {
            // Chunk boundary: publish the finished chunk to the processor.
            lastEndUs = a.endUs
            ready.offer(a) // cannot fail: at most 3 chunks exist and the queue holds 3
            active = null
            a = null
        }
        if (a == null) a = openChunk(tsUs) ?: return
        if (!a.add(sensor, tsUs, x, y, z)) overflowSamples.incrementAndGet()
    }

    private fun openChunk(tsUs: Long): Chunk? {
        val c = free.poll()
            ?: ready.poll()?.also { droppedChunks.incrementAndGet() } // processor behind: drop the oldest
            ?: free.poll() // processor just moved ready -> free between our two polls
            ?: return null // transient; the next sample retries
        // Continue the chunk grid if this sample falls into the next slot; otherwise (first chunk or a
        // sensor gap) start a new grid here. A new grid is never "contiguous" with the previous chunk.
        val start = if (lastEndUs != Long.MIN_VALUE && tsUs >= lastEndUs && tsUs < lastEndUs + chunkUs) lastEndUs else tsUs
        c.reset(nextSeq++, start, start + chunkUs)
        active = c
        return c
    }

    // ------------------------------------------------------------------ consumer side

    /** Takes the next completed chunk (consumer thread), or null on timeout. */
    fun takeReady(timeoutMs: Long): Chunk? = ready.poll(timeoutMs, TimeUnit.MILLISECONDS)

    /** Returns a chunk to the free pool (consumer thread). */
    fun release(chunk: Chunk) {
        free.offer(chunk)
    }

    /**
     * Consumer loop; runs on the calling (processing) thread until [isRunning] returns false.
     * For every pair of contiguous chunks (prev, latest) it calls [onWindow] -> a W = 2Δ window,
     * advanced by Δ. Non-contiguous pairs (after a frame drop or a sensor gap) call [onSkip].
     */
    fun consume(
        isRunning: () -> Boolean,
        onWindow: (prev: Chunk, latest: Chunk) -> Unit,
        onSkip: () -> Unit = {},
    ) {
        var prev: Chunk? = null
        try {
            while (isRunning()) {
                val latest = takeReady(100) ?: continue
                val p = prev
                if (p != null) {
                    if (isContiguous(p, latest)) onWindow(p, latest) else onSkip()
                    release(p)
                }
                prev = latest
            }
        } finally {
            prev?.let { release(it) }
        }
    }

    companion object {
        fun isContiguous(prev: Chunk, latest: Chunk): Boolean =
            latest.seq == prev.seq + 1 && latest.startUs == prev.endUs
    }
}
