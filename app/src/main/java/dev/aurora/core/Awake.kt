package dev.aurora.core

import kotlin.math.sqrt

/** Counts steps from raw accelerometer samples (about 50 a second), without the activity permission. */
class StepCounter {
    private var slow = 9.81
    private var fast = 9.81
    private var last = Double.NaN
    private var armed = true
    private var lastStep = Double.NaN
    private var streak = 0
    /** Steps that belong to real walking: at least [MIN_STREAK] in a steady rhythm. */
    var steps = 0
        private set

    fun feed(t: Double, x: Double, y: Double, z: Double) {
        val m = sqrt(x * x + y * y + z * z)
        val dt = t - last
        last = t
        if (dt.isNaN() || dt <= 0 || dt > 1) { slow = m; fast = m; streak = 0; lastStep = Double.NaN; return }
        slow += dt / (1.0 + dt) * (m - slow)
        fast += dt / (0.06 + dt) * (m - fast)
        val d = fast - slow
        if (d < 0.2) armed = true
        if (armed && d > 0.9) {
            armed = false
            val gap = t - lastStep
            if (gap < 0.28) return          // rattle within one step
            lastStep = t
            streak = if (gap <= 1.2) streak + 1 else 1
            if (streak == MIN_STREAK) steps += MIN_STREAK else if (streak > MIN_STREAK) steps++
        }
    }

    companion object { const val MIN_STREAK = 7 }
}

/**
 * Decides that you're really up, so nobody has to lie waiting for the question.
 * Two proofs: walking with the phone, or using it in your hand. A phone that lies still with the
 * screen on, or one that moves because you turn over, proves nothing.
 */
class AwakeProof {
    private val walk = StepCounter()
    private val meter = MotionMeter { _, rms -> if (unlocked && rms > 0.06) handSec++ }
    /** Unlocked with the screen on. */
    var unlocked = false
    var handSec = 0
        private set
    val steps get() = walk.steps
    val isUp get() = walk.steps >= STEPS || handSec >= HAND_SEC

    fun feed(t: Double, x: Double, y: Double, z: Double) { walk.feed(t, x, y, z); meter.feed(t, x, y, z) }

    companion object { const val STEPS = 15; const val HAND_SEC = 45 }
}
