package dev.aurora

import dev.aurora.core.Level
import dev.aurora.core.MotionMeter
import dev.aurora.core.Phase
import dev.aurora.core.Quality
import dev.aurora.core.Rise
import dev.aurora.core.SleepAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Whole nights as a phone's accelerometer would see them: sensor noise plus movements, ten samples a second. */
object FakeNight {
    /** [awake] = minute ranges lying awake (often moving). Asleep: turning over now and then. */
    fun raw(minutes: Int, awake: List<IntRange>, turns: Boolean = true, noise: Double = 0.02, seed: Long = 7): ByteArray {
        val r = Random(seed)
        val out = ByteArray(minutes * 60)
        val shake = DoubleArray(minutes * 60)
        for (m in 0 until minutes) {
            if (awake.any { m in it }) for (k in 0 until 4) { val s = m * 60 + r.nextInt(52); for (i in s until s + 7) shake[i] = 0.15 + r.nextDouble() * 0.5 }
            else if (turns && r.nextInt(18) == 0) { val s = m * 60 + r.nextInt(50); for (i in s until s + 3 + r.nextInt(6)) shake[i] = 0.1 + r.nextDouble() }
        }
        val meter = MotionMeter { s, v -> if (s < out.size) out[s] = Level.encode(v).toByte() }
        var tilt = 0.0
        for (i in 0 until minutes * 600) {
            val a = shake[i / 10]
            if (a > 0.5 && i % 10 == 0) tilt += r.nextGaussian() * 0.05
            meter.feed(i / 10.0 + 0.03, tilt + r.nextGaussian() * (noise + a), r.nextGaussian() * (noise + a), 9.81 + r.nextGaussian() * (noise + a))
        }
        return out
    }
}

class SleepTest {
    private val t0 = 1_798_400_000_000L

    @Test fun normalNight() {
        val n = SleepAnalysis.analyse(t0, FakeNight.raw(480, listOf(0..19, 200..214, 470..479)))
        assertEquals(Quality.GOOD, n.quality)
        assertTrue("from ${n.from}", n.from in 18..26)
        assertTrue("to ${n.to}", n.to in 466..472)
        assertEquals(1, n.awakenings)
        assertTrue("awake ${n.awakeMin}", n.awakeMin in 12..24)
        assertTrue("sleep ${n.sleepMin}", n.sleepMin in 420..440)
        assertEquals(n.to - n.from, n.sleepMin + n.awakeMin + n.missingMin)
        assertTrue(n.quietMin > n.restlessMin)
    }

    @Test fun sameResultOnANoisierSensor() {
        val n = SleepAnalysis.analyse(t0, FakeNight.raw(480, listOf(0..19, 200..214, 470..479), noise = 0.05))
        assertTrue(n.usable); assertTrue("sleep ${n.sleepMin}", n.sleepMin in 415..445)
    }

    @Test fun turningOverIsNotWakingUp() {
        val n = SleepAnalysis.analyse(t0, FakeNight.raw(420, listOf(0..9)))
        assertEquals(0, n.awakenings); assertTrue("moves ${n.moves}", n.moves in 25..80)
    }

    private fun use(raw: ByteArray, vararg m: IntRange) = raw.also { for (r in m) for (s in r.first * 60 until (r.last + 1) * 60) it[s] = Level.IN_USE.toByte() }

    @Test fun nightstandIsAnEstimate() {
        val n = SleepAnalysis.analyse(t0, FakeNight.raw(480, listOf(0..1), turns = false))
        assertEquals(Quality.ESTIMATE, n.quality); assertTrue(n.usable); assertFalse(n.measured)
    }

