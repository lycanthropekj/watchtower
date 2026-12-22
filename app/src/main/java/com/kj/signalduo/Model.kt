package com.kj.signalduo

/** One radio technology's reading (4G or 5G) on one SIM. null = phone didn't report it. */
data class Rat(
    val rsrp: Int?,   // signal strength, dBm (closer to 0 = stronger)
    val sinr: Int?,   // signal quality, dB (higher = cleaner)
    val rsrq: Int?,   // fallback quality, dB, used when SINR is missing
) {
    val hasData get() = rsrp != null
}

data class SimState(
    val subId: Int,
    val slot: Int,
    val carrier: String,
    val isData: Boolean,
    val netLabel: String = "…",
    val lte: Rat? = null,
    val nr: Rat? = null,
    /** When the modem took the reading (SignalStrength.timestampMillis, elapsedRealtime clock). */
    val measuredAt: Long? = null,
    /** From the network-type indicator: true = on 5G, false = on 4G/other, null = not known yet. */
    val nrActive: Boolean? = null,
    /** Service state says this SIM has no service (confirmed loss, not just a missing reading). */
    val noService: Boolean = false,
) {
    val lteScore get() = Score.of(lte, nr = false)

    /** A 5G reading only counts while the phone says it's on 5G (some modems keep reporting an old one). */
    val nrScore get() = if (nrActive == false) null else Score.of(nr, nr = true)

    /** The SIM's best usable connection. 0 when service is confirmed lost; null when simply unknown. */
    val score: Int? get() = if (noService) 0 else listOfNotNull(lteScore, nrScore).maxOrNull()

    /** "5G" or "4G": the technology behind [score]. */
    val bestRat: String? get() {
        if (noService) return null
        val l = lteScore; val n = nrScore
        return when {
            n != null && (l == null || n >= l) -> "5G"
            l != null -> "4G"
            else -> null
        }
    }

    val bestRsrp: Int? get() = if (bestRat == "5G") nr?.rsrp else lte?.rsrp
}

object Score {
    /**
     * 0–100, an ESTIMATE from signal only. 60% strength (RSRP −120 dBm → 0, −80 dBm → 1),
     * 40% quality (SINR −5 dB → 0, 20 dB → 1; or RSRQ −20 → 0, −8 → 1).
     * 5G gets +10 (wider channels); a heuristic, not a speed guarantee.
     */
    fun of(r: Rat?, nr: Boolean): Int? {
        val rsrp = r?.rsrp ?: return null
        val s = ((rsrp + 120) / 40.0).coerceIn(0.0, 1.0)
        val q = when {
            r.sinr != null -> ((r.sinr + 5) / 25.0).coerceIn(0.0, 1.0)
            r.rsrq != null -> ((r.rsrq + 20) / 12.0).coerceIn(0.0, 1.0)
            else -> null
        }
        val base = if (q != null) 0.6 * s + 0.4 * q else s
        return (base * 100 + if (nr) 10 else 0).toInt().coerceIn(0, 100)
    }

    fun word(score: Int?) = when {
        score == null -> "no reading"
        score == 0 -> "no service"
        score >= 70 -> "good"
        score >= 45 -> "ok"
        else -> "weak"
    }

    const val UNAVAILABLE = Int.MAX_VALUE

    /**
     * Clean a raw reading: drop "unavailable" and out-of-range values.
     * Some modems report RSRP as a positive number (105 for −105); flip those.
     */
    fun clean(v: Int, lo: Int, hi: Int, flipPositive: Boolean = false): Int? {
        if (v == UNAVAILABLE) return null
        val x = if (flipPositive && v > 0 && -v in lo..hi) -v else v
        return if (x in lo..hi) x else null
    }
}

/**
 * Decide whether the user should move mobile data to the other SIM.
 * [now] must be SystemClock.elapsedRealtime() (immune to clock changes).
 */
class SwitchAdvisor(
    private val margin: Int = 15,
    private val holdMs: Long = 30_000,
) {
    private var leader: Int? = null
    private var since = 0L

    /** The SIM that has beaten the data SIM by [margin] continuously for [holdMs], else null. */
    fun update(sims: List<SimState>, now: Long): SimState? {
        val data = sims.firstOrNull { it.isData } ?: return reset()
        val dataScore = data.score ?: return reset()   // unknown is not "zero": no advice without evidence
        val other = sims.filter { !it.isData && it.score != null }.maxByOrNull { it.score!! } ?: return reset()
        if (other.score!! - dataScore < margin) return reset()
        if (leader != other.subId) { leader = other.subId; since = now }
        return if (now - since >= holdMs) other else null
    }

    /** Forget any running timer (monitoring restarted, SIMs or data SIM changed). */
    fun reset(): SimState? { leader = null; since = 0L; return null }
}

/** "Jio 4G works best now". */
fun headline(s: SimState?): String =
    if (s == null) "Reading signal…" else listOfNotNull(s.carrier, s.bestRat, "works best now").joinToString(" ")

/**
 * Picks the SIM that works best, but only moves to a new leader once it is [hysteresis] points ahead,
 * so the ride banner doesn't flicker between two near-equal SIMs.
 */
class Leader(private val hysteresis: Int = 5) {
    private var cur: Int? = null

