package com.smartledger.ui.home

import android.view.TextureView
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.smartledger.ui.home.CosmicPalette as P
import kotlin.math.*
import kotlin.random.Random

private const val AMBIENT_PERIOD_SEC = 240f

@Stable
internal class GalaxyFlowClock {
    // A fractional orbital velocity has no common wrap period with the disk.
    var galaxyPhase = 0.0
        private set
    var ambientTimeSec by mutableFloatStateOf(0f)
        private set
    private var boost = 0f
    private var elapsed = 0.0
    // An optional listener lets other backdrops share the same paused timebase and scroll impulses.
    var lavenderWind: LavenderWind? = null
    var renderer: GalaxyGlRenderer? = null
        set(value) {
            field = value
            publish()
        }

    fun impulse(deltaPx: Float, density: Float) {
        boost = OrbitMath.injectGalaxyScrollBoost(boost, deltaPx, density)
        lavenderWind?.impulse(deltaPx, density)
    }

    /** Establish a new time origin on every resume so hidden time never advances the sky. */
    suspend fun runFrames() {
        var previous = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                advance((now - previous) * 1e-9f)
                previous = now
            }
        }
    }

    fun advance(dtSec: Float) {
        val dt = if (dtSec.isFinite()) dtSec.coerceIn(0f, 0.05f) else 0f
        val (delta, speed) = OrbitMath.stepGalaxyFlow(0f, boost, dt)
        galaxyPhase += delta
        boost = speed
        elapsed = (elapsed + dt) % AMBIENT_PERIOD_SEC
        ambientTimeSec = elapsed.toFloat()
        lavenderWind?.step(dt, ambientTimeSec)
        publish()
    }

    private fun publish() {
        val gl = renderer ?: return
        gl.galaxyPhase = galaxyPhase.toFloat()
        gl.ambientTimeSec = ambientTimeSec
    }
}

@Composable
internal fun rememberGalaxyFlowClock(active: Boolean = true): GalaxyFlowClock {
    val clock = remember { GalaxyFlowClock() }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, active) {
        if (!active) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            clock.runFrames()
        }
    }
    return clock
}

@Composable
internal fun CosmicStarfield(
    clock: GalaxyFlowClock,
    sunCenter: () -> Offset,
    sunRadiusPx: () -> Float,
    coreBoost: () -> Float = { 0f },
    isActive: Boolean = true,
    modifier: Modifier = Modifier
) {
    var failed by remember { mutableStateOf(false) }
    val full = modifier.fillMaxSize().background(P.SpaceAbyss)
    if (LocalInspectionMode.current || failed) {
        CanvasSky(clock, sunCenter, sunRadiusPx, coreBoost, full)
        return
    }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val renderer = remember { GalaxyGlRenderer { failed = true } }
    val gate = remember(isActive) { GalaxyPlaybackGate(tabActive = isActive) }
    val gyro = remember(context, renderer) {
        GalaxyGyroController(context) { yaw, pitch ->
            renderer.gyroYawRad = yaw
            renderer.gyroPitchRad = pitch
        }
    }
    // Readiness belongs to the SurfaceTexture, not to a particular visit to Home.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(renderer, coreBoost, isActive) {
        if (!isActive) return@LaunchedEffect
        snapshotFlow { coreBoost() }.collect { renderer.coreBoost = it }
    }
    DisposableEffect(renderer, clock, lifecycle, gyro, gate) {
        fun syncPlayback(resumed: Boolean) {
            gate.lifecycleResumed = resumed
            renderer.setResumed(gate.shouldRender)
            if (gate.shouldRender) gyro.resume() else gyro.pause()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> syncPlayback(true)
                Lifecycle.Event.ON_PAUSE -> syncPlayback(false)
                else -> Unit
            }
        }
        clock.renderer = renderer
        // addObserver catches up to RESUMED synchronously on a warm return.
        if (gate.tabActive) lifecycle.addObserver(observer)
        onDispose {
            if (gate.tabActive) {
                lifecycle.removeObserver(observer)
                syncPlayback(false)
            }
            clock.renderer = null
        }
    }
    AndroidView(
        factory = { ctx ->
            object : TextureView(ctx) {
                override fun onAttachedToWindow() {
                    super.onAttachedToWindow()
                    if (!isHardwareAccelerated) post { failed = true }
                }
            }.apply {
                isOpaque = true
                renderer.onFrameReady = { ready = it }
                surfaceTextureListener = renderer
            }
        },
        modifier = full.drawWithContent {
            drawContent()
            if (!ready) drawRect(P.SpaceAbyss)
        },
        onRelease = { renderer.release() },
        update = { texture ->
            texture.visibility = if (gate.textureVisible) View.VISIBLE else View.INVISIBLE
            val center = sunCenter()
            renderer.sunCenterX = center.x
            renderer.sunCenterY = center.y
            renderer.sunRadiusPx = sunRadiusPx()
        }
    )
}

