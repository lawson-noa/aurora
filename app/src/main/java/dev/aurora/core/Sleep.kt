package dev.aurora.core

import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Sleep from real movement. Plain Kotlin, no Android, so all of it is unit-tested.
 *
 * The phone lies on the mattress. Its accelerometer gives one movement value per second, which is
 * stored raw for the whole night. Everything shown afterwards is worked out from those values.
 * Movement can tell asleep from awake; it can't see deep sleep or REM, so Aurora never shows those.
 */

/** Turns raw accelerometer samples into one movement value (m/s², gravity removed) per second. */
class MotionMeter(private val emit: (second: Int, rms: Double) -> Unit) {
    private var gx = 0.0; private var gy = 0.0; private var gz = 0.0
    private var last = Double.NaN
    private var second = -1
    private var sum = 0.0
    private var n = 0
    private var settled = 0.0

    /** [t] in seconds since the start of the night. */
    fun feed(t: Double, x: Double, y: Double, z: Double) {
        val dt = t - last
        if (last.isNaN() || dt > 5 || dt < 0) {
            // First sample, or a hole in the data: start over without inventing a jolt.
            gx = x; gy = y; gz = z; last = t; second = t.toInt(); sum = 0.0; n = 0; settled = t + 1.0
            return
        }
        last = t
        val s = t.toInt()
        if (s != second) { flush(); second = s }
        val k = dt / (0.5 + dt)
        gx += k * (x - gx); gy += k * (y - gy); gz += k * (z - gz)
        if (t < settled) return
        val dx = x - gx; val dy = y - gy; val dz = z - gz
        sum += dx * dx + dy * dy + dz * dz; n++
    }

    private fun flush() {
        if (n >= 3 && second >= 0) emit(second, sqrt(sum / n))
        sum = 0.0; n = 0
    }
}

/** One byte per second: 0 = nothing measured, 1..250 = movement (log scale), 255 = phone in use. */
object Level {
    const val MISSING = 0
    const val IN_USE = 255
    private const val MIN = 0.0005
    private const val STEP = 0.05

    fun encode(rms: Double): Int = (ln(max(rms, MIN) / MIN) / STEP).roundToInt().coerceIn(0, 249) + 1
    fun decode(b: Int): Double = MIN * exp((b - 1) * STEP)
}

enum class Phase { MISSING, AWAKE, RESTLESS, QUIET }

enum class Quality {
    GOOD,
    /** Parts of the night are missing. */
    GAPS,
    /** Not enough data to say anything. */
    SHORT,
    /** Hardly any movement at all: the phone wasn't in the bed. */
    NO_SIGNAL,
    /** Never still long enough to be asleep. */
    NO_SLEEP,
}

/** What a night looked like. Minutes count from [start]; [phases] and [moving] have one entry per minute. */
class Night(
    val start: Long,
    val quality: Quality,
    val phases: List<Phase>,
    /** Seconds with movement per minute, 0..60. */
    val moving: IntArray,
    /** First and last minute asleep (end exclusive), or -1. */
    val from: Int,
    val to: Int,
    /** Separate times you moved while in bed. */
    val moves: Int,
    /** Times awake for 3 minutes or more after falling asleep. */
    val awakenings: Int,
) {
    val hasSleep get() = from in 0 until to
    /** True when the numbers may be shown as a measurement. */
    val usable get() = hasSleep && (quality == Quality.GOOD || quality == Quality.GAPS)
    private fun inSleep(p: (Phase) -> Boolean) = if (hasSleep) phases.subList(from, to).count(p) else 0
    val sleepMin get() = inSleep { it == Phase.QUIET || it == Phase.RESTLESS }
    val quietMin get() = inSleep { it == Phase.QUIET }
    val restlessMin get() = inSleep { it == Phase.RESTLESS }
    val awakeMin get() = inSleep { it == Phase.AWAKE }
    val missingMin get() = inSleep { it == Phase.MISSING }
    val sleepAt get() = start + from * 60_000L
    val wakeAt get() = start + to * 60_000L
    val latencyMin get() = from
    val movesPerHour get() = if (phases.isEmpty()) 0.0 else moves * 60.0 / max(1, phases.count { it != Phase.MISSING })
}

object SleepAnalysis {
    /**
     * How much the minutes around a minute count (Cole-Kripke, the classic movement-based
     * sleep/wake method), scaled so they add up to 1.
     */
    private val W = doubleArrayOf(404.0, 598.0, 326.0, 441.0, 1408.0, 508.0, 350.0).let { w -> w.map { it / w.sum() } }
    private const val BEFORE = 4
    /** Weighted moving seconds per minute above which you count as awake. Turning over stays below it. */
    private const val AWAKE = 6.0

