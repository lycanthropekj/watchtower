package com.kj.signalduo

import com.kj.signalduo.Background.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BannerAndBackgroundTest {
    private fun airtel(score: Int, data: Boolean = true, at: Long? = 1_000) =
        SimState(1, 0, "Airtel", data, lte = exactLte(score), measuredAt = at)
    private fun jio(score: Int, data: Boolean = false, at: Long? = 1_000) =
        SimState(2, 1, "Jio", data, lte = exactLte(score), measuredAt = at)

    /** 3 samples, 10 s apart, each with a fresh modem timestamp. */
    private fun fresh(vararg pairs: Pair<Int, Int>, jioData: Boolean = false) = pairs.mapIndexed { i, (a, j) ->
        val t = 10_000L * (i + 1)
        t to listOf(airtel(a, data = !jioData, at = t - 500), jio(j, data = jioData, at = t - 500))
    }

    @Test fun headlineNamesCarrierAndTech() {
        assertEquals("Jio 4G works best now", headline(jio(80)))
        val five = SimState(1, 0, "Airtel", true, lte = exactLte(40), nr = Rat(-95, 15, null))
        assertEquals("Airtel 5G works best now", headline(five))
        assertEquals("Reading signal…", headline(null))
    }

    @Test fun leaderDoesNotFlickerOnSmallLeads() {
        val l = Leader(hysteresis = 10)
        assertEquals("Airtel", l.pick(listOf(airtel(60), jio(50)))?.carrier)
        assertEquals("Airtel", l.pick(listOf(airtel(60), jio(65)))?.carrier) // Jio only 5 ahead: hold
        assertEquals("Jio", l.pick(listOf(airtel(60), jio(70)))?.carrier)    // 10 ahead: switch
        assertEquals("Jio", l.pick(listOf(airtel(65), jio(60)))?.carrier)    // Airtel 5 ahead: hold
        assertNull(l.pick(listOf(SimState(1, 0, "Airtel", true))))
    }

    @Test fun backgroundAveragesFreshSamples() {
        // one bad Airtel blip: avg Airtel 60 vs Jio 70 -> gap 10 < 15
        assertEquals(Verdict.NoSwitch, Background.decide(fresh(70 to 70, 40 to 70, 70 to 70)))
        val v = Background.decide(fresh(40 to 70, 40 to 70, 40 to 70)) as Verdict.Switch
        assertEquals("Jio", v.pick.better.carrier); assertEquals(70, v.pick.betterScore); assertEquals(40, v.pick.dataScore)
    }

    @Test fun cachedCopiesCountOnce() {
        // same modem timestamp three times = one reading, not three
        val dup = List(3) { i -> (10_000L * (i + 1)) to listOf(airtel(70, at = 5_000), jio(70, at = 5_000)) }
        val withBlip = dup.take(2) + ((40_000L) to listOf(airtel(10, at = 39_000), jio(70, at = 39_000)))
        // distinct Airtel readings: 70 and 10 -> avg 40 (not (70+70+10)/3 = 50); Jio 70 -> gap 30
        val v = Background.decide(withBlip) as Verdict.Switch
        assertEquals(40, v.pick.dataScore)
    }

    @Test fun staleReadingsAreNotEvidence() {
        val old = List(3) { i -> (600_000L + i * 10_000) to listOf(airtel(20, at = 1_000), jio(90, at = 1_000)) }
        assertEquals(Verdict.Insufficient, Background.decide(old))   // 10 min old modem data: say nothing
    }

    @Test fun missingDataReadingIsNotZero() {
        val s = List(3) { i -> (10_000L * (i + 1)) to listOf(SimState(1, 0, "Airtel", true), jio(35, at = 9_000L * (i + 1))) }
        assertEquals(Verdict.Insufficient, Background.decide(s))
        val lost = List(3) { i -> (10_000L * (i + 1)) to listOf(SimState(1, 0, "Airtel", true, noService = true), jio(35, at = 9_000L * (i + 1))) }
        assertTrue(Background.decide(lost) is Verdict.Switch)        // confirmed no service: do suggest
    }

    @Test fun dataSimChangedMidCheck() {
        val s = fresh(40 to 70, 40 to 70) + fresh(40 to 70, 40 to 70, 40 to 70, jioData = true).drop(2)
        assertEquals(Verdict.Insufficient, Background.decide(s))
    }

    @Test fun backgroundNeverSuggestsTheDataSim() {
        assertEquals(Verdict.NoSwitch, Background.decide(fresh(90 to 30, 90 to 30, 90 to 30)))
        assertEquals(Verdict.NoSwitch, Background.decide(fresh(40 to 80, 40 to 80, 40 to 80, jioData = true)))
    }

    @Test fun alertOncePerChangeAndUnsureChangesNothing() {
        val v = Background.decide(fresh(40 to 70, 40 to 70, 40 to 70))
        assertEquals(Background.Action.POST, Background.action(null, v))
        assertEquals(Background.Action.NONE, Background.action(2, v))                    // same verdict later
        assertEquals(Background.Action.NONE, Background.action(2, Verdict.Insufficient)) // unsure: keep alert, no re-arm
        assertEquals(Background.Action.CLEAR, Background.action(2, Verdict.NoSwitch))    // confirmed fixed
        assertEquals(Background.Action.NONE, Background.action(null, Verdict.NoSwitch))
    }

    @Test fun ridingCoversRestartGapButNotForever() {
        assertTrue(ridingNow(inMemory = true, savedOn = false, heartbeatAgeMs = Long.MAX_VALUE))
        assertTrue(ridingNow(inMemory = false, savedOn = true, heartbeatAgeMs = 30_000))     // service restarting
        assertFalse(ridingNow(inMemory = false, savedOn = true, heartbeatAgeMs = 10 * 60_000)) // ride died long ago
        assertFalse(ridingNow(inMemory = false, savedOn = true, heartbeatAgeMs = -5))         // clock went backwards
        assertFalse(ridingNow(inMemory = false, savedOn = false, heartbeatAgeMs = 0))
    }
}
