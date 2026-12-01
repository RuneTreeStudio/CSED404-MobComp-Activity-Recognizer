package com.example.har

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.StringReader
import java.io.StringWriter

class MinMaxScalerTest {

    private val rows = listOf(
        doubleArrayOf(0.0, 10.0, 5.0),
        doubleArrayOf(2.0, 20.0, 5.0),
        doubleArrayOf(1.0, 15.0, 5.0),
    )

    @Test
    fun fitMapsTrainingRangeToMinusOnePlusOne() {
        val s = MinMaxScaler.fit(rows)
        assertArrayEquals(doubleArrayOf(-1.0, -1.0, 0.0), s.transform(rows[0]), 1e-12)
        assertArrayEquals(doubleArrayOf(1.0, 1.0, 0.0), s.transform(rows[1]), 1e-12)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 0.0), s.transform(rows[2]), 1e-12)
        // Unseen values may leave the range (expected at runtime).
        assertEquals(3.0, s.transform(doubleArrayOf(4.0, 10.0, 5.0))[0], 1e-12)
    }

    @Test
    fun rangeFileRoundTripIsExact() {
        val s = MinMaxScaler.fit(rows + listOf(doubleArrayOf(0.1 / 3, 1e-17, 5.0)))
        val w = StringWriter()
        s.write(w)
        assertEquals("x", w.toString().lines()[0])
        val r = MinMaxScaler.read(StringReader(w.toString()), 3)
        assertArrayEquals(s.min, r.min, 0.0)
        assertArrayEquals(s.max, r.max, 0.0)
        assertEquals(s.lower, r.lower, 0.0)
        assertEquals(s.upper, r.upper, 0.0)
    }
}
