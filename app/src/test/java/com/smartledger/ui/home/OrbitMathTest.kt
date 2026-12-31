package com.smartledger.ui.home

import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import com.smartledger.ui.home.OrbitMath.GALAXY_BASE_OMEGA_RAD_PER_SEC
import com.smartledger.ui.home.OrbitMath.GALAXY_MAX_BOOST_OMEGA
import com.smartledger.ui.home.OrbitMath.GALAXY_TURN
import com.smartledger.ui.home.OrbitMath.computeOrbitNode
import com.smartledger.ui.home.OrbitMath.injectGalaxyScrollBoost
import com.smartledger.ui.home.OrbitMath.stepGalaxyFlow
import com.smartledger.ui.home.OrbitMath.nearestSnapAngle
import com.smartledger.ui.home.OrbitMath.normalizePositiveDegrees
import com.smartledger.ui.home.OrbitMath.normalizeSignedDegrees
import com.smartledger.ui.home.OrbitMath.orbitalWheelTransform
import com.smartledger.ui.home.OrbitMath.scrollOrbitDegrees
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class OrbitMathTest {
    private fun node(angle: Float, index: Int = 0) =
        computeOrbitNode(index, 5, angle, 180f, 120f, 100f, 58f)

    private fun close(expected: Float, actual: Float) = assertEquals(expected, actual, 0.0001f)

    @Test fun restingHudIsHiddenAndHasNoFlareOrTimeout() {
        val hud = CosmicHudState()
        assertFalse(hud.visible)
        assertEquals(0, hud.lastInteractionSeq)
        assertFalse(hud.shouldAutoSleep(30_000L, pausedByDialogOrScroll = false))
        close(0f, hud.wakeFlareTarget(flareActive = true))
    }

    @Test fun firstCoreTapWakesAndSecondTapOpensBalance() {
        val hud = CosmicHudState()
        var opens = 0
        hud.onCoreTap { opens++ }
        assertTrue(hud.visible)
        assertEquals(0, opens)
        assertEquals(1, hud.lastInteractionSeq)
        close(1f, hud.wakeFlareTarget(flareActive = true))
        close(0.38f, hud.wakeFlareTarget(flareActive = false))

        hud.onCoreTap { opens++ }
        assertTrue(hud.visible)
        assertEquals(1, opens)
        assertEquals(2, hud.lastInteractionSeq)
    }

    @Test fun touchingRefreshesActivityWithoutChangingVisibility() {
        val hud = CosmicHudState()
        hud.touch()
        assertFalse(hud.visible)
        assertEquals(1, hud.lastInteractionSeq)
        hud.wake()
        val seq = hud.lastInteractionSeq
        hud.touch()
        assertEquals(seq + 1, hud.lastInteractionSeq)
        assertTrue(hud.visible)
    }

    @Test fun autoSleepStartsAtTwentySecondsAndWaitsForDialogsAndScrolling() {
        val hud = CosmicHudState()
        hud.wake()
        assertFalse(hud.shouldAutoSleep(19_999L, pausedByDialogOrScroll = false))
        assertTrue(hud.shouldAutoSleep(20_000L, pausedByDialogOrScroll = false))
        assertTrue(hud.shouldAutoSleep(20_001L, pausedByDialogOrScroll = false))
        assertFalse(hud.shouldAutoSleep(20_000L, pausedByDialogOrScroll = true))
        assertFalse(hud.shouldAutoSleep(60_000L, pausedByDialogOrScroll = true))
    }

    @Test fun sleepClearsTheGlowAndTheNextTapOnlyWakes() {
        val hud = CosmicHudState()
        hud.wake()
        hud.sleep()
        assertFalse(hud.visible)
        close(0f, hud.wakeFlareTarget(flareActive = false))
        assertFalse(hud.shouldAutoSleep(20_000L, pausedByDialogOrScroll = false))
        hud.onCoreTap { fail("A sleeping core should only wake") }
        assertTrue(hud.visible)
        assertEquals(2, hud.lastInteractionSeq)
    }

    @Test fun frontBottomIsTheFullStrengthSpotlight() {
        val n = node(0f)
        close(180f, n.x)
        close(178f, n.y)
        close(1f, n.depth)
        close(1.12f, n.scale)
        close(1f, n.alpha)
        close(1f, n.focusFactor)
        assertTrue(n.isInFrontOfSun)
    }

    @Test fun backTopTucksBehindTheSun() {
        val n = node(180f)
        close(180f, n.x)
        close(62f, n.y)
        close(0f, n.depth)
        close(0.60f, n.scale)
        close(0.46f, n.alpha)
        close(0f, n.focusFactor)
        assertFalse(n.isInFrontOfSun)
    }

    @Test fun quarterTurnsAndIntermediateFocusAreSymmetric() {
        close(280f, node(90f).x)
        close(80f, node(-90f).x)
        close(120f, node(90f).y)
        close(0.5f, node(90f).depth)
        close(0.25f, node(-60f).focusFactor)
        close(0.25f, node(60f).focusFactor)
        close(0f, node(-120f).focusFactor)
        assertEquals(node(60f), node(780f))
    }

    @Test fun fiveNodesHaveDistinctPositionsAndOrderedDepthPlanes() {
        val nodes = List(5) { node(0f, it) }
        assertEquals(listOf(0f, 72f, 144f, -144f, -72f), nodes.map { it.angleDeg })
        assertEquals(5, nodes.map { it.x to it.y }.distinct().size)
        val (front, back) = nodes.partition { it.isInFrontOfSun }
        assertEquals(listOf(0, 1, 4), front.map { it.index })
        assertEquals(listOf(2, 3), back.map { it.index })
        assertTrue(front.minOf { it.depth } > back.maxOf { it.depth })
        assertEquals(0, front.maxBy { it.depth }.index)
    }

    @Test fun normalizationHonorsBothHalfOpenIntervals() {
        close(180f, normalizeSignedDegrees(-540f))
        close(180f, normalizeSignedDegrees(540f))
        close(-179f, normalizeSignedDegrees(181f))
        close(179f, normalizeSignedDegrees(-181f))
        close(359.5f, normalizePositiveDegrees(-720.5f))
        close(0f, normalizePositiveDegrees(-360f))
        for (i in -1080..1080) {
            val a = normalizeSignedDegrees(i.toFloat())
            val b = normalizePositiveDegrees(i.toFloat())
            assertTrue(a > -180f && a <= 180f && b >= 0f && b < 360f)
            close(b, normalizePositiveDegrees(a))
        }
        assertTrue(normalizePositiveDegrees(-Float.MIN_VALUE) < 360f)
        close(0f, normalizeSignedDegrees(Float.NaN))
        close(0f, normalizePositiveDegrees(Float.POSITIVE_INFINITY))
    }

    @Test fun outerTrackClearsTheSunAndPlanetsOverAFullRevolution() {
        // Layout design units before the common scale for small screens.
        for (width in listOf(360f, 393f, 490f)) {
            for (withRefund in listOf(true, false)) {
                val cx = width / 2f
                val cy = if (withRefund) 164f else 148f
                val rx = cx - OrbitMath.SIDE_RESERVE_DP
                val ry = OrbitMath.ORBIT_HEIGHT_RADIUS_DP
                for (degree in 0 until 360) {
                    val planet = computeOrbitNode(0, 5, degree.toFloat(), cx, cy, rx, ry)
                    val scale = 1f + 0.10f * planet.focusFactor
                    val halfWidth = 34f * scale
                    val halfHeight = (if (withRefund) 25f else 18f) * scale
                    val x = OrbitMath.badgeCoordinate(planet.x, cx, rx, halfWidth, 3f)
                    val y = OrbitMath.badgeCoordinate(planet.y, cy, ry, halfHeight, 3f)
                    assertTrue(x in halfWidth..(2f * cx - halfWidth))
                    assertTrue(y in halfHeight..(2f * cy - halfHeight))
                    fun clearance(px: Float, py: Float) = hypot(
                        (abs(x - px) - halfWidth).coerceAtLeast(0f),
                        (abs(y - py) - halfHeight).coerceAtLeast(0f)
                    )
                    assertTrue(clearance(cx, cy) > 68f)
                    assertTrue(clearance(planet.x, planet.y) > 22f * planet.scale)
                }
            }
        }
        close(90f, OrbitMath.badgeCoordinate(90f, 90f, 0f, 36f, 3f))
    }

    @Test fun saturnRingsPassOutsideTheBalanceAndTheirOwnCaption() {
        // The tightest orbit before uniform scaling for smaller windows.
        val cx = OrbitMath.STAGE_WIDTH_DP / 2f
        val cy = 148f
        val rx = cx - OrbitMath.SIDE_RESERVE_DP
        val ry = OrbitMath.ORBIT_HEIGHT_RADIUS_DP
        for (degree in 0 until 360) {
            val saturn = computeOrbitNode(0, 5, degree.toFloat(), cx, cy, rx, ry)
            val scale = 1f + 0.10f * saturn.focusFactor
            val hw = 29f * scale
            val hh = 18f * scale
            val badgeX = OrbitMath.badgeCoordinate(saturn.x, cx, rx, hw, 3f)
            val badgeY = OrbitMath.badgeCoordinate(saturn.y, cy, ry, hh, 3f)
            // Sample the outer tilted ellipse of the 74 dp stardust ring.
            for (sample in 0 until 360 step 3) {
                val angle = Math.toRadians(sample.toDouble())
                val u = cos(angle).toFloat() * saturn.scale
                val v = sin(angle).toFloat() * saturn.scale
                val x = saturn.x + 33.5f * u - 3.8f * v
                val y = saturn.y + 10.6f * u + 11.5f * v
                assertTrue(abs(x - badgeX) > hw || abs(y - badgeY) > hh)
                if (saturn.isInFrontOfSun) {
                    assertTrue(abs(x - cx) > 60.5f || abs(y - cy) > 15.5f)
                    assertTrue(abs(x - cx) > 49f || abs(y - cy) > 32.5f)
                }
            }
        }
    }

    @Test fun snapIsAlwaysLocalEvenAcrossTurnBoundaries() {
        for ((input, expected) in listOf(
            35.9f to 0f, 36.1f to 72f, -36.1f to -72f, -110f to -144f,
            359f to 360f, -359f to -360f, 801f to 792f, -1091f to -1080f
        )) close(expected, nearestSnapAngle(input, 5))
        for (i in -1200..1200) {
            val snap = nearestSnapAngle(i.toFloat(), 5)
            assertTrue(abs(snap - i) <= 36f)
            close(0f, snap % 72f)
        }
        close(90f, nearestSnapAngle(80f, 4))
        close(0f, nearestSnapAngle(Float.NaN, 5))
        assertThrows(IllegalArgumentException::class.java) { nearestSnapAngle(1f, 0) }
        assertThrows(IllegalArgumentException::class.java) {
            computeOrbitNode(0, 0, 0f, 0f, 0f, 1f, 1f)
        }
    }

    @Test fun scrollingIsContinuousWithMixedRowHeightsAndPastOneTurn() {
        var previous = 0f
        var travelPx = 0
        for (index in 0..50) {
            val stride = if (index % 2 == 0) 36 else 143
            for (offset in 0..stride) {
                val now = scrollOrbitDegrees((travelPx + offset).toFloat(), 2f)
                assertTrue(now >= previous && now - previous <= 0.276f)
                previous = now
            }
            travelPx += stride
            close(previous, scrollOrbitDegrees(travelPx.toFloat(), 2f))
        }
        assertTrue(previous > 360f)
    }

    @Test fun invalidAndExtremeScrollInputsAreBounded() {
        for (bad in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            close(0f, scrollOrbitDegrees(77f, bad))
        }
        close(0f, scrollOrbitDegrees(Float.NaN, 2f))
        close(0f, scrollOrbitDegrees(Float.NEGATIVE_INFINITY, 2f))
        close(0f, scrollOrbitDegrees(Float.MAX_VALUE, Float.MIN_VALUE))
        assertTrue(scrollOrbitDegrees(Float.MAX_VALUE, 1f).isFinite())
    }

    @Test fun scrollingRotatesByPointFiveFiveDegreesPerDpInEitherDirection() {
        for (density in listOf(1f, 1.5f, 2.625f, 4f)) {
            close(0.55f, scrollOrbitDegrees(density, density))
            close(55f, scrollOrbitDegrees(100f * density, density))
            close(-110f, scrollOrbitDegrees(-200f * density, density))
        }
    }

    private val neutral = WheelTransform(1f, 1f, 0f, 0f)

    @Test fun readingZoneIsFlatIncludingItsBoundaries() {
        for (center in 300..540) {
            assertEquals(neutral, orbitalWheelTransform(center.toFloat(), 1000f, 3f))
        }
    }

    @Test fun bothEdgesEaseSymmetricallyAndClampOutsideTheViewport() {
        var previous = neutral
        for (distance in 0..800) {
            val top = orbitalWheelTransform(420f - distance, 1000f, 2f)
            val bottom = orbitalWheelTransform(420f + distance, 1000f, 2f)
            close(top.alpha, bottom.alpha)
            close(top.scale, bottom.scale)
            close(top.translationXPx, bottom.translationXPx)
            close(top.rotationXDeg, -bottom.rotationXDeg)
            assertTrue(top.scale in 0.76f..previous.scale && top.alpha in 0.40f..previous.alpha)
            assertTrue(top.translationXPx in previous.translationXPx..80f)
            assertTrue(top.rotationXDeg in -24f..previous.rotationXDeg)
            assertTrue(previous.alpha - top.alpha < 0.003f)
            previous = top
        }
        close(0.40f, previous.alpha)
        close(0.76f, previous.scale)
        close(80f, previous.translationXPx)
        close(-24f, previous.rotationXDeg)
    }

    @Test fun billsTiltInOppositeDirectionsAboveAndBelowTheFocalPoint() {
        val above = orbitalWheelTransform(110f, 1000f, 1f)
        val below = orbitalWheelTransform(730f, 1000f, 1f)
        close(-12f, above.rotationXDeg)
        close(12f, below.rotationXDeg)
        close(0.88f, above.scale)
        close(0.70f, below.alpha)
        close(11.71573f, above.translationXPx) // 40 * (1 - cos(45 degrees))
    }

    @Test fun wheelScalesOnlyTheLateralOffsetWithDensity() {
        val unit = orbitalWheelTransform(90f, 1000f, 1f)
        val dense = orbitalWheelTransform(270f, 3000f, 3f)
        close(unit.translationXPx * 3f, dense.translationXPx)
        close(unit.scale, dense.scale)
        close(unit.alpha, dense.alpha)
        close(unit.rotationXDeg, dense.rotationXDeg)
    }

    @Test fun wheelClampsFiniteOffscreenCentersAtBothExtremes() {
        val top = orbitalWheelTransform(-Float.MAX_VALUE, 1000f, 1f)
        val bottom = orbitalWheelTransform(Float.MAX_VALUE, 1000f, 1f)
        assertEquals(orbitalWheelTransform(-280f, 1000f, 1f), top)
        assertEquals(orbitalWheelTransform(1120f, 1000f, 1f), bottom)
        close(40f, top.translationXPx)
        close(24f, bottom.rotationXDeg)
    }

    @Test fun missingLayoutDataReturnsNeutralTransform() {
        for (bad in listOf(0f, -1f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)) {
            assertEquals(neutral, orbitalWheelTransform(0f, bad, 2f))
            assertEquals(neutral, orbitalWheelTransform(0f, 800f, bad))
            if (!bad.isFinite()) assertEquals(neutral, orbitalWheelTransform(bad, 800f, 2f))
        }
        assertEquals(neutral, orbitalWheelTransform(0f, Float.MIN_VALUE, 2f))
        assertEquals(neutral, orbitalWheelTransform(0f, 800f, Float.MAX_VALUE))
    }

    @Test fun eitherSwipeDirectionAddsTheSameDensityIndependentImpulse() {
        val initial = 0.1f
        val first = injectGalaxyScrollBoost(initial, 24f, 1f)
        assertTrue(first > initial)
        for (density in listOf(1f, 2.625f, 4f)) {
            close(first, injectGalaxyScrollBoost(initial, -24f * density, density))
            close(first, injectGalaxyScrollBoost(initial, 24f * density, density))
        }
        close(2f * (first - initial), injectGalaxyScrollBoost(0f, 48f, 1f))
        close(initial, injectGalaxyScrollBoost(initial, 0f, 2f))
        close(0.90f, injectGalaxyScrollBoost(first, -Float.MAX_VALUE, 0.1f))
        close(GALAXY_MAX_BOOST_OMEGA, injectGalaxyScrollBoost(4f, 10f, 2f))
        close(initial, injectGalaxyScrollBoost(initial, 24f, 0f))
        close(initial, injectGalaxyScrollBoost(initial, Float.NaN, 2f))
    }

    @Test fun alternatingGesturesAndWrapAlwaysAdvanceClockwise() {
        var angle = GALAXY_TURN - 0.0001f
        var boost = 0f
        var turns = 0
        repeat(3600) { i ->
            val speed = injectGalaxyScrollBoost(boost, if (i % 2 == 0) 8f else -8f, 2f)
            val (next, remaining) = stepGalaxyFlow(angle, speed, 1f / 60f)
            if (next < angle) turns++
            val delta = if (next < angle) next + GALAXY_TURN - angle else next - angle
            assertTrue(next >= 0f && next < GALAXY_TURN)
            assertTrue(delta > 0f && delta < 0.017f)
            close((GALAXY_BASE_OMEGA_RAD_PER_SEC + remaining) / 60f, delta)
            angle = next
            boost = remaining
        }
        assertTrue(turns > 1)
    }

    @Test fun boostDecaysExponentiallyToTheCalmEightyFiveSecondRevolution() {
        val (angle, boost) = stepGalaxyFlow(0f, 0.8f, 0.04f)
        close(0.8f * kotlin.math.exp(-2.6f * 0.04f), boost)
        close((GALAXY_TURN / 85f + boost) * 0.04f, angle)
        var speed = boost
        repeat(160) {
            val next = stepGalaxyFlow(0f, speed, 0.05f).second
            assertTrue(next in 0f..speed)
            speed = next
        }
        close(0f, speed)
        close(GALAXY_TURN / 85f, stepGalaxyFlow(0f, speed, 0.05f).first / 0.05f)
    }

    @Test fun frameGapsAndInvalidInputCannotLaunchTheGalaxyAcrossTheScreen() {
        assertEquals(1f to 0.6f, stepGalaxyFlow(1f, 0.6f, -10f))
        assertEquals(stepGalaxyFlow(1f, 0.9f, 0.05f), stepGalaxyFlow(1f, 5f, 300f))
        assertEquals(0f to 0f, stepGalaxyFlow(Float.NaN, Float.POSITIVE_INFINITY, Float.NaN))
        close(GALAXY_TURN - 1f, stepGalaxyFlow(-1f, 0f, 0f).first)
        close(0f, stepGalaxyFlow(GALAXY_TURN, -1f, 0f).first)
    }

    @Test fun consumedScrollDismissesMetricsAndImpulsesTheSkyInBothDirections() {
        for (direction in listOf(-1f, 1f)) {
            val clock = GalaxyFlowClock()
            var dismissals = 0
            val scroll = OrbitScroll(mutableDoubleStateOf(0.0), 2f, clock, onVerticalScrollStart = { dismissals++ })
            scroll.onPostScroll(Offset.Zero, Offset(0f, 40f), NestedScrollSource.UserInput)
            clock.advance(0.05f)
            close(GALAXY_BASE_OMEGA_RAD_PER_SEC * 0.05f, clock.galaxyPhase.toFloat())
            scroll.onPostScroll(Offset(1f, 0.5f * direction), Offset.Zero, NestedScrollSource.UserInput)
            assertEquals(0, dismissals)
            scroll.onPostScroll(Offset(0f, 40f * direction), Offset.Zero, NestedScrollSource.UserInput)
            assertEquals(1, dismissals)
            clock.advance(0.05f)
            assertTrue(clock.galaxyPhase > GALAXY_BASE_OMEGA_RAD_PER_SEC * 0.10f)
        }
    }

    @Test fun fractionalOrbitalRatesStayContinuousBeyondTwentyTurns() {
        val clock = GalaxyFlowClock()
        val rates = floatArrayOf(0.037f, GalaxyParticleField.keplerSpeed(1.5f),
            GalaxyParticleField.keplerSpeed(0.1f))
        repeat(3600) {
            val before = clock.galaxyPhase
            clock.impulse(500f, 1f)
            clock.advance(0.05f)
            val after = clock.galaxyPhase
            assertTrue(after > before && after - before < 0.05)
            for (rate in rates) {
                val delta = (after - before) * rate
                assertTrue(sin(delta) > 0.0 && cos(delta) > 0.99)
            }
        }
        assertTrue(clock.galaxyPhase > 20.0 * GALAXY_TURN)
    }

    @Test fun revealedOrbsFaceTheMeasuredCenterThroughoutTheSwirl() {
        val motion = OrbitMotion(CoroutineScope(EmptyCoroutineContext), mutableFloatStateOf(0f), mutableFloatStateOf(0f))
        val reveal = mutableFloatStateOf(0f)
        val orbit = OrbPaths(motion, reveal, 125f, 67f, 1f)
        assertFalse(motion.orbsVisible)
        close(32f, orbit.offset)
        close(0.86f, orbit.expansion)
        motion.revealOrbs()
        val start = motion.lastInteractionSeq
        motion.drag(-173f)
        assertTrue(motion.orbsVisible && motion.lastInteractionSeq > start)
        for (p in listOf(0.05f, 0.5f, 1f)) {
            reveal.floatValue = p
            repeat(5) { index ->
                val node = computeOrbitNode(index, 5, orbit.offset, 202f, 130f,
                    orbit.rx * orbit.expansion, orbit.ry * orbit.expansion)
                val d = orbit.sunDirection(index)
                val distance = hypot(202f - node.x, 130f - node.y)
                close((202f - node.x) / distance, d.x)
                close((130f - node.y) / distance, d.y)
            }
        }
        close(-173f, orbit.offset)
        close(1f, orbit.expansion)
        motion.hideOrbs()
        assertFalse(motion.orbsVisible)
    }
}