    /** 21:00 start, last touch 23:00, a look at the clock at 3:00, used again at 7:00. */
    @Test fun countsByItselfFromTheLastTouch() {
        val n = SleepAnalysis.analyse(t0, use(FakeNight.raw(660, emptyList(), turns = false), 0..40, 70..119, 360..361, 600..659), auto = true)
        assertEquals(Quality.ESTIMATE, n.quality); assertEquals(120, n.from); assertEquals(600, n.to); assertEquals(120, n.down)
        assertTrue("sleep ${n.sleepMin}", n.sleepMin in 470..479)
        // The alarm ends it, even if you don't touch the phone.
        assertEquals(510, SleepAnalysis.analyse(t0, use(FakeNight.raw(660, emptyList(), turns = false), 0..119), t0 + 510 * 60_000L, true).to)
    }

    @Test fun byItselfOnTheMattressIsMeasured() {
        val n = SleepAnalysis.analyse(t0, use(FakeNight.raw(640, listOf(120..139, 630..639), seed = 9), 0..119), auto = true)
        assertEquals(Quality.GOOD, n.quality); assertEquals(120, n.down); assertTrue("from ${n.from}", n.from in 138..150); assertTrue("to ${n.to}", n.to in 626..632)
    }

    @Test fun anEveningInUseIsNoNight() {
        assertEquals(Quality.SHORT, SleepAnalysis.analyse(t0, use(FakeNight.raw(240, emptyList(), turns = false), 0..60, 100..140, 200..239), auto = true).quality)
        assertEquals(0 until 0, SleepAnalysis.rest(BooleanArray(0))); assertEquals(0, SleepAnalysis.rest(BooleanArray(50) { true }).count())
        // Long use in the night is being awake: only the longest part counts.
        assertEquals(131 until 500, SleepAnalysis.rest(BooleanArray(500) { it in 120..130 }))
    }

    @Test fun shortEmptyAndRestless() {
        assertEquals(Quality.SHORT, SleepAnalysis.analyse(t0, ByteArray(0)).quality)
        assertEquals(Quality.SHORT, SleepAnalysis.analyse(t0, FakeNight.raw(40, emptyList())).quality)
        assertEquals(Quality.NO_SLEEP, SleepAnalysis.analyse(t0, FakeNight.raw(180, listOf(0..179))).quality)
    }

    @Test fun alarmEndsTheNight() {
        val n = SleepAnalysis.analyse(t0, FakeNight.raw(480, listOf(0..9)), ring = t0 + 400 * 60_000L)
        assertEquals(400, n.phases.size); assertTrue(n.to in 390..400)
    }

    @Test fun phoneInUseIsAwakeAndGapsAreNotSleep() {
        val raw = FakeNight.raw(480, listOf(0..9))
        for (s in 240 * 60 until 246 * 60) raw[s] = Level.IN_USE.toByte()
        for (s in 300 * 60 until 390 * 60) raw[s] = 0
        val n = SleepAnalysis.analyse(t0, raw)
        assertTrue((240..245).all { n.phases[it] == Phase.AWAKE }); assertEquals(1, n.awakenings)
        assertEquals(Quality.GAPS, n.quality); assertEquals(90, n.missingMin)
    }

    @Test fun levels() {
        for (v in listOf(0.001, 0.02, 0.5, 5.0)) assertEquals(v, Level.decode(Level.encode(v)), v * 0.03)
        assertTrue(Level.encode(0.0) >= 1); assertTrue(Level.encode(9999.0) < Level.IN_USE)
    }

    @Test fun rising() {
        assertEquals(Rise.Grade.GOOD, Rise.grade(9.0)); assertEquals(Rise.Grade.GOOD, Rise.grade(10.6))
        assertEquals(Rise.Grade.SLOW, Rise.grade(19.0)); assertEquals(Rise.Grade.LATE, Rise.grade(31.0))
        // The awake check rang the same alarm again: one morning, not two.
        val l = Rise.parse(listOf("1000|61000|0", "1000|541000|1", "x|y|z", "9000000|9100000|2"), 0)
        assertEquals(2, l.size); assertEquals(9.0, l[0].minutes, 0.01); assertEquals(1, l[0].snoozes)
    }
}
