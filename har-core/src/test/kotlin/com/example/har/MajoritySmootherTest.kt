package com.example.har

import org.junit.Assert.assertEquals
import org.junit.Test

class MajoritySmootherTest {
    @Test
    fun suppressesSingleFlicker() {
        val s = MajoritySmoother(3)
        assertEquals(1, s.push(1))
        assertEquals(1, s.push(1))
        assertEquals(1, s.push(2))   // 1,1,2 -> 1
        assertEquals(2, s.push(2))   // 1,2,2 -> 2
        assertEquals(2, s.push(3))   // 2,2,3 -> 2
    }

    @Test
    fun tieGoesToMostRecent() {
        val s = MajoritySmoother(2)
        s.push(4)
        assertEquals(5, s.push(5))
    }
}