    /** Above this, a second counts as movement. Learned per night from the quietest moments. */
    fun threshold(raw: ByteArray): Double {
        val count = IntArray(256)
        var total = 0
        for (b in raw) { val v = b.toInt() and 255; if (v != Level.MISSING && v != Level.IN_USE) { count[v]++; total++ } }
        if (total == 0) return Double.MAX_VALUE
        var seen = 0
        var floor = 1
        for (v in 1..254) { seen += count[v]; if (seen >= total / 5.0) { floor = v; break } }
        val f = Level.decode(floor)
        return max(f * 2.5, f + 0.01)
    }

    /** [ring] = when the alarm first rang (epoch ms); what comes after is not sleep. 0 = no alarm. */
    fun analyse(start: Long, raw: ByteArray, ring: Long = 0): Night {
        val secs = if (ring > start) minOf(raw.size.toLong(), (ring - start) / 1000).toInt() else raw.size
        val mins = secs / 60
        val limit = threshold(raw)
        val moving = IntArray(mins)
        val missing = BooleanArray(mins)
        val used = BooleanArray(mins)
        var moves = 0
        var lastMove = -100
        for (m in 0 until mins) {
            var miss = 0
            for (s in m * 60 until m * 60 + 60) {
                val v = raw[s].toInt() and 255
                when {
                    v == Level.MISSING -> miss++
                    v == Level.IN_USE -> { moving[m]++; used[m] = true }
                    Level.decode(v) > limit -> {
                        moving[m]++
                        // The first minutes are you putting the phone down.
                        if (s >= 180 && s - lastMove > 10) moves++
                        lastMove = s
                    }
                }
            }
            missing[m] = miss > 30
        }
        val measured = missing.count { !it }
        fun night(q: Quality, p: List<Phase>, a: Int = -1, b: Int = -1, wakes: Int = 0) = Night(start, q, p, moving, a, b, moves, wakes)

        val awake = BooleanArray(mins) { m ->
            var d = 0.0
            for (i in W.indices) d += W[i] * (moving.getOrNull(m - BEFORE + i) ?: 0)
            d > AWAKE
        }
        // After a long time awake the first still minutes are lying in bed, not sleep yet.
        run {
            var streak = 0
            var m = 0
            val before = awake.copyOf()
            while (m < mins) {
                if (before[m]) streak++ else {
                    if (streak >= 10) for (k in m until minOf(m + 4, mins)) awake[k] = true
                    streak = 0
                }
                m++
            }
        }
        val phases = List(mins) { m ->
            when {
                missing[m] -> Phase.MISSING
                awake[m] -> Phase.AWAKE
                (maxOf(0, m - 2)..minOf(mins - 1, m + 2)).sumOf { moving[it] } >= 4 -> Phase.RESTLESS
                else -> Phase.QUIET
            }
        }
        if (measured < 60) return night(Quality.SHORT, phases)
        // Everybody turns over a few times an hour. (Almost) nothing at all means: not in the bed.
        if (measured >= 120 && moves * 60.0 / measured < 1.0) return night(Quality.NO_SIGNAL, phases)

        fun asleep(m: Int) = phases[m] == Phase.QUIET || phases[m] == Phase.RESTLESS
        val from = (0..mins - 15).firstOrNull { m -> asleep(m) && (m until m + 15).count { asleep(it) } >= 14 }
            ?: return night(Quality.NO_SLEEP, phases)
        val to = (mins - 1 downTo from).first { asleep(it) } + 1
        var wakes = 0
        var run = 0
        for (m in from until to) if (phases[m] == Phase.AWAKE) { if (++run == 3) wakes++ } else run = 0
        val gaps = (from until to).count { missing[it] } > (to - from) * 0.1
        return night(if (gaps) Quality.GAPS else Quality.GOOD, phases, from, to, wakes)
    }
}

/** How fast you got up after the alarm. */
object Rise {
    data class Entry(val ring: Long, val up: Long, val snoozes: Int) { val minutes get() = (up - ring) / 60_000.0 }
    enum class Grade { GOOD, SLOW, LATE }

    /** One snooze of 9 or 10 minutes is ordinary, so that is still good. */
    fun grade(minutes: Double) = when { minutes <= 12 -> Grade.GOOD; minutes <= 25 -> Grade.SLOW; else -> Grade.LATE }
    fun word(minutes: Double) = when { minutes < 3 -> "Meteen op"; else -> when (grade(minutes)) { Grade.GOOD -> "Prima"; Grade.SLOW -> "Wat traag"; Grade.LATE -> "Laat" } }

    /** "ring|dismiss|snoozes" lines. When the awake check rang the same alarm again, only the last one counts. */
    fun parse(lines: List<String>, since: Long): List<Entry> = lines.mapNotNull { l ->
        val p = l.split('|')
        if (p.size != 3) return@mapNotNull null
        Entry(p[0].toLongOrNull() ?: return@mapNotNull null, p[1].toLongOrNull() ?: return@mapNotNull null, p[2].toIntOrNull() ?: 0)
    }.filter { it.up > since && it.up >= it.ring }.groupBy { it.ring }.map { (_, same) -> same.maxBy { it.up }.copy(snoozes = same.sumOf { it.snoozes }) }.sortedBy { it.ring }
}
