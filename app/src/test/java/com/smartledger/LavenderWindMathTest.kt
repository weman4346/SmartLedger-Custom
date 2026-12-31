package com.smartledger

import com.smartledger.ui.home.EnvelopeChoreography
import com.smartledger.ui.home.EnvelopePhase
import com.smartledger.ui.home.lavenderLayout
import com.smartledger.ui.home.GalaxyFlowClock
import com.smartledger.ui.home.LavenderWind
import com.smartledger.ui.home.LavenderWindFrame
import com.smartledger.ui.home.LavenderWindMath as Wind
import com.smartledger.ui.home.DualWindState
import com.smartledger.ui.home.StrokeDirectionLock
import com.smartledger.ui.home.WindDirection
import com.smartledger.ui.home.lavenderCoverScale
import com.smartledger.ui.home.lavenderStalkHeight
import com.smartledger.ui.home.lavenderStalkSpan
import com.smartledger.ui.home.STALK_HEIGHT
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class LavenderWindMathTest {
    @Test fun directionLocksOnceAtNetThresholdUntilTheNextGesture() {
        val lock = StrokeDirectionLock()
        lock.begin()
        assertNull(lock.onDelta(-10f, 0f, 2f))
        assertNull(lock.onDelta(44f, 0f, 2f))
        assertEquals(WindDirection.RIGHT, lock.onDelta(2f, 0f, 2f))
        repeat(50) {
            assertNull(lock.onDelta(-180f, 80f, 1f))
            assertNull(lock.onDelta(100f, 0f, 1f))
        }
        assertEquals(WindDirection.RIGHT, lock.locked)
        lock.end()
        assertNull(lock.locked)
        lock.begin()
        assertEquals(WindDirection.LEFT, lock.onDelta(-12f, 15f, 1f))
        lock.reset()
        assertEquals(WindDirection.RIGHT, lock.onDelta(0f, -18f, 1f))
    }

    @Test fun malformedStrokesAndInvalidTimeCannotPoisonWind() {
        val lock = StrokeDirectionLock()
        val wind = LavenderWind()
        wind.beginStroke(0.4f, 0.8f)
        val dual = DualWindState()
        dual.trigger(WindDirection.RIGHT)
        dual.step(0.14f)
        val phase = dual.rightChannel.phase
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -1f, 0f)) {
            assertNull(lock.onDelta(50f, 1f, bad))
            if (!bad.isFinite()) {
                assertNull(lock.onDelta(bad, 80f, 1f))
                assertNull(lock.onDelta(80f, bad, 1f))
                wind.dragStroke(bad, 0.8f, 100f, 0f, 1f)
                assertEquals(0f, Wind.envelopeGaleSympathy(bad, 0f).rollDeg, 0f)
            }
            dual.step(bad)
            assertEquals(0.5f, Wind.signedStrength(dual), 1e-6f)
            assertEquals(phase, dual.rightChannel.phase, 0f)
            wind.dragStroke(0.4f, 0.8f, -100f, 0f, bad)
        }
        assertNull(lock.onDelta(Float.MAX_VALUE, 0f, Float.MIN_VALUE))
        assertEquals(WindDirection.LEFT, lock.onDelta(-18f, 0f, 1f))
        wind.dragStroke(0.4f, 0.8f, 20f, 0f, 1f)
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f)) wind.step(bad, bad)
        assertFalse(wind.sweeps.active)
        wind.step(0.05f, 1f)
        assertTrue(wind.signedStrength > 0f)
        dual.step(Float.MAX_VALUE)
        assertTrue(dual.rightChannel.phase.isFinite())
        assertEquals(0f, Wind.peakStrength(dual), 0f)
    }

    @Test fun fastFlickAndSlowDragGiveIdenticalFramesAfterLock() {
        val slow = LavenderWind()
        val fast = LavenderWind()
        slow.beginStroke(0.24f, 0.84f)
        fast.beginStroke(0.24f, 0.84f)
        val dt = 1f / 60
        repeat(8) {
            slow.dragStroke(0.24f + it * 0.002f, 0.84f, 2f, 0f, 1f)
            slow.step(dt, it * dt)
            fast.step(dt, it * dt)
            assertFalse(slow.emitters.active)
        }
        fast.dragStroke(0.93f, 0.84f, 120f, 0f, 1f)
        fast.endStroke()
        repeat(130) { i ->
            if (i < 4) slow.dragStroke(0.26f + i * 0.002f, 0.84f, 2f, 0f, 1f)
            if (i == 4) slow.dragStroke(0f, 0f, -1000f, 700f, 1f)
            if (i == 5) slow.endStroke()
            slow.step(dt, (8 + i) * dt)
            fast.step(dt, (8 + i) * dt)
            assertEquals(fast.signedStrength, slow.signedStrength, 0f)
            assertEquals(fast.peakStrength, slow.peakStrength, 0f)
            assertEquals(fast.rightPhase, slow.rightPhase, 0f)
            assertEquals(fast.leftPhase, slow.leftPhase, 0f)
            assertEquals(fast.angle, slow.angle, 0f)
            assertEquals(0f, slow.strength, 0f)
            assertEquals(fast.driftX, slow.driftX, 0f)
            assertEquals(fast.driftY, slow.driftY, 0f)
            assertArrayEquals(fast.sweeps.pos, slow.sweeps.pos, 0f)
            assertArrayEquals(fast.sweeps.dir, slow.sweeps.dir, 0f)
            assertArrayEquals(fast.emitters.pos, slow.emitters.pos, 0f)
            assertArrayEquals(fast.emitters.dir, slow.emitters.dir, 0f)
            if (i == 20) {
                assertEquals(1f, slow.signedStrength, 0f)
                assertTrue(slow.rightPhase > 0f)
                assertEquals(0f, slow.leftPhase, 0f)
            }
        }
        assertFalse(slow.sweeps.active)
        assertFalse(slow.emitters.active)
        assertEquals(0f, slow.peakStrength, 0f)
    }

    @Test fun oppositeChannelCrossfadeIsContinuousAt60Hz() {
        val dual = DualWindState()
        dual.trigger(WindDirection.RIGHT)
        dual.step(0.28f)
        val phase = dual.rightChannel.phase
        var signed = Wind.signedStrength(dual)
        assertEquals(1f, signed, 0f)
        dual.trigger(WindDirection.LEFT)
        assertEquals(signed, Wind.signedStrength(dual), 0f)
        assertEquals(phase, dual.rightChannel.phase, 0f)
        assertTrue(dual.rightChannel.fadingOut)
        var maxLean = 0f
        var maxRoll = 0f
        for (i in 1..120) {
            dual.step(1f / 60)
            val next = Wind.signedStrength(dual)
            maxLean = max(maxLean, abs(next - signed))
            // Include reversals at different points in the envelope's ambient roll.
            repeat(120) { offset ->
                val a = Wind.envelopeGaleSympathy(signed, (i + offset - 1) / 60f)
                val b = Wind.envelopeGaleSympathy(next, (i + offset) / 60f)
                maxRoll = max(maxRoll, abs(b.rollDeg - a.rollDeg))
            }
            signed = next
            if (i == 20) assertEquals(-1f, signed, 0f)
        }
        println("60 Hz peak deltas: signedStrength=$maxLean rollDeg=$maxRoll")
        assertTrue(maxLean <= 0.12f)
        assertTrue(maxRoll <= 0.6f)
        assertEquals(0f, Wind.peakStrength(dual), 0f)
        assertFalse(dual.rightChannel.active)
        assertFalse(dual.leftChannel.active)
    }

    @Test fun retriggerKeepsStrengthAndPhaseEvenDuringFade() {
        val dual = DualWindState()
        val right = dual.rightChannel
        dual.trigger(WindDirection.RIGHT)
        dual.step(1.2f)
        repeat(2) {
            val start = right.strength
            val phase = right.phase
            assertTrue(start > 0f && start < 1f)
            dual.trigger(WindDirection.RIGHT)
            assertEquals(start, right.attackFrom, 0f)
            assertEquals(start, right.strength, 0f)
            assertEquals(phase, right.phase, 0f)
            dual.step(0.05f)
            assertTrue(right.strength >= start)
            assertTrue(right.phase > phase)
            dual.trigger(WindDirection.LEFT)
            dual.step(0.1f)
        }
        dual.reset()
        dual.trigger(WindDirection.LEFT)
        dual.trigger(WindDirection.RIGHT)
        dual.step(0.28f)
        assertEquals(1f, Wind.signedStrength(dual), 0f)
        assertEquals(0f, dual.leftChannel.phase, 0f)
    }

    @Test fun gustHasFixedDurationAndPhaseRateAtDifferentRefreshRates() {
        for (hz in listOf(30, 60, 120, 144)) {
            val dual = DualWindState()
            dual.trigger(WindDirection.LEFT)
            val channel = dual.leftChannel
            repeat(hz * 2) { i ->
                val before = channel.phase
                dual.step(1f / hz)
                assertTrue(channel.strength in 0f..1f)
                assertEquals(before + 4.8f * channel.strength / hz, channel.phase, 1e-6f)
                if (i + 1 == hz / 2) assertEquals(-1f, Wind.signedStrength(dual), 0f)
                if (i + 1 == hz * 3 / 2) assertTrue(channel.strength > 0f)
            }
            assertEquals(0f, channel.strength, 0f)
            assertFalse(channel.active)
            assertEquals(0f, dual.rightChannel.phase, 0f)
        }
    }

    @Test fun pulseTravelsForwardAndExpiresWithoutReappearing() {
        val p = Wind.SweepPulse(0.4f, 0.7f, 0.6f, -0.8f, 0f, 0.9f)
        val half = Wind.stepSweepPulse(p, 0.675f, 1.35f)
        assertEquals(0.5f, half.age, 1e-6f)
        assertEquals(0.45f, half.strength, 1e-6f)
        val (x, y) = Wind.sweepTravelPos(half, 0.32f)
        assertEquals(0.496f, x, 1e-6f)
        assertEquals(0.572f, y, 1e-6f)
        val end = Wind.stepSweepPulse(half, 0.675f, 1.35f)
        assertEquals(1f, end.age, 0f)
        assertEquals(0f, end.strength, 0f)
        assertEquals(end, Wind.stepSweepPulse(end, 9f, 1.35f))
        for (bad in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(p, Wind.stepSweepPulse(p, bad, 1.35f))
            assertEquals(0f, Wind.stepSweepPulse(p, 0.1f, bad).strength, 0f)
            assertEquals(p.x to p.y, Wind.sweepTravelPos(p, bad))
        }
    }

    @Test fun envelopeSympathyIsBoundedAndCalmAtRest() {
        for (t in -100..100) {
            for (dx in listOf(-2f, -1f, 0f, 1f, 2f, Float.NaN)) {
                val s = Wind.envelopeGaleSympathy(dx, t * 0.05f)
                assertTrue(abs(s.rollDeg) <= 4.5f && abs(s.liftDp) <= 5f)
                if (dx.isFinite()) assertTrue(s.rollDeg * dx >= 0f)
            }
        }
        assertEquals(Wind.EnvelopeSympathy(0f, 0f), Wind.envelopeGaleSympathy(0f, 1f))
        assertTrue(Wind.envelopeGaleSympathy(-1f, Float.NaN).liftDp.isFinite())
    }

    @Test fun fourBeatsKeepTheirTempoEvenAcrossLongFrames() {
        val wind = LavenderWind()
        wind.beginStroke(0.79f, 0.82f)
        wind.dragStroke(0.01f, 0.2f, -60f, 5f, 2f)
        wind.endStroke()
        wind.step(0.10f, 0.10f)
        assertEquals(0.79f, wind.emitters.pos[0], 0f)
        assertEquals(0f, wind.emitters.pos[7], 0f)
        wind.step(0.01f, 0.11f)
        assertEquals(1f, wind.emitters.pos[7], 1e-6f)
        wind.step(0.25f, 0.36f)
        assertEquals(6 * 4, wind.sweeps.pos.size)
        assertEquals(8 * 2, wind.emitters.dir.size)
        for (ring in listOf(wind.sweeps, wind.emitters)) {
            val lifetime = if (ring === wind.sweeps) 1.35f else 1.65f
            repeat(4) { i ->
                val age = (0.36f - 0.11f * i) / lifetime
                assertEquals(0.79f - i * 0.19f, ring.pos[4 * i], 1e-6f)
                assertTrue(ring.pos[4 * i + 1] in 0.65f..0.95f)
                assertEquals(age, ring.pos[4 * i + 2], 1e-6f)
                assertEquals(1f - age, ring.pos[4 * i + 3], 1e-6f)
                assertEquals(-1f, ring.dir[2 * i], 0f)
                assertEquals(-0.14f, ring.dir[2 * i + 1], 0f)
            }
            assertEquals(0f, ring.pos[19], 0f)
        }
    }

    @Test fun newCurtainReplacesOnlyPendingBeatsAndSettleCancelsEverything() {
        val wind = LavenderWind()
        val clock = GalaxyFlowClock().apply { lavenderWind = wind }
        wind.beginStroke(0.3f, 0.85f)
        wind.dragStroke(0.8f, 0.9f, 90f, -3f, 1f)
        repeat(3) { clock.advance(0.05f) }
        val drift = wind.driftX
        val lean = wind.signedStrength
        wind.endStroke()
        wind.beginStroke(0.7f, 0.75f)
        wind.dragStroke(0.1f, 0.6f, -300f, 5f, 1f)
        assertEquals(drift, wind.driftX, 0f)
        assertEquals(lean, wind.signedStrength, 0f)
        repeat(8) { clock.advance(0.05f) }
        assertEquals(-1f, wind.signedStrength, 0f)
        assertTrue(wind.sympathy(0f).liftDp > 0f)
        for (ring in listOf(wind.sweeps, wind.emitters)) {
            repeat(6) { i ->
                assertEquals(if (i < 2) 1f else -1f, ring.dir[2 * i], 0f)
                assertTrue(ring.pos[4 * i + 3] > 0f)
            }
        }
        wind.beginStroke(0.2f, 0.8f)
        wind.dragStroke(0.6f, 0.9f, 90f, 0f, 1f)
        wind.settle()
        repeat(10) { clock.advance(0.05f) }
        assertEquals(0f, wind.peakStrength, 0f)
        assertEquals(0f, wind.rightPhase, 0f)
        assertEquals(0f, wind.leftPhase, 0f)
        assertEquals(0f, wind.strength, 0f)
        for (ring in listOf(wind.sweeps, wind.emitters)) {
            assertFalse(ring.active)
            repeat(ring.slots) { assertEquals(0f, ring.pos[it * 4 + 3], 0f) }
        }
        wind.beginStroke(0.3f, 0.8f)
        wind.dragStroke(0.4f, 0.8f, 18f, 0f, 1f)
        clock.advance(0.016f)
        assertTrue(wind.signedStrength > 0f)
    }

    @Test fun repeatedSwipesFadeOccupiedSlotsBeforeReusingThem() {
        val wind = LavenderWind()
        val rings = listOf(wind.sweeps, wind.emitters)
        val slotsUsed = IntArray(2)
        var wrapped = false
        repeat(5) { gesture ->
            val sign = if (gesture % 2 == 0) 1f else -1f
            wind.beginStroke(0.32f + 0.05f * gesture, 0.8f)
            wind.dragStroke(0.5f, 0.8f, sign * 100f, 0f, 1f)
            wind.endStroke()
            repeat(55) { frame ->
                val old = rings.map { it.pos.copyOf() }
                wind.step(0.01f, (55 * gesture + frame) * 0.01f)
                rings.forEachIndexed { index, ring ->
                    repeat(ring.slots) { slot ->
                        val base = slot * 4
                        if (ring.pos[base + 2] < old[index][base + 2]) {
                            val previousPower = old[index][base + 3]
                            if (previousPower > 0f) wrapped = true
                            assertTrue(previousPower < 0.025f)
                            assertEquals(sign, ring.dir[slot * 2], 0f)
                            slotsUsed[index]++
                        }
                    }
                }
            }
        }
        assertTrue(wrapped)
        assertArrayEquals(intArrayOf(20, 20), slotsUsed)
    }

    @Test fun phaseWrapAndRapidRetriggersStayContinuous() {
        val dual = DualWindState()
        val dt = 1f / 60
        var wraps = 0
        repeat(2400) { i ->
            val before = Wind.signedStrength(dual)
            val phase = dual.rightChannel.phase
            if (i % 17 == 0) dual.trigger(if (i % 51 == 0) WindDirection.LEFT else WindDirection.RIGHT)
            assertEquals(before, Wind.signedStrength(dual), 0f)
            dual.step(dt)
            assertTrue(abs(Wind.signedStrength(dual) - before) <= 0.12f)
            val after = dual.rightChannel.phase
            if (after < phase) wraps++
            assertTrue(after >= 0f && after < Wind.PERIOD)
            val delta = if (after < phase) after + Wind.PERIOD - phase else after - phase
            assertEquals(4.8f * dual.rightChannel.strength * dt, delta, 5e-6f)
        }
        assertTrue(wraps > 0)
    }

    @Test fun publishedPulsesAreIndependentOfTheNextUiFrame() {
        val ui = LavenderWindFrame()
        val copy = LavenderWindFrame()
        ui.rightStrength = 0.3f
        ui.rightPhase = 0.2f
        ui.leftStrength = 0.7f
        ui.leftPhase = 0.6f
        ui.driftX = -0.02f
        ui.driftY = -0.01f
        ui.emitters.emit(Wind.SweepPulse(0.4f, 0.6f, -1f, 0f, 0f, 1f))
        copy.copyFrom(ui)
        ui.emitters.step(1.65f)
        assertEquals(0.3f, copy.rightStrength, 0f)
        assertEquals(0.2f, copy.rightPhase, 0f)
        assertEquals(0.7f, copy.leftStrength, 0f)
        assertEquals(0.6f, copy.leftPhase, 0f)
        assertEquals(-0.02f, copy.driftX, 0f)
        assertEquals(-0.01f, copy.driftY, 0f)
        assertTrue(copy.emitters.active)
        assertEquals(1f, copy.emitters.pos[3], 0f)
        assertEquals(-1f, copy.emitters.dir[0], 0f)
        copy.copyFrom(ui)
        assertFalse(copy.emitters.active)
        assertEquals(0f, copy.emitters.pos[3], 0f)
    }

    @Test fun impulsesAreDensityIndependentAndBounded() {
        assertEquals(0.5f, Wind.injectWindGust(0f, -240f, 3f), 1e-6f)
        assertEquals(0.5f, Wind.injectWindGust(0f, 80f), 1e-6f)
        assertEquals(1f, Wind.injectWindGust(0.99f, 5000f), 0f)
        assertEquals(0f, Wind.injectWindGust(-1f, 0f), 0f)
    }

    @Test fun analyticalDecayIsStableAcrossRefreshRates() {
        fun afterOneSecond(hz: Int): Wind.Wind {
            var step = Wind.Wind(0f, 1f)
            repeat(hz) { step = Wind.stepWind(step.phase, step.gust, 1f / hz) }
            return step
        }
        val expected = afterOneSecond(1)
        assertEquals(exp(-2.35f), expected.gust, 1e-6f)
        for (hz in listOf(30, 60, 90, 120, 144)) {
            val step = afterOneSecond(hz)
            assertEquals(expected.gust, step.gust, 1e-5f)
            assertEquals(expected.phase, step.phase, 1e-5f)
        }
    }

    @Test fun badTimeOrGustNeverPoisonsSubsequentFrames() {
        for (bad in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
            assertEquals(Wind.Wind(2f, 0.75f), Wind.stepWind(2f, 0.75f, bad))
            assertEquals(0.5f, Wind.injectWindGust(0.5f, bad), 0f)
            assertEquals(0.5f, Wind.injectWindGust(0.5f, 20f, bad), 0f)
            val clean = Wind.stepWind(bad, bad, 0.016f)
            assertTrue(clean.phase.isFinite())
            assertEquals(0f, clean.gust, 0f)
        }
        assertEquals(Wind.Wind(2f, 0.75f), Wind.stepWind(2f, 0.75f, -10f))
        assertEquals(0.5f, Wind.injectWindGust(0.5f, 10f, 0f), 0f)
        assertTrue(Wind.stepWind(Float.MAX_VALUE, 1f, Float.MAX_VALUE).phase.isFinite())
    }

    @Test fun rootsAreFixedAndTipsFlexMostInAGust() {
        for (gust in listOf(0f, 0.3f, 1f)) {
            var last = 0f
            for (i in 0..100) {
                val h = i / 100f
                val magnitude = Wind.swayAmplitude(h, gust)
                assertTrue(magnitude >= last)
                assertEquals(0f, Wind.stalkSway(h, 0f, i.toFloat(), gust), 0f)
                assertTrue(abs(Wind.stalkSway(0.5f, h, 0.8f, gust)) <= magnitude + 1e-6f)
                last = magnitude
            }
        }
        assertTrue(Wind.swayAmplitude(1f, 1f) > Wind.swayAmplitude(1f, 0f))
    }

    @Test fun waveTravelsDiagonallyAndWrapsWithoutSnapping() {
        val center = Wind.wavePhase(0.5f, 0.5f, 1f)
        assertTrue(Wind.wavePhase(0.51f, 0.5f, 1f) > center)
        assertTrue(Wind.wavePhase(0.5f, 0.51f, 1f) > center)
        assertTrue(Wind.wavePhase(0.5f, 0.5f, 1.1f) < center)
        assertEquals(Wind.stalkSway(0.3f, 1f, Wind.PERIOD, 1f),
            Wind.stalkSway(0.3f, 1f, 0f, 1f), 1e-5f)
    }

    @Test fun swirlFadesAndEveryMetricIsEquallySpaced() {
        repeat(5) {
            val hidden = Wind.petalSwirl(it, 5, 0f, 0f, 0f)
            val shown = Wind.petalSwirl(it, 5, 0f, 1f, 0f)
            assertEquals(0f, hidden.alpha, 0f)
            assertTrue(shown.alpha in 0.3f..1f)
            assertEquals(it * 2f * PI.toFloat() / 5f, shown.angle, 1e-5f)
        }
    }

    @Test fun scrollFeedsTheActiveWindOnly() {
        val clock = GalaxyFlowClock()
        val wind = LavenderWind()
        clock.lavenderWind = wind
        clock.impulse(160f, 1f)
        clock.advance(0.016f)
        assertTrue(wind.strength in 0.1f..0.3f)
        val initial = wind.strength
        clock.advance(0.016f)
        assertTrue(wind.strength > initial)
        val frozen = wind.angle
        clock.lavenderWind = null
        clock.advance(0.02f)
        assertEquals(frozen, wind.angle, 0f)
    }

    @Test fun wakeBurstEmitsAtTheInterruptedLetterAndSettlesImmediatelyOnPause() {
        val geometry = lavenderLayout(800f, 360f, 1f, 24f, 90f).geometry
        val pose = EnvelopeChoreography(EnvelopePhase.RETURNING_FROM_BOTTOM).pose(0.33f, geometry, 0f)
        val wind = LavenderWind()
        wind.wake(pose, geometry)
        assertEquals(pose.centerXPx / 800f, wind.originX, 1e-6f)
        assertEquals(pose.centerYPx / 360f, wind.originY, 1e-6f)
        assertEquals(0f, wind.burst, 0f)
        wind.step(0.05f, 0.05f)
        assertTrue(wind.burst in 0.01f..0.1f)
        wind.settle()
        assertEquals(1f, wind.burst, 0f)
        assertEquals(0f, wind.strength, 0f)
    }

    @Test fun stemsKeepTheirAspectAndSeparateAtWideScreenSizes() {
        for ((w, h) in listOf(1080f to 2340f, 2340f to 1080f, 1024f to 768f)) {
            val span = lavenderStalkSpan(w, h)
            assertEquals(1024f / 426f, (w / span) / (h * STALK_HEIGHT), 1e-5f)
        }
    }

    @Test fun foregroundStaysBelowTheLockedHorizonEvenWithWideCropsAndTilt() {
        for (aspect in listOf(0.45f, 1f, 1.78f, 2.19f, 2.28f, 2.42f, 3f)) {
            val w = aspect * 1000f
            val coverY = 1000f / (1536f * lavenderCoverScale(w, 1000f))
            val height = lavenderStalkHeight(coverY)
            assertTrue(height in 0f..STALK_HEIGHT)
            if (aspect <= 1.78f) assertEquals(STALK_HEIGHT, height, 0f)
            if (height == 0f) continue
            val top = 0.5f + coverY * ((0.5f - height) * 0.997f - 0.014f) -
                maxOf(0f, 0.14f - 0.40f * coverY)
            assertTrue(top >= 0.578f - 1e-6f)
            val span = lavenderStalkSpan(w, 1000f, height)
            assertEquals(1024f / 426f, (w / span) / (1000f * height), 1e-5f)
        }
    }

    @Test fun overscanCoversPhonesTabletsAndLandscapeWithoutAspectDistortion() {
        for ((w, h) in listOf(1080f to 2400f, 2048f to 1536f, 1536f to 2048f, 2400f to 1080f)) {
            val scale = lavenderCoverScale(w, h)
            assertTrue(scale * 1024f >= 1.059f * w)
            assertTrue(scale * 1536f >= 1.059f * h)
            assertEquals(1.06f, minOf(scale * 1024f / w, scale * 1536f / h), 1e-5f)
        }
    }
}
