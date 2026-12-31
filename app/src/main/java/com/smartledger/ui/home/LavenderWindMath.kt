package com.smartledger.ui.home

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

internal enum class WindDirection(val sign: Float) { LEFT(-1f), RIGHT(1f) }

internal class StrokeDirectionLock {
    private var accumDxDp = 0f
    private var accumDyDp = 0f
    var locked: WindDirection? = null
        private set

    fun reset() {
        accumDxDp = 0f
        accumDyDp = 0f
        locked = null
    }

    fun begin() = reset()
    fun end() = reset()

    fun onDelta(dxPx: Float, dyPx: Float, density: Float): WindDirection? {
        if (locked != null || !density.isFinite() || density <= 0f) return null
        val x = accumDxDp + dxPx / density
        val y = accumDyDp + dyPx / density
        if (!x.isFinite() || !y.isFinite()) return null
        accumDxDp = x
        accumDyDp = y
        if (hypot(x, y) < 18f) return null
        locked = if (x >= 0f) WindDirection.RIGHT else WindDirection.LEFT
        return locked
    }
}

private const val ATTACK_SEC = 0.28f
private const val FADE_SEC = 0.31f
private const val RELEASE_START_SEC = 0.68f
private const val END_SEC = 1.95f
private const val WAVE_SPEED = 4.8f

private fun smooth(t: Float): Float {
    val u = t.coerceIn(0f, 1f)
    return u * u * (3f - 2f * u)
}

// Two simultaneous smoothsteps would reverse the lean by 0.178 per frame at 60 Hz.
// Cubic ends join a constant-speed middle with matching slopes. Even at full
// strength the sum of both peak speeds stays below 7.2 units per second.
private fun crossfade(t: Float, duration: Float): Float {
    val edge = 0.021f
    val distance = minOf(t, duration - t).coerceAtLeast(0f)
    val u = distance / edge
    val traveled = if (u < 1f) distance * u * (1f - u / 3f) else distance - edge / 3f
    val amount = traveled / (duration - 2f * edge / 3f)
    return if (t <= duration * 0.5f) amount else 1f - amount
}

internal class WindChannel {
    var strength = 0f
        private set
    var elapsedSec = 0f
        private set
    var active = false
        private set
    var fadingOut = false
        private set
    var fadeFrom = 0f
        private set
    var fadeElapsedSec = 0f
        private set
    var phase = 0f
        private set
    var attackFrom = 0f
        private set

    fun reset() {
        strength = 0f
        elapsedSec = 0f
        active = false
        fadingOut = false
        fadeFrom = 0f
        fadeElapsedSec = 0f
        phase = 0f
        attackFrom = 0f
    }

    fun attack() {
        attackFrom = strength
        elapsedSec = 0f
        active = true
        fadingOut = false
    }

    fun fade() {
        // A reversal before the first clock tick must cancel the silent attack too.
        active = strength > 0f
        fadingOut = active
        fadeFrom = strength
        fadeElapsedSec = 0f
    }

    fun step(dt: Float, crossing: Boolean) {
        if (!active) return
        if (fadingOut) {
            fadeElapsedSec = (fadeElapsedSec + dt).coerceAtMost(FADE_SEC)
            strength = fadeFrom * (1f - crossfade(fadeElapsedSec, FADE_SEC))
            if (fadeElapsedSec >= FADE_SEC) {
                active = false
                fadingOut = false
            }
        } else {
            elapsedSec = (elapsedSec + dt).coerceAtMost(END_SEC)
            strength = when {
                elapsedSec < ATTACK_SEC -> {
                    val rise = if (crossing) crossfade(elapsedSec, ATTACK_SEC)
                        else smooth(elapsedSec / ATTACK_SEC)
                    attackFrom + (1f - attackFrom) * rise
                }
                elapsedSec <= RELEASE_START_SEC -> 1f
                else -> 1f - smooth((elapsedSec - RELEASE_START_SEC) / (END_SEC - RELEASE_START_SEC))
            }
            if (elapsedSec >= END_SEC) active = false
        }
        phase = (phase + WAVE_SPEED * strength * dt) % LavenderWindMath.PERIOD
    }
}

internal class DualWindState {
    val rightChannel = WindChannel()
    val leftChannel = WindChannel()

    fun trigger(direction: WindDirection) {
        if (direction == WindDirection.RIGHT) {
            rightChannel.attack()
            leftChannel.fade()
        } else {
            leftChannel.attack()
            rightChannel.fade()
        }
    }

    fun step(dtSec: Float) {
        if (!dtSec.isFinite() || dtSec <= 0f) return
        val crossing = rightChannel.fadingOut || leftChannel.fadingOut
        rightChannel.step(dtSec, crossing)
        leftChannel.step(dtSec, crossing)
    }

    fun reset() {
        rightChannel.reset()
        leftChannel.reset()
    }
}

internal object LavenderWindMath {
    const val SWEEP_SLOTS = 6
    const val EMIT_SLOTS = 8
    const val TURN = (2 * PI).toFloat()
    // The GPU's slowest particle takes eight wave periods to cross the viewport.
    const val PERIOD = TURN * 8f
    private const val DECAY = 2.35f

    private fun finite(value: Float) = if (value.isFinite()) value else 0f
    private fun unit(value: Float) = finite(value).coerceIn(0f, 1f)

