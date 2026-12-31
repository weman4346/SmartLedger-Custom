package com.smartledger.ui.home

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class GalaxyLifecycleTest {
    @Test fun pauseRemovesTheFrameWaiterAndResumeIgnoresTheTimeAway() {
        val frames = BroadcastFrameClock()
        val clock = GalaxyFlowClock()
        runBlocking(frames) {
            val first = launch { clock.runFrames() }
            yield()
            frames.sendFrame(0)
            yield()
            frames.sendFrame(8_000_000)
            yield()
            assertEquals(0.008f, clock.ambientTimeSec, 0.00001f)
            assertTrue(frames.hasAwaiters)
            first.cancelAndJoin()
            assertFalse(frames.hasAwaiters)
            val frozen = clock.galaxyPhase
            frames.sendFrame(5_000_000_000)
            val resumed = launch { clock.runFrames() }
            yield()
            frames.sendFrame(10_000_000_000)
            yield()
            assertEquals(frozen, clock.galaxyPhase, 0.0)
            frames.sendFrame(10_008_000_000)
            yield()
            assertEquals(0.016f, clock.ambientTimeSec, 0.00001f)
            resumed.cancelAndJoin()
            assertFalse(frames.hasAwaiters)
        }
    }

    @Test fun concurrentEglOwnersReuseOneUnmodifiedField() {
        val pool = Executors.newFixedThreadPool(6)
        try {
            val start = CountDownLatch(1)
            val owners = List(12) {
                pool.submit<GalaxyParticleField.Field> {
                    start.await()
                    GalaxyParticleField.cached()
                }
            }
            start.countDown()
            val field = owners.first().get()
            owners.forEach { assertSame(field, it.get()) }
            val fresh = GalaxyParticleField.generate()
            assertNotSame(fresh.stars, field.stars)
            assertNotSame(fresh.dust, field.dust)
            assertTrue(fresh.stars.contentEquals(field.stars))
            assertTrue(fresh.dust.contentEquals(field.dust))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun textureWaitsForBothOwnersInEitherOrder() {
        for (viewFirst in listOf(true, false)) {
            var releases = 0
            val handoff = TextureHandoff { releases++ }
            repeat(2) { if (viewFirst) handoff.viewDetached() else handoff.eglDetached() }
            assertEquals(0, releases)
            repeat(2) { if (viewFirst) handoff.eglDetached() else handoff.viewDetached() }
            assertEquals(1, releases)
        }
    }

    @Test fun simultaneousTeardownReleasesExactlyOnce() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(100) {
                val releases = AtomicInteger()
                val handoff = TextureHandoff { releases.incrementAndGet() }
                val go = CountDownLatch(1)
                val view = pool.submit { go.await(); handoff.viewDetached() }
                val egl = pool.submit { go.await(); handoff.eglDetached() }
                go.countDown()
                view.get()
                egl.get()
                assertEquals(1, releases.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
