package com.smartledger.ui.home

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext

class OrbitScrollTest {
    @Test fun hidingHomeCancelsAnInFlightOrbitWithoutAdvancingItsAngle() {
        val frames = BroadcastFrameClock()
        runBlocking(frames) {
            val motion = OrbitMotion(this, mutableFloatStateOf(0f), mutableFloatStateOf(0f))
            motion.drag(35f)
            motion.release(400f)
            yield()
            assertTrue(frames.hasAwaiters)
            motion.stop()
            yield()
            assertFalse(frames.hasAwaiters)
            frames.sendFrame(16_000_000L)
            assertEquals(35f, motion.degrees, 0f)
            motion.drag(5f)
            motion.stop()
            assertFalse(motion.dragging)
            assertEquals(40f, motion.degrees, 0f)
        }
    }

    @Test fun followsConsumedDragAndFlingWithoutTakingAnyScrollFromTheList() {
        val scroll = OrbitScroll(mutableDoubleStateOf(0.0), density = 2f)
        val remaining = Offset(0f, -400f)
        val taken = scroll.onPostScroll(Offset(75f, -80f), remaining, NestedScrollSource.UserInput)
        assertEquals(Offset.Zero, taken)
        assertEquals(22f, scroll.degrees.value, 0.0001f)
        scroll.onPostScroll(Offset(0f, -120f), Offset.Zero, NestedScrollSource.SideEffect)
        assertEquals(55f, scroll.degrees.value, 0.0001f)
        scroll.onPostScroll(Offset.Zero, remaining, NestedScrollSource.UserInput)
        assertEquals(55f, scroll.degrees.value, 0.0001f)
        scroll.onPostScroll(Offset(0f, 200f), Offset.Zero, NestedScrollSource.UserInput)
        assertEquals(0f, scroll.degrees.value, 0.0001f)
    }

    @Test fun savedDistanceRestoresTheSameAngleAfterADensityChange() {
        val distance = mutableDoubleStateOf(0.0)
        val scroll = OrbitScroll(distance, density = 2.5f)
        repeat(1000) {
            scroll.onPostScroll(Offset(0f, -0.25f), Offset.Zero, NestedScrollSource.UserInput)
        }
        val restored = OrbitScroll(distance, density = 3.5f)
        assertEquals(350f, restored.pixels, 0.0001f)
        assertEquals(55f, restored.degrees.value, 0.0001f)
        assertEquals(scroll.degrees.value, restored.degrees.value, 0.0001f)
    }

    @Test fun verticalTravelAndHorizontalDragComposeWithoutResettingEachOther() {
        val scroll = OrbitScroll(mutableDoubleStateOf(0.0), density = 3f)
        val motion = OrbitMotion(CoroutineScope(EmptyCoroutineContext), mutableFloatStateOf(0f), scroll.degrees)
        motion.drag(17f)
        scroll.onPostScroll(Offset(0f, -300f), Offset.Zero, NestedScrollSource.UserInput)
        assertEquals(72f, motion.degrees, 0.0001f)
        assertEquals(4, motion.focused)
        motion.drag(-72f)
        assertEquals(0f, motion.degrees, 0.0001f)
        assertEquals(0, motion.focused)
        assertEquals(55f, scroll.degrees.value, 0.0001f)
    }
}
