package com.kj.signalduo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanTest {
    private fun s(t: Long, a: Int?, j: Int?, aAt: Long = t - 300, jAt: Long = t - 300) = t to listOf(
        SimState(1, 0, "Airtel", true, lte = a?.let { exactLte(it) }, measuredAt = aAt),
        SimState(2, 1, "Jio", false, lte = j?.let { exactLte(it) }, measuredAt = jAt),
    )

    @Test fun ranksByAverage() {
        val r = Scan.summarize(listOf(s(10_000, 50, 70), s(20_000, 40, 80), s(30_000, 45, 75)))
        assertEquals("Jio", r.best!!.sim.carrier); assertEquals(75, r.best!!.score); assertEquals(45, r.ranked[1].score)
        assertEquals("Jio 4G works best now: 75 vs 45", Scan.line(r))
        assertFalse(r.best!!.sim.isData); assertTrue(r.ranked[1].sim.isData)
    }

    @Test fun nothingFreshSaysTryAgain() {
        val r = Scan.summarize(listOf(s(600_000, 50, 70, aAt = 1, jAt = 1)))
        assertFalse(r.enough)
        assertEquals("Not enough fresh readings. Try again in a moment.", Scan.line(r))
        assertEquals(2, r.missing.size)
    }

    @Test fun oneSimSilentIsReportedMissing() {
        val r = Scan.summarize(listOf(s(10_000, null, 70), s(20_000, null, 70)))
        assertEquals("Jio 4G works best now: 70", Scan.line(r))
        assertEquals(listOf("Airtel"), r.missing.map { it.carrier })
    }

    @Test fun cachedCopiesCountOnceInScan() {
        val r = Scan.summarize(listOf(s(10_000, 70, 70, aAt = 5_000), s(20_000, 70, 70, aAt = 5_000), s(30_000, 10, 70, aAt = 29_000)))
        assertEquals(2, r.ranked.first { it.sim.carrier == "Airtel" }.readings)
        assertEquals(40, r.ranked.first { it.sim.carrier == "Airtel" }.score)
    }
}
