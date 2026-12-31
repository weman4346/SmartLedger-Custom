package com.smartledger.ui.home

import org.junit.Assert.*
import org.junit.Test

class GalaxyPlaybackGateTest {
    @Test fun onlyForegroundHomeCanRender() {
        for (active in listOf(false, true)) {
            for (resumed in listOf(false, true)) {
                val gate = GalaxyPlaybackGate(tabActive = active, lifecycleResumed = resumed)
                assertEquals(active && resumed, gate.shouldRender)
                assertEquals(active, gate.textureVisible)
            }
        }
    }

    @Test fun backgroundingFreezesTheVisibleTextureUntilResume() {
        val gate = GalaxyPlaybackGate(tabActive = true)
        assertFalse(gate.shouldRender)
        gate.lifecycleResumed = true
        assertTrue(gate.shouldRender)
        gate.lifecycleResumed = false
        assertFalse(gate.shouldRender)
        assertTrue(gate.textureVisible)
        gate.lifecycleResumed = true
        assertTrue(gate.shouldRender)
    }

    @Test fun lifecycleEventsCannotWakeACoveredGalaxy() {
        val gate = GalaxyPlaybackGate(tabActive = false)
        repeat(10) {
            gate.lifecycleResumed = !gate.lifecycleResumed
            assertFalse(gate.shouldRender)
            assertFalse(gate.textureVisible)
        }
    }
}
