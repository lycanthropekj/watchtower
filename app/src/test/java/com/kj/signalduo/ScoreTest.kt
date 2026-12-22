package com.kj.signalduo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoreTest {
    @Test fun strongCleanIsHigh() = assertEquals(100, Score.of(Rat(-80, 20, null), nr = false))
    @Test fun deadIsZero() = assertEquals(0, Score.of(Rat(-125, -10, null), nr = false))
    @Test fun missingIsNull() = assertNull(Score.of(null, nr = false))
    @Test fun rsrqFallback() = assertEquals(60, Score.of(Rat(-80, null, -20), nr = false)) // 0.6*1 + 0.4*0

    @Test fun weaker5gCanBeatStronger4g() {
        val s = SimState(1, 0, "Airtel", true, lte = Rat(-92, 5, null), nr = Rat(-98, 15, null))
        assertEquals("5G", s.bestRat)
        assertTrue(s.nrScore!! > s.lteScore!!)
    }

    @Test fun cleanFlipsPositiveRsrp() = assertEquals(-105, Score.clean(105, -140, -44, flipPositive = true))
    @Test fun cleanDropsUnavailable() = assertNull(Score.clean(Score.UNAVAILABLE, -140, -44))
    @Test fun cleanDropsOutOfRange() = assertNull(Score.clean(-30, -140, -44))

    private fun sims(dataScore: Int, otherScore: Int): List<SimState> {
        fun rat(score: Int) = exactLte(score)
        return listOf(
            SimState(1, 0, "Airtel", isData = true, lte = rat(dataScore)),
            SimState(2, 1, "Jio", isData = false, lte = rat(otherScore)),
        )
    }

    @Test fun adviceNeedsMarginAndTime() {
        val a = SwitchAdvisor(margin = 15, holdMs = 30_000)
        assertNull(a.update(sims(50, 60), 0))        // gap 10 < 15
        assertNull(a.update(sims(40, 80), 1_000))    // gap ok, clock starts
        assertNull(a.update(sims(40, 80), 20_000))   // only 19 s
        assertEquals("Jio", a.update(sims(40, 80), 31_000)?.carrier)
        assertNull(a.update(sims(70, 75), 32_000))   // gap closed: reset
        assertNull(a.update(sims(40, 80), 33_000))   // clock restarts
    }

    @Test fun adviceNeedsADataReading() {
        val a = SwitchAdvisor(margin = 15, holdMs = 0)
        val unknown = listOf(SimState(1, 0, "Airtel", true), SimState(2, 1, "Jio", false, lte = exactLte(35)))
        assertNull(a.update(unknown, 0))                       // Airtel unknown is NOT zero
        val lost = listOf(SimState(1, 0, "Airtel", true, noService = true), SimState(2, 1, "Jio", false, lte = exactLte(35)))
        assertEquals("Jio", a.update(lost, 1)?.carrier)        // confirmed no service IS zero
    }

    @Test fun adviceResetRestartsTheClock() {
        val a = SwitchAdvisor(margin = 15, holdMs = 30_000)
        assertNull(a.update(sims(40, 80), 0))
        a.reset()                                              // monitoring stopped / data SIM changed
        assertNull(a.update(sims(40, 80), 300_000))            // minutes later: timer starts again, no instant advice
        assertEquals("Jio", a.update(sims(40, 80), 330_000)?.carrier)
    }

    @Test fun leftover5gIgnoredOn4g() {
        val s = SimState(1, 0, "Airtel", true, lte = Rat(-100, 5, null), nr = Rat(-85, 20, null), nrActive = false)
        assertNull(s.nrScore); assertEquals("4G", s.bestRat)
        assertEquals("5G", s.copy(nrActive = true).bestRat)
        assertEquals("5G", s.copy(nrActive = null).bestRat)    // unknown yet: trust the reading
    }

    @Test fun exactHelperIsExact() = (0..100 step 5).forEach { assertEquals(it, Score.of(exactLte(it), nr = false)) }
}

/** Strength-only 4G reading scoring exactly [score]. RSRP is whole dBm = 2.5-point steps, so only multiples of 5. */
fun exactLte(score: Int): Rat {
    require(score % 5 == 0) { "scores move in 2.5-point steps; use multiples of 5" }
    return Rat(-120 + score * 40 / 100, null, null)
}