/** Lightweight, deterministic software path for previews and devices without ES 3. */
@Composable
private fun CanvasSky(
    clock: GalaxyFlowClock, sunCenter: () -> Offset, sunRadiusPx: () -> Float,
    coreBoost: () -> Float, modifier: Modifier
) {
    val stars = remember {
        val random = Random(20261229)
        Array(1650) { CanvasStar(random, it) }
    }
    Spacer(modifier.graphicsLayer(clip = true).drawWithCache {
        if (size.isEmpty()) return@drawWithCache onDrawBehind {}
        val center = sunCenter()
        val radius = sunRadiusPx().coerceAtLeast(1f)
        val unit = size.height * 0.252f
        val glow = Brush.radialGradient(
            0f to Color(0xFFFFE6A5), 0.20f to Color(0xD9FFA133),
            0.43f to Color(0x62E16D20), 0.72f to Color(0x1C994820), 1f to Color.Transparent,
            center = center, radius = GalaxyRenderConfig.CORE_RADIUS * radius
        )
        onDrawBehind {
            val time = clock.ambientTimeSec
            val phase = clock.galaxyPhase.toFloat()
            drawRect(glow)
            val boost = coreBoost().coerceIn(0f, 1f)
            if (boost > 0f) drawRect(glow, alpha = 0.22f * boost, blendMode = BlendMode.Plus)
            for (star in stars) star.draw(this, center, unit, phase, time)
            drawMeteor((time % 12f - 3.3f) / 1.56f)
        }
    })
}

private class CanvasStar(random: Random, index: Int) {
    private val field = index >= 1100
    private val hero = index % 43 == 0
    private val r = if (index < 300) random.nextFloat() * 0.36f else 0.14f + random.nextFloat() * 2.71f
    private val angle = index % 2 * PI.toFloat() + 2.55f * ln(r + 0.09f) + (random.nextFloat() - 0.5f) * 0.64f
    private val x = random.nextFloat()
    private val y = random.nextFloat()
    private val speed = GalaxyParticleField.keplerSpeed(r)
    private val radius = if (hero) 1.06f else 0.26f + 0.42f * random.nextFloat()
    private val color = when {
        !field && r < 0.45f -> if (index % 3 == 0) P.SunGold else P.SunCore
        index % 4 == 0 -> P.IceCore
        else -> P.TextPrimary
    }

    fun draw(scope: DrawScope, origin: Offset, unit: Float, phase: Float, time: Float) = with(scope) {
        val at = if (field) Offset(size.width * x, size.height * y) else {
            val a = angle + phase * speed
            val dx = r * cos(a)
            val dy = r * sin(a) * 0.44f + (y - 0.5f) * 0.16f
            origin + Offset(0.951f * dx - 0.309f * dy, 0.309f * dx + 0.951f * dy) *
                (unit / (1f - r * sin(a) * 0.19f))
        }
        if (at.x !in 0f..size.width || at.y !in 0f..size.height) return@with
        val twinkle = 0.72f + 0.17f * sin(x * 19f + time * PI.toFloat() * 0.5f)
        val px = radius * density
        if (hero) {
            drawCircle(color, px * 5f, at, twinkle * 0.09f)
            drawCircle(color, px * 2f, at, twinkle * 0.22f)
            val ray = Offset(px * 4f, 0f)
            val axis = Offset(0f, ray.x)
            drawLine(color, at - ray, at + ray, px * 0.52f, alpha = twinkle * 0.6f)
            drawLine(color, at - axis, at + axis, px * 0.52f, alpha = twinkle * 0.6f)
        }
        drawCircle(color, px, at, twinkle)
    }
}

private fun DrawScope.drawMeteor(t: Float) {
    if (t <= 0f || t >= 1f) return
    val light = sin(t * PI.toFloat())
    val path = Offset(-size.width * 0.72f, size.height * 0.26f)
    val head = Offset(size.width * 0.91f, size.height * 0.045f) + path * t
    val step = path * (0.26f * light / 24f)
    // Short tapered segments avoid constructing a new gradient for each moving tail.
    for (i in 0 until 24) {
        val a = 1f - i / 24f
        val start = head - step * i.toFloat()
        drawLine(P.IceCore, start, start - step, 3.dp.toPx() * a, alpha = light * a * 0.14f)
        drawLine(P.SunCore, start, start - step, 0.84.dp.toPx() * a, alpha = light * a * a)
    }
    drawCircle(P.IceCore, 3.dp.toPx(), head, alpha = light * 0.2f)
    drawCircle(Color.White, 1.2.dp.toPx(), head, alpha = light)
}
