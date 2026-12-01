package com.example.har

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class TripleBufferTest {

    /** Writes `seconds` of 100 Hz samples on all three sensors starting at [fromUs]; returns the end time. */
    private fun TripleBuffer.feed(fromUs: Long, seconds: Double, periodUs: Long = 10_000L): Long {
        var ts = fromUs
        val end = fromUs + (seconds * 1_000_000).toLong()
        while (ts < end) {
            for (s in 0 until HarConfig.SENSOR_COUNT) write(s, ts, 1f, 2f, 3f)
            ts += periodUs
        }
        return ts
    }

    @Test
    fun chunksRotateInOrderAndAreContiguous() {
        val tb = TripleBuffer()
        tb.feed(0L, 2.0)                        // chunk 0 complete, chunk 1 filling
        tb.write(0, 2_000_000L, 0f, 0f, 0f)     // boundary -> chunk 1 published
        val c0 = tb.takeReady(0)!!
        val c1 = tb.takeReady(0)!!
        assertNull(tb.takeReady(0))
        assertEquals(0L, c0.seq); assertEquals(1L, c1.seq)
        assertEquals(0L, c0.startUs); assertEquals(1_000_000L, c0.endUs)
        assertTrue(TripleBuffer.isContiguous(c0, c1))
        assertEquals(100, c0.count[0])
        assertEquals(0L, tb.droppedChunks.get())
    }

    @Test
    fun stalledConsumerCausesFrameDropButProducerNeverBlocks() {
        val tb = TripleBuffer()
        // Consumer never runs: chunks 0,1,2 complete -> the 4th boundary must reclaim the oldest.
        tb.feed(0L, 4.0)
        tb.write(0, 4_000_000L, 0f, 0f, 0f)
        assertTrue(tb.droppedChunks.get() >= 1)
        // What is left in `ready` is the freshest data, still contiguous with each other.
        val a = tb.takeReady(0)!!
        val b = tb.takeReady(0)!!
        assertTrue(TripleBuffer.isContiguous(a, b))
        assertTrue(a.seq >= 2)
    }

    @Test
    fun consumerSkipsWindowAcrossADroppedChunk() {
        val tb = TripleBuffer()
        tb.feed(0L, 1.0)
        tb.write(0, 1_000_000L, 0f, 0f, 0f)   // chunk 0 ready
        val prev = tb.takeReady(0)!!           // consumer holds chunk 0 as `prev`
        // Consumer stalls while chunks 1 and 2 complete -> no free chunk -> chunk 1 is reclaimed (dropped).
        tb.feed(1_000_000L, 2.0)
        tb.write(0, 3_000_000L, 0f, 0f, 0f)
        assertEquals(1L, tb.droppedChunks.get())
        val latest = tb.takeReady(0)!!
        assertEquals(2L, latest.seq)
        assertFalse("window spanning a dropped chunk must be skipped", TripleBuffer.isContiguous(prev, latest))
        tb.release(prev)                       // consumer catches up
        tb.feed(3_000_000L, 1.0)
        tb.write(0, 4_000_000L, 0f, 0f, 0f)
        val next = tb.takeReady(0)!!
        assertEquals(3L, next.seq)
        assertTrue(TripleBuffer.isContiguous(latest, next))
        assertEquals(1L, tb.droppedChunks.get())
    }

    @Test
    fun sensorGapStartsNewGrid() {
        val tb = TripleBuffer()
        tb.feed(0L, 1.0)
        tb.write(0, 5_000_000L, 0f, 0f, 0f)   // 4 s sensor gap
        tb.feed(5_000_010L, 1.0)
        tb.write(0, 6_500_000L, 0f, 0f, 0f)
        val a = tb.takeReady(0)!!
        val b = tb.takeReady(0)!!
        assertEquals(5_000_000L, b.startUs)
        assertFalse(TripleBuffer.isContiguous(a, b))
    }

    @Test
    fun concurrentProducerConsumerNeverShareAChunk() {
        val tb = TripleBuffer()
        val running = AtomicBoolean(true)
        val windows = AtomicInteger()
        val skips = AtomicInteger()
        val violation = AtomicReference<String?>(null)

        val consumer = Thread {
            tb.consume(
                isRunning = { running.get() },
                onWindow = { prev, latest ->
                    // If the producer were writing into a chunk we hold, counts would change under us.
                    val before = prev.count.sum() + latest.count.sum()
                    val seqBefore = prev.seq to latest.seq
                    for (s in 0 until HarConfig.SENSOR_COUNT) {
                        for (i in 0 until latest.count[s]) {
                            if (latest.ts[s][i] < latest.startUs || latest.ts[s][i] >= latest.endUs) {
                                violation.compareAndSet(null, "sample outside chunk range")
                            }
                        }
                    }
                    Thread.sleep(2)
                    if (prev.count.sum() + latest.count.sum() != before || (prev.seq to latest.seq) != seqBefore) {
                        violation.compareAndSet(null, "chunk mutated while held by consumer")
                    }
                    windows.incrementAndGet()
                },
                onSkip = { skips.incrementAndGet() },
            )
        }
        consumer.start()

        // Producer: 600 simulated seconds at 100 Hz, as fast as possible (much faster than real time,
        // so frame drops are expected and exercise the reclaim path).
        var ts = 0L
        repeat(600) {
            ts = tb.feed(ts, 1.0)
            if (it % 50 == 0) Thread.sleep(5)
        }
        Thread.sleep(300)
        running.set(false)
        consumer.join(2_000)

        assertNull(violation.get(), violation.get())
        assertTrue("consumer processed some windows", windows.get() > 0)
        assertEquals(0L, tb.overflowSamples.get())
        assertNotNull(tb)
    }
}
