package com.smartledger.ui.home

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.round
import kotlin.math.sin

data class OrbitNode(
    val index: Int,
    val angleDeg: Float,
    val x: Float,
    val y: Float,
    val depth: Float,
    val scale: Float,
    val alpha: Float,
    val isInFrontOfSun: Boolean,
    val focusFactor: Float
)

data class WheelTransform(
    val scale: Float,
    val alpha: Float,
    val translationXPx: Float,
    val rotationXDeg: Float
)

object OrbitMath {
    private val neutral = WheelTransform(1f, 1f, 0f, 0f)
    private const val DEGREES_PER_DP = 0.55f
    const val MAX_ARC_X_DP = 40f
    const val GALAXY_TURN = (2.0 * PI).toFloat()
    const val GALAXY_BASE_OMEGA_RAD_PER_SEC = (2.0 * PI / 85.0).toFloat()
    const val GALAXY_MAX_BOOST_OMEGA = 0.90f
    const val GALAXY_BOOST_DECAY_RATE = 2.6f
    private const val IMPULSE_PER_DP = 0.0036f
    const val FOCAL_FRACTION = 0.42f
    // At full size the tilted rings of Saturn must pass outside the balance text.
    const val STAGE_WIDTH_DP = 396f
    const val SIDE_RESERVE_DP = 95f
    const val ORBIT_HEIGHT_RADIUS_DP = 76f

    fun normalizeSignedDegrees(deg: Float): Float {
        if (!deg.isFinite()) return 0f
        val remainder = deg % 360f
        return when {
            remainder <= -180f -> remainder + 360f
            remainder > 180f -> remainder - 360f
            else -> remainder
        }
    }

    fun normalizePositiveDegrees(deg: Float): Float {
        val signed = normalizeSignedDegrees(deg)
        val positive = if (signed < 0f) signed + 360f else signed
        // A tiny negative angle can round up to exactly 360 in Float.
        return if (positive == 360f || positive == 0f) 0f else positive
    }

    fun computeOrbitNode(
        index: Int,
        count: Int,
        orbitOffsetDeg: Float,
        centerX: Float,
        centerY: Float,
        radiusX: Float,
        radiusY: Float
    ): OrbitNode {
        require(count > 0)
        val angle = normalizeSignedDegrees(index * (360f / count) + orbitOffsetDeg)
        val rad = Math.toRadians(angle.toDouble())
        val sinA = sin(rad).toFloat()
        val cosA = cos(rad).toFloat()
        val depth = ((cosA + 1f) * 0.5f).coerceIn(0f, 1f)
        val front = cosA.coerceAtLeast(0f)
        return OrbitNode(
            index, angle, centerX + radiusX * sinA, centerY + radiusY * cosA,
            depth, 0.60f + 0.52f * depth, 0.46f + 0.54f * depth,
            cosA >= 0f, front * front
        )
    }

    /**
     * Project one axis onto the outer caption track. The early saturation keeps
     * the caption clear of its planet near the four diagonals.
     */
    fun badgeCoordinate(
        coordinate: Float, center: Float, orbitRadius: Float, halfExtent: Float, margin: Float
    ): Float {
        if (orbitRadius <= 0f) return center
        val direction = ((coordinate - center) * 1.45f / orbitRadius).coerceIn(-1f, 1f)
        return coordinate + (center - orbitRadius - halfExtent - margin) * direction
    }

    /** Keep the turn number so crossing zero never causes a long reverse animation. */
    fun nearestSnapAngle(orbitOffsetDeg: Float, count: Int): Float {
        require(count > 0)
        if (!orbitOffsetDeg.isFinite()) return 0f
        val step = 360.0 / count
        return (round(orbitOffsetDeg / step) * step).toFloat()
    }

    /** Signed, unwrapped phase from distance actually consumed by the list. */
    fun scrollOrbitDegrees(scrollPx: Float, density: Float): Float {
        if (!scrollPx.isFinite() || !density.isFinite() || density <= 0f) return 0f
        val degrees = scrollPx / density * DEGREES_PER_DP
        return if (degrees.isFinite()) degrees else 0f
    }

    private fun boundedBoost(value: Float) =
        if (value.isFinite()) value.coerceIn(0f, GALAXY_MAX_BOOST_OMEGA) else 0f

    /** Both directions add angular speed. Distance is in physical pixels. */
    fun injectGalaxyScrollBoost(currentBoost: Float, scrollDeltaPx: Float, density: Float): Float {
        val speed = boundedBoost(currentBoost)
        if (!density.isFinite() || density <= 0f || !scrollDeltaPx.isFinite()) return speed
        return (speed + abs(scrollDeltaPx) / density * IMPULSE_PER_DP).coerceAtMost(GALAXY_MAX_BOOST_OMEGA)
    }

    /** Return the next clockwise angle and the remaining excess angular speed. */
    fun stepGalaxyFlow(angleRad: Float, boostOmega: Float, dtSec: Float): Pair<Float, Float> {
        val dt = if (dtSec.isFinite()) dtSec.coerceIn(0f, 0.05f) else 0f
        val boost = boundedBoost(boostOmega) * exp(-dt * GALAXY_BOOST_DECAY_RATE)
        val start = if (angleRad.isFinite()) angleRad % GALAXY_TURN else 0f
        val next = (start + (GALAXY_BASE_OMEGA_RAD_PER_SEC + boost) * dt) % GALAXY_TURN
        val wrapped = if (next < 0f) next + GALAXY_TURN else next
        return (if (wrapped >= GALAXY_TURN) 0f else wrapped) to boost
    }

    /** Measure depth from the untransformed center, keeping the reading band flat. */
    fun orbitalWheelTransform(
        itemCenterY: Float,
        viewportHeight: Float,
        density: Float
    ): WheelTransform {
        val halfHeight = viewportHeight * 0.5f
        val maxArcPx = MAX_ARC_X_DP * density
        if (!itemCenterY.isFinite() || !halfHeight.isFinite() || halfHeight <= 0f ||
            !maxArcPx.isFinite() || maxArcPx <= 0f
        ) return neutral
        val focalCenterY = FOCAL_FRACTION * viewportHeight
        val normalized = ((itemCenterY - focalCenterY) / halfHeight).coerceIn(-1.4f, 1.4f)
        val distance = abs(normalized)
        if (distance <= 0.24f) return neutral
        val t = ((distance - 0.24f) / 0.76f).coerceAtMost(1f)
        val eased = t * t * (3f - 2f * t)
        val theta = eased * (PI / 2.0)
        return WheelTransform(
            scale = 1f - 0.24f * eased,
            alpha = (1f - 0.60f * eased).coerceAtLeast(0.40f),
            translationXPx = (1f - cos(theta).toFloat()) * maxArcPx,
            rotationXDeg = (if (normalized < 0f) -24f else 24f) * eased
        )
    }
}