    fun injectWindGust(gust: Float, deltaPx: Float, density: Float = 1f): Float {
        if (!density.isFinite() || density <= 0f) return unit(gust)
        return (unit(gust) + abs(finite(deltaPx)) / density / 160f).coerceAtMost(1f)
    }

    data class Wind(val phase: Float, val gust: Float)

    /** Integrate velocity analytically so the same gesture travels equally far at 60 and 120 Hz. */
    fun stepWind(phase: Float, gust: Float, dtSec: Float): Wind =
        stepWind(phase, gust, dtSec, ::Wind)

    // The clock writes results straight into its existing frame, including on idle frames.
    inline fun <T> stepWind(phase: Float, gust: Float, dtSec: Float, write: (Float, Float) -> T): T {
        val dt = finite(dtSec).coerceAtLeast(0f)
        val current = unit(gust)
        val next = current * exp(-DECAY * dt)
        val angle = (finite(phase).toDouble() + 0.82 * dt + 4.8 * (current - next) / DECAY) % PERIOD
        return write((if (angle < 0.0) angle + PERIOD else angle).toFloat() % PERIOD, next)
    }

    fun signedStrength(dual: DualWindState) =
        (dual.rightChannel.strength - dual.leftChannel.strength).coerceIn(-1f, 1f)

    fun peakStrength(dual: DualWindState) = maxOf(dual.rightChannel.strength, dual.leftChannel.strength)

    data class SweepPulse(
        val x: Float = -10f, val y: Float = -10f, val dirX: Float = 1f, val dirY: Float = 0f,
        val age: Float = 1f, val strength: Float = 0f
    )

    fun stepSweepPulse(pulse: SweepPulse, dtSec: Float, lifetimeSec: Float): SweepPulse =
        advancePulse(pulse.age, pulse.strength, dtSec, lifetimeSec) { age, strength ->
            pulse.copy(age = age, strength = strength)
        }

    inline fun <T> advancePulse(
        age: Float, strength: Float, dtSec: Float, lifetimeSec: Float, write: (Float, Float) -> T
    ): T {
        val old = unit(age)
        if (!age.isFinite() || old >= 1f || !lifetimeSec.isFinite() || lifetimeSec <= 0f) {
            return write(1f, 0f)
        }
        val next = (old + finite(dtSec).coerceAtLeast(0f) / lifetimeSec).coerceAtMost(1f)
        return write(next, unit(strength) * ((1f - next) / (1f - old)))
    }

    fun sweepTravelPos(pulse: SweepPulse, travelFactor: Float): Pair<Float, Float> {
        val distance = unit(pulse.age) * finite(travelFactor).coerceAtLeast(0f)
        return finite(pulse.x + pulse.dirX * distance) to finite(pulse.y + pulse.dirY * distance)
    }

    // The overlay reads both values every frame. Keep them unboxed, including mid-gust.
    @JvmInline
    value class EnvelopeSympathy private constructor(private val packed: Long) {
        constructor(rollDeg: Float, liftDp: Float) : this(
            (rollDeg.toRawBits().toLong() shl 32) or (liftDp.toRawBits().toLong() and 0xffffffffL)
        )
        val rollDeg get() = Float.fromBits((packed shr 32).toInt())
        val liftDp get() = Float.fromBits(packed.toInt())
    }

    fun envelopeGaleSympathy(signedStrength: Float, seconds: Float): EnvelopeSympathy {
        val signed = finite(signedStrength).coerceIn(-1f, 1f)
        if (signed == 0f) return EnvelopeSympathy(0f, 0f)
        val t = (finite(seconds) % 4f) * TURN
        val magnitude = abs(signed)
        // Round off the cusp of abs() as the letter passes through neutral.
        val lift = magnitude * (2f - magnitude) * magnitude
        return EnvelopeSympathy(signed * (3.6f + 0.9f * sin(0.5f * t)),
            lift * (3.4f + 1.6f * cos(0.75f * t)))
    }

    fun wavePhase(x: Float, y: Float, phase: Float): Float =
        17f * unit(x) + 44f * unit(y) - finite(phase)

    fun swayAmplitude(heightFromRoot: Float, gust: Float): Float {
        val h = unit(heightFromRoot)
        return h * h * (3f - 2f * h) * (0.008f + 0.014f * unit(gust))
    }

    fun stalkSway(x: Float, heightFromRoot: Float, phase: Float, gust: Float): Float {
        val a = 9.5f * unit(x) + 1.3f * (1f - unit(heightFromRoot)) - finite(phase)
        return swayAmplitude(heightFromRoot, gust) *
            (0.74f * sin(a) + 0.26f * sin(a * 2f + unit(x) * 4f))
    }

    data class Swirl(val angle: Float, val alpha: Float)

    fun petalSwirl(index: Int, count: Int, degrees: Float, reveal: Float, seconds: Float): Swirl {
        val p = unit(reveal)
        val angle = TURN * (index.toFloat() / count.coerceAtLeast(1) +
            (finite(degrees) % 360f) / 360f + finite(seconds) / 24f) + (1f - p) * 0.92f
        return Swirl(angle, p * (0.64f + 0.26f * cos(angle)))
    }
}