    fun pick(sims: List<SimState>): SimState? {
        val scored = sims.filter { it.score != null }
        val top = scored.maxByOrNull { it.score!! } ?: run { cur = null; return null }
        val held = scored.firstOrNull { it.subId == cur }
        val chosen = if (held != null && top.score!! - held.score!! < hysteresis) held else top
        cur = chosen.subId
        return chosen
    }
}

/** Background check (outside ride mode): a few readings, stale/duplicate ones dropped, alert once per change. */
object Background {
    data class Pick(val better: SimState, val betterScore: Int, val data: SimState, val dataScore: Int)

    sealed interface Verdict {
        /** Not enough fresh readings for both SIMs: say nothing, change nothing. */
        data object Insufficient : Verdict
        /** Fresh evidence that the data SIM is fine (or the other isn't clearly better). */
        data object NoSwitch : Verdict
        data class Switch(val pick: Pick) : Verdict
    }

    enum class Action { POST, CLEAR, NONE }

    /** A sample = (elapsedRealtime when read, every SIM's state then). */
    fun decide(samples: List<Pair<Long, List<SimState>>>, margin: Int = 15, maxAgeMs: Long = 5 * 60_000L): Verdict {
        val (_, last) = samples.lastOrNull() ?: return Verdict.Insufficient
        val data = last.firstOrNull { it.isData } ?: return Verdict.Insufficient
        // the data SIM must not change mid-check
        if (samples.any { (_, l) -> l.firstOrNull { it.isData }?.subId != data.subId }) return Verdict.Insufficient

        fun readings(id: Int) = freshReadings(samples, id, maxAgeMs)
        fun avg(r: List<SimState>) = r.map { it.score!! }.average().toInt()

        val dataR = readings(data.subId).ifEmpty { return Verdict.Insufficient }
        val others = last.filter { !it.isData }.map { it.subId to readings(it.subId) }.filter { it.second.isNotEmpty() }
        if (others.isEmpty()) return Verdict.Insufficient
        val (_, bestR) = others.maxBy { avg(it.second) }
        val dataScore = avg(dataR); val score = avg(bestR)
        if (score - dataScore < margin) return Verdict.NoSwitch
        return Verdict.Switch(Pick(bestR.last(), score, dataR.last(), dataScore))
    }

    /** [alerted] = SIM the visible alert is about (null if none). */
    fun action(alerted: Int?, v: Verdict): Action = when (v) {
        Verdict.Insufficient -> Action.NONE                       // unsure: keep whatever is showing
        Verdict.NoSwitch -> if (alerted != null) Action.CLEAR else Action.NONE
        is Verdict.Switch -> if (v.pick.better.subId == alerted) Action.NONE else Action.POST
    }
}

/**
 * Is ride mode on? The in-memory flag covers the normal case; the saved flag + heartbeat covers the gap
 * while Android restarts a killed ride service. A dead ride (no heartbeat for [staleMs]) stops counting,
 * so a crash can't silence office alerts forever.
 */
fun ridingNow(inMemory: Boolean, savedOn: Boolean, heartbeatAgeMs: Long, staleMs: Long = 3 * 60_000L) =
    inMemory || (savedOn && heartbeatAgeMs in 0..staleMs)

/**
 * Fresh, distinct readings of one SIM across samples: older than [maxAgeMs] (by the modem's own timestamp)
 * is dropped, and a cached copy of the same modem reading counts once. Confirmed "no service" always counts.
 */
fun freshReadings(samples: List<Pair<Long, List<SimState>>>, id: Int, maxAgeMs: Long = 5 * 60_000L): List<SimState> =
    samples
        .mapNotNull { (t, l) ->
            l.firstOrNull { it.subId == id && it.score != null }
                ?.takeIf { it.noService || (it.measuredAt != null && t - it.measuredAt <= maxAgeMs) }
        }
        .distinctBy { if (it.noService) "none@${it.measuredAt}" else "${it.measuredAt}" }

/** "Scan now": every SIM ranked by its averaged fresh score. */
object Scan {
    data class Ranked(val sim: SimState, val score: Int, val readings: Int)
    data class Result(val ranked: List<Ranked>, val missing: List<SimState>) {
        val best get() = ranked.firstOrNull()
        val enough get() = ranked.isNotEmpty()
    }

    fun summarize(samples: List<Pair<Long, List<SimState>>>, maxAgeMs: Long = 5 * 60_000L): Result {
        val sims = samples.lastOrNull()?.second.orEmpty()
        val (have, missing) = sims.map { it to freshReadings(samples, it.subId, maxAgeMs) }.partition { it.second.isNotEmpty() }
        val ranked = have.map { (sim, r) -> Ranked(r.last().copy(isData = sim.isData), r.map { it.score!! }.average().toInt(), r.size) }
            .sortedByDescending { it.score }
        return Result(ranked, missing.map { it.first })
    }

    /** "Jio 4G works best now: 74 vs 48" (or just the headline with one SIM). */
    fun line(r: Result): String {
        val b = r.best ?: return "Not enough fresh readings. Try again in a moment."
        val rest = r.ranked.drop(1).joinToString(", ") { "${it.score}" }
        return headline(b.sim) + ": ${b.score}" + (if (rest.isNotEmpty()) " vs $rest" else "")
    }
}
