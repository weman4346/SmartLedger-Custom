package com.smartledger

import com.smartledger.ui.home.*
import com.smartledger.ui.home.EnvelopePhase.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class EnvelopeChoreographyTest {
    private val phone = EnvelopeGeometry(1080f, 2400f, 540f, 504f, 162f, 3f)
    private val resting = EnvelopeChoreography.settled(false)
    private val awake = EnvelopeChoreography.settled(true)
    private val flight = resting.transition(true, true, 1f, phone, 0f)
    private val returning = awake.transition(false, true, 1f, phone, 0f)

    @Test fun lifecycleMeetsAtBothSettledPoses() {
        assertEquals(RESTING, resting.phase)
        assertEquals(FLYING_UP, flight.phase)
        assertEquals(540, flight.durationMs)
        assertEquals(awake.pose(0f, phone, 0f), flight.pose(1f, phone, 0f))
        assertEquals(AWAKE, awake.phase)
        assertEquals(RETURNING_FROM_BOTTOM, returning.phase)
        assertEquals(800, returning.durationMs)
        assertEquals(resting.pose(0f, phone, 2f), returning.pose(1f, phone, 2f))
        assertEquals(0, resting.durationMs)
    }

    @Test fun restingBreezeIsBoundedAndLaunchUsesTheLiveBobbingPose() {
        for (i in 0..100) {
            val time = 0.07f * i
            val pose = resting.pose(0f, phone, time)
            assertTrue(abs(pose.centerYPx - phone.restCenterYPx) <= 4.51f * phone.density)
            assertTrue(abs(pose.rotationZDeg) <= 2.5f)
            assertTrue(pose.shadowAlpha in 0.1f..0.24f)
            assertEquals(pose, resting.transition(true, true, 1f, phone, time).pose(0f, phone, time))
        }
    }

    @Test fun phonePocketKeepsTheLetterAboveTheSpireAndBelowTheControls() {
        val layout = lavenderLayout(1179f, 2556f, 3f, 132f, 312f)
        val g = layout.geometry
        assertEquals(0.21f, g.restCenterYPx / g.screenHeightPx, 0.005f)
        assertEquals(0.20f, g.envelopeHeightPx / 0.75f / g.screenWidthPx, 0.001f)
        assertTrue(g.restCenterYPx - g.envelopeHeightPx / 2 > 132f + 58f * 3)
        assertTrue(g.restCenterYPx + g.envelopeHeightPx / 2 < 0.34f * g.screenHeightPx)
    }

    @Test fun shortPhonesLandscapeInsetsAndTabletsKeepAUsableStreamAndAnUnclippedPerch() {
        for ((w, h) in listOf(320f to 480f, 360f to 640f, 640f to 320f, 800f to 360f,
            768f to 1024f, 1280f to 800f)) {
            val left = if (w > h) 36f else 0f
            val layout = lavenderLayout(w, h, 1f, 24f, 104f, left, 0f)
            val g = layout.geometry
            assertTrue(h - 104f - layout.streamTop >= 150f)
            assertTrue(g.restCenterXPx - g.envelopeHeightPx > left)
            assertTrue(g.restCenterXPx + g.envelopeHeightPx < left + layout.stageWidth)
            assertTrue(g.restCenterYPx - 0.6f * g.envelopeHeightPx - 4.5f > 82f)
            assertTrue(g.restCenterYPx + 0.6f * g.envelopeHeightPx + 4.5f < layout.stageHeight)
            assertTrue(layout.radiusY > 0f)
        }
    }

    @Test fun landscapeEntryCrossesBillsAndTheWipeFinishesEvenAfterBankingLeft() {
        val layout = lavenderLayout(800f, 360f, 1f, 24f, 96f, 30f, 8f)
        val g = layout.geometry
        val top = layout.streamTop
        val height = g.screenHeightPx - top
        assertTrue(returning.pose(0.3f, g, 0f).centerXPx > layout.streamLeft)
        assertTrue(returning.pose(1f, g, 0f).centerXPx < layout.streamLeft)
        var edge = Float.POSITIVE_INFINITY
        for (i in 0..100) {
            val t = i / 100f
            val boundary = returning.wipe(t, g, 0f, top, height)
            assertTrue(boundary <= edge)
            val interrupted = returning.transition(true, true, t, g, 0f)
            assertEquals(boundary, interrupted.wipe(0f, g, 0f, top, height), 0.001f)
            assertEquals(returning.pose(t, g, 0f), interrupted.pose(0f, g, 0f))
            edge = boundary
        }
        assertEquals(0f, billWipeAlpha(0f, edge, 88f), 0f)
    }

    @Test fun exitAndEntryAreFullyOffScreen() {
        val end = flight.pose(1f, phone, 0f)
        assertTrue(end.centerYPx < -phone.envelopeHeightPx)
        assertEquals(0f, end.alpha, 0f)
        val start = returning.pose(0f, phone, 0f)
        assertEquals(phone.screenHeightPx + 0.65f * phone.envelopeHeightPx, start.centerYPx, 0.01f)
        assertTrue(start.centerYPx - phone.envelopeHeightPx * 0.5f > phone.screenHeightPx)
        val rest = returning.pose(1f, phone, 0f)
        assertEquals(phone.restCenterXPx, rest.centerXPx, 0.001f)
        assertEquals(phone.restCenterYPx, rest.centerYPx, 0.001f)
    }

    @Test fun interruptionsRebasePositionTiltBalanceVeilAndMaskOnTheSameFrame() {
        for (i in 0..100) {
            val t = i * 0.01f
            val next = returning.transition(true, true, t, phone, 1.37f)
            assertEquals(FLYING_UP, next.phase)
            assertEquals(returning.pose(t, phone, 1.37f), next.pose(0f, phone, 1.37f))
            assertEquals(returning.balance(t), next.balance(0f), 1e-6f)
            assertEquals(returning.veil(t), next.veil(0f), 1e-6f)
            assertEquals(returning.wipe(t, phone, 1.37f, 1128f, 1272f),
                next.wipe(0f, phone, 1.37f, 1128f, 1272f), 1e-4f)
            assertEquals(1f, next.balance(1f), 1e-6f)
            assertTrue(next.wipe(1f, phone, 1.37f, 1128f, 1272f) > 1272f)
        }
    }

    @Test fun extraTapsNeverRestartTheAscent() {
        assertSame(flight, flight.transition(true, true, 0.4f, phone, 0.5f))
        assertSame(awake, awake.transition(true, true, 1f, phone, 1f))
    }

    @Test fun leavingHomeSnapsEveryPartialPhaseWithoutAnotherAnimation() {
        for (moving in listOf(flight, returning)) {
            for (visible in listOf(true, false)) {
                val stopped = moving.transition(visible, false, 0.5f, phone, 0f)
                assertEquals(if (visible) awake else resting, stopped)
                assertEquals(0, stopped.durationMs)
                assertTrue(stopped.wipe(0f, phone, 0f, 100f, 1000f).isNaN())
            }
        }
    }

    @Test fun boundaryTracksTheLeadingEdgeUsingStreamCoordinates() {
        assertEquals(230f, billWipeLineY(800f, 1200f, 1100f, 200f, true), 0.001f)
        assertTrue(billWipeLineY(800f, 1200f, 1100f, 200f, false).isNaN())
        assertTrue(billWipeLineY(800f, 0f, 1100f, 200f, true).isNaN())
        assertTrue(returning.wipe(0f, phone, 0f, 1128f, 1272f) > 1272f)
        assertTrue(returning.wipe(1f, phone, 0f, 1128f, 1272f) < -132f)
    }

    @Test fun wipeIsOpaqueAboveAndClearBelowWithASmoothFeather() {
        assertEquals(1f, billWipeAlpha(56f, 100f, 88f), 0f)
        assertEquals(0.5f, billWipeAlpha(100f, 100f, 88f), 1e-6f)
        assertEquals(0f, billWipeAlpha(144f, 100f, 88f), 0f)
        assertEquals(1f, billWipeAlpha(100f, Float.NaN, 88f), 0f)
        var last = 1f
        for (y in 0..200) {
            val value = billWipeAlpha(y.toFloat(), 100f, 88f)
            assertTrue(value in 0f..last)
            last = value
        }
    }

    @Test fun buttonAndBillsDisappearFromBottomToTopWithoutFadingTheWholeList() {
        var last = 1f
        var staggered = false
        for (i in 0..200) {
            val t = i / 200f
            val edge = returning.wipe(t, phone, 0f, 1128f, 1272f)
            val button = recordButtonWipeAlpha(830f, edge, 264f)
            val row = billWipeAlpha(200f, edge, 264f)
            assertTrue(button in 0f..last)
            assertTrue(button <= row)
            if (button == 0f && row == 1f) staggered = true
            assertEquals(1f, returning.stream(t), 0f)
            last = button
        }
        assertTrue(staggered)
        assertEquals(0f, last, 0f)
    }

    @Test fun balanceOnlyFadesLateOnTheReturnAndEmergesAfterLiftoff() {
        assertEquals(0f, balanceRevealAlpha(RESTING, 0.5f), 0f)
        assertEquals(0f, balanceRevealAlpha(FLYING_UP, 0.2f), 0f)
        assertEquals(1f, balanceRevealAlpha(AWAKE, 0.5f), 0f)
        assertEquals(1f, balanceRevealAlpha(RETURNING_FROM_BOTTOM, 0.5f), 0f)
        for (i in 1..100) {
            val t = i / 100f
            assertTrue(flight.balance(t) >= flight.balance(t - 0.01f))
            assertTrue(returning.balance(t) <= returning.balance(t - 0.01f))
        }
        assertEquals(0f, returning.balance(1f), 0f)
    }
}
