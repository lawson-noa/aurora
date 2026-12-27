package dev.aurora

import dev.aurora.core.AwakeProof
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

class AwakeTest {
    private val r = Random(5)
    /** [f] gives the extra acceleration at a moment, 50 samples a second. */
    private fun play(p: AwakeProof, sec: Int, noise: Double = 0.03, f: (Double) -> Double = { 0.0 }) {
        for (i in 0 until sec * 50) { val t = i / 50.0; p.feed(t, r.nextGaussian() * noise, r.nextGaussian() * noise, 9.81 + f(t) + r.nextGaussian() * noise) }
    }
    private fun gait(hz: Double, amp: Double) = { t: Double -> amp * sin(2 * PI * hz * t) + amp * .4 * sin(4 * PI * hz * t + 1) }

    @Test fun walkingProvesIt() {
        for ((hz, amp) in listOf(1.5 to 1.6, 1.8 to 2.5, 2.1 to 4.0)) {
            val p = AwakeProof(); play(p, 20, 0.2, gait(hz, amp))
            assertTrue("$hz Hz: ${p.steps}", p.isUp && p.steps in (15 * hz).toInt()..(22 * hz).toInt())
        }
    }
    @Test fun aFewStepsAreNotEnough() { val p = AwakeProof(); play(p, 5, 0.1, gait(1.8, 2.5)); assertFalse(p.isUp) }
    @Test fun lyingStillOrTurningOverProvesNothing() {
        val still = AwakeProof(); still.unlocked = true; play(still, 600); assertFalse("${still.handSec}", still.isUp)
        val turns = AwakeProof()
        play(turns, 600) { t -> if (t % 40 < 3) r.nextGaussian() * 2.5 else 0.0 }
        assertFalse("${turns.steps}", turns.isUp)
    }
    @Test fun phoneInHandProvesItOnlyWhenUnlocked() {
        val locked = AwakeProof(); play(locked, 120, 0.1); assertFalse(locked.isUp)
        val used = AwakeProof(); used.unlocked = true; play(used, 60, 0.1); assertTrue(used.isUp)
    }
}
