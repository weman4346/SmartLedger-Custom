package com.smartledger.ui.home

import android.graphics.BitmapFactory
import android.view.TextureView
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.smartledger.R
import com.smartledger.ui.home.LavenderWindMath.SweepPulse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

internal fun lavenderCoverScale(width: Float, height: Float) =
    maxOf(width / 1024f, height / 1536f) * 1.06f

internal const val STALK_HEIGHT = 0.196f

// Match SKY's inverse projection so even the separate particle pass respects the castle.
internal fun lavenderFieldTop(coverY: Float, tiltY: Float, seconds: Float): Float {
    if (coverY <= 0f) return 1f
    val shift = maxOf(0f, 0.14f - 0.40f * coverY)
    return (0.5f + ((0.078f + shift) / coverY - tiltY) /
        (1f - 0.003f * sin(seconds * 0.31415927f))).coerceIn(0f, 1f)
}

// A wide crop can leave less than 19.6% of the screen below the field horizon.
// Invert SKY's p.y at 0.578, reserving the full gyro tilt and breathing range.
internal fun lavenderStalkHeight(coverY: Float): Float {
    if (coverY <= 0f) return 0f
    val shift = maxOf(0f, 0.14f - 0.40f * coverY)
    return (0.5f - ((0.078f + shift) / coverY + 0.014f) / 0.997f).coerceIn(0f, STALK_HEIGHT)
}

internal fun lavenderStalkSpan(width: Float, height: Float, fraction: Float = STALK_HEIGHT) =
    maxOf(0.876f, width * 426f / ((height * fraction).coerceAtLeast(1f) * 1024f))

/** A ring of SweepPulse values stored in the two layouts consumed by GLSL. */
internal class LavenderPulseRing(val slots: Int, private val lifetime: Float) {
    val pos = FloatArray(slots * 4)
    val dir = FloatArray(slots * 2)
    private var cursor = 0
    var active = false
        private set

    init { clear() }

    fun clear() {
        cursor = 0
        active = false
        pos.fill(0f)
        dir.fill(0f)
        for (i in 0 until slots) pos[i * 4 + 2] = 1f
    }

    fun emit(pulse: SweepPulse) = emit(pulse.x, pulse.y, pulse.dirX, pulse.dirY, pulse.age, pulse.strength)

    fun launch(x: Float, y: Float, sign: Float, elapsed: Float) {
        // A long frame may cross several beats. Preserve the original launch times.
        val age = elapsed / lifetime
        if (age < 1f) emit(x, y, sign, -0.14f, age, 1f - age)
    }

    val nextOccupied get() = pos[cursor * 4 + 3] > 0f

    // A rapid sequence of separate gestures can outlive the GPU slot budget.
    // Fade only the slot due for reuse. Its age, origin and trajectory stay intact.
    fun fadeNext(weight: Float) {
        val i = cursor * 4
        pos[i + 3] = minOf(pos[i + 3], (1f - pos[i + 2]) * weight)
    }

    private fun emit(x: Float, y: Float, dx: Float, dy: Float, age: Float, strength: Float) {
        val i = cursor * 4
        pos[i] = x
        pos[i + 1] = y
        pos[i + 2] = age
        pos[i + 3] = strength
        dir[cursor * 2] = dx
        dir[cursor * 2 + 1] = dy
        cursor = (cursor + 1) % slots
        active = true
    }

    fun step(dt: Float) {
        if (!active) return
        active = false
        for (i in pos.indices step 4) {
            if (pos[i + 3] <= 0f) continue
            LavenderWindMath.advancePulse(pos[i + 2], pos[i + 3], dt, lifetime) { age, strength ->
                pos[i + 2] = age
                pos[i + 3] = strength
                if (strength > 0f) active = true
            }
        }
    }

    fun copyFrom(source: LavenderPulseRing) {
        if (!active && !source.active) return
        source.pos.copyInto(pos)
        source.dir.copyInto(dir)
        active = source.active
    }
}

/** One UI writer, one synchronized mailbox and one render-thread copy. */
internal class LavenderWindFrame {
    var seconds = 0f
    var phase = 0f
    var bend = 0f
    var burst = 1f
    var originX = 0.5f
    var originY = 0.21f
    var rightStrength = 0f
    var rightPhase = 0f
    var leftStrength = 0f
    var leftPhase = 0f
    var driftX = 0f
    var driftY = 0f
    val sweeps = LavenderPulseRing(LavenderWindMath.SWEEP_SLOTS, 1.35f)
    val emitters = LavenderPulseRing(LavenderWindMath.EMIT_SLOTS, 1.65f)

    fun copyFrom(source: LavenderWindFrame) {
        seconds = source.seconds
        phase = source.phase
        bend = source.bend
        burst = source.burst
        originX = source.originX
        originY = source.originY
        rightStrength = source.rightStrength
        rightPhase = source.rightPhase
        leftStrength = source.leftStrength
        leftPhase = source.leftPhase
        driftX = source.driftX
        driftY = source.driftY
        sweeps.copyFrom(source.sweeps)
        emitters.copyFrom(source.emitters)
    }
}

private const val CURTAIN_BEATS = 4
private const val BEAT_SEC = 0.11f

private class GustCurtain {
    private var beat = CURTAIN_BEATS
    private var elapsed = 0f
    private var x = 0f
    private var y = 0f
    private var sign = 1f
    private var spacing = 0f

    fun schedule(direction: WindDirection, startX: Float, startY: Float, frame: LavenderWindFrame) {
        sign = direction.sign
        // Reserve room for four distinct launches even when swiping out of the viewport.
        x = if (sign > 0f) startX.coerceIn(0.08f, 0.80f) else startX.coerceIn(0.20f, 0.92f)
        y = startY.coerceIn(0.74f, 0.94f)
        val room = if (sign > 0f) 0.92f - x else x - 0.08f
        spacing = minOf(0.19f, room / (CURTAIN_BEATS - 1))
        // Only a completely full ring needs a lead-in beat to retire the oldest front.
        elapsed = if (frame.sweeps.nextOccupied || frame.emitters.nextOccupied) -BEAT_SEC else 0f
        beat = 0
    }

    fun clear() {
        beat = CURTAIN_BEATS
    }

    fun step(dt: Float, frame: LavenderWindFrame) {
        if (beat == CURTAIN_BEATS) return
        elapsed += dt
        while (beat < CURTAIN_BEATS && elapsed >= beat * BEAT_SEC) {
            val age = elapsed - beat * BEAT_SEC
            val travel = beat * spacing
            val px = (x + sign * travel).coerceIn(0.08f, 0.92f)
            val py = y - 0.14f * travel
            frame.sweeps.launch(px, py, sign, age)
            frame.emitters.launch(px, py, sign, age)
            beat++
        }
        if (beat < CURTAIN_BEATS) {
            val remaining = ((beat * BEAT_SEC - elapsed) / BEAT_SEC).coerceIn(0f, 1f)
            val weight = remaining * remaining * (3f - 2f * remaining)
            frame.sweeps.fadeNext(weight)
            frame.emitters.fadeNext(weight)
        }
    }
}

internal class LavenderWind {
    private val frame = LavenderWindFrame()
    private val dualWind = DualWindState()
    private val directionLock = StrokeDirectionLock()
    private val curtain = GustCurtain()
    private var strokeX = 0f
    private var strokeY = 0f
    private var tracking = false
    private var gust = 0f
    var renderer: LavenderGlRenderer? = null

    fun impulse(px: Float, density: Float) {
        gust = LavenderWindMath.injectWindGust(gust, px, density)
    }

    fun beginStroke(normX: Float, normY: Float) {
        directionLock.begin()
        tracking = normX.isFinite() && normY.isFinite()
        strokeX = normX
        strokeY = normY
    }

    fun dragStroke(normX: Float, normY: Float, dxPx: Float, dyPx: Float, density: Float) {
        if (!tracking || !normX.isFinite() || !normY.isFinite()) return
        val direction = directionLock.onDelta(dxPx, dyPx, density) ?: return
        dualWind.trigger(direction)
        curtain.schedule(direction, strokeX, strokeY, frame)
    }

    fun endStroke() {
        tracking = false
        directionLock.end()
    }

    fun sympathy(seconds: Float) = LavenderWindMath.envelopeGaleSympathy(signedStrength, seconds)

    fun wake(pose: EnvelopePose, geometry: EnvelopeGeometry) = with(frame) {
        impulse(160f, 1f)
        originX = pose.centerXPx / geometry.screenWidthPx.coerceAtLeast(1f)
        originY = pose.centerYPx / geometry.screenHeightPx.coerceAtLeast(1f)
        burst = 0f
    }

    fun settle(): Unit = with(frame) {
        burst = 1f
        gust = 0f
        bend = 0f
        endStroke()
        dualWind.reset()
        copyChannels()
        curtain.clear()
        sweeps.clear()
        emitters.clear()
        renderer?.publishWind(this)
    }

    private fun copyChannels() {
        frame.rightStrength = dualWind.rightChannel.strength
        frame.rightPhase = dualWind.rightChannel.phase
        frame.leftStrength = dualWind.leftChannel.strength
        frame.leftPhase = dualWind.leftChannel.phase
    }

    fun step(dt: Float, seconds: Float): Unit = with(frame) {
        val elapsed = if (dt.isFinite()) dt.coerceAtLeast(0f) else 0f
        LavenderWindMath.stepWind(phase, gust, elapsed) { angle, speed ->
            phase = angle
            gust = speed
        }
        bend += (gust - bend) * (1f - exp(-16f * elapsed))
        burst = (burst + elapsed / 1.15f).coerceAtMost(1f)
        if (elapsed > 0f) {
            val previousLean = signedStrength
            val previousPeak = peakStrength
            dualWind.step(elapsed)
            copyChannels()
            // Trapezoidal integration. Only velocity changes sign, never the position.
            val travel = 0.14f * elapsed.coerceAtMost(1.95f)
            driftX = (driftX + (previousLean + signedStrength) * travel) % 1f
            driftY = (driftY - (previousPeak + peakStrength) * travel * 0.16f) % 1f
            sweeps.step(elapsed)
            emitters.step(elapsed)
            curtain.step(elapsed, this)
        }
        if (seconds.isFinite()) this.seconds = seconds
        renderer?.publishWind(this)
    }

    // Canvas invalidates on clock time. These values are sampled on the same UI thread.
    val angle get() = frame.phase
    val strength get() = frame.bend
    val burst get() = frame.burst
    val originX get() = frame.originX
    val originY get() = frame.originY
    val signedStrength get() = LavenderWindMath.signedStrength(dualWind)
    val peakStrength get() = LavenderWindMath.peakStrength(dualWind)
    val rightPhase get() = frame.rightPhase
    val leftPhase get() = frame.leftPhase
    val driftX get() = frame.driftX
    val driftY get() = frame.driftY
    val sweeps get() = frame.sweeps
    val emitters get() = frame.emitters
}

/** A preview has no coroutine frame loop. All device-side image decoding stays off main. */
@Composable
internal fun lavenderBitmap(id: Int): ImageBitmap? {
    val resources = LocalContext.current.resources
    if (LocalInspectionMode.current) return ImageBitmap.imageResource(id)
    val image by produceState<ImageBitmap?>(null, resources, id) {
        value = withContext(Dispatchers.Default) {
            BitmapFactory.decodeResource(resources, id)?.asImageBitmap()?.apply { prepareToDraw() }
        }
    }
    return image
}

private val firstLight = Brush.verticalGradient(listOf(
    Color(0xFF198DF2), Color(0xFF9FD9FE), Color(0xFFC0AAF6), Color(0xFF412273)
))

@Composable
internal fun LavenderFieldBackdrop(
    clock: GalaxyFlowClock, wind: LavenderWind, hudReveal: () -> Float, isActive: Boolean
) {
    var failed by remember { mutableStateOf(false) }
    DisposableEffect(clock, wind, isActive) {
        if (isActive) clock.lavenderWind = wind
        onDispose {
            clock.lavenderWind = null
            wind.settle()
        }
    }
    if (LocalInspectionMode.current || failed) {
        LavenderCanvasFallback(clock, wind, hudReveal)
        return
    }

    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val renderer = remember { LavenderGlRenderer(context.resources) { failed = true } }
    val gate = remember(isActive) { GalaxyPlaybackGate(tabActive = isActive) }
    val gyro = remember(context, renderer) {
        GalaxyGyroController(context) { yaw, pitch ->
            renderer.gyroYawRad = yaw
            renderer.gyroPitchRad = pitch
        }
    }
    var ready by remember { mutableStateOf(false) }
    val reveal by rememberUpdatedState(hudReveal)
    LaunchedEffect(renderer, isActive) {
        if (isActive) snapshotFlow { reveal() }.collect { renderer.hudReveal = it }
    }
    DisposableEffect(renderer, lifecycle, gyro, wind, gate) {
        fun playback(resumed: Boolean) {
            gate.lifecycleResumed = resumed
            if (!gate.shouldRender) wind.settle()
            renderer.setResumed(gate.shouldRender)
            if (gate.shouldRender) gyro.resume() else gyro.pause()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> playback(true)
                Lifecycle.Event.ON_PAUSE -> playback(false)
                else -> Unit
            }
        }
        wind.renderer = renderer
        wind.step(0f, clock.ambientTimeSec)
        if (gate.tabActive) lifecycle.addObserver(observer)
        onDispose {
            if (gate.tabActive) {
                lifecycle.removeObserver(observer)
                playback(false)
            }
            wind.renderer = null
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
        modifier = Modifier.fillMaxSize().drawWithContent {
            drawContent()
            if (!ready) drawRect(firstLight)
        },
        onRelease = { renderer.release() },
        update = { it.visibility = if (gate.textureVisible) View.VISIBLE else View.INVISIBLE }
    )
}

@Composable
internal fun LavenderCanvasFallback(clock: GalaxyFlowClock, wind: LavenderWind, hudReveal: () -> Float) {
    val plate = lavenderBitmap(R.drawable.lavender_sky_castle)
    val stems = lavenderBitmap(R.drawable.lavender_fg_stalks)
    val mist = remember { Brush.verticalGradient(
        0.44f to Color.Transparent, 0.535f to Color(0xFF190F45)
    ) }
    val sideMist = remember { Brush.horizontalGradient(
        0.38f to Color.Transparent, 0.56f to Color(0xFF190F45)
    ) }
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val time = clock.ambientTimeSec
        val wake = hudReveal()
        val leanStrength = wind.signedStrength
        val windMag = wind.peakStrength
        if (plate == null) drawRect(firstLight) else {
            val scale = lavenderCoverScale(w, h)
            val dst = IntSize((plate.width * scale).roundToInt(), (plate.height * scale).roundToInt())
            val shift = (dst.height * 0.14f - h * 0.40f).coerceAtLeast(0f)
            val origin = IntOffset(((w - dst.width) / 2).roundToInt(), ((h - dst.height) / 2 + shift).roundToInt())
            drawImage(plate, dstOffset = origin, dstSize = dst)
            drawCircle(Color(0xFFFFF2CD), w * 0.06f,
                Offset(origin.x + dst.width * 0.493f, origin.y + dst.height * 0.382f),
                alpha = 0.09f + 0.04f * sin(time * PI.toFloat() / 2))
        }
        drawRect(if (w > h) sideMist else mist, alpha = 0.36f * wake)
        val coverY = h / (1536f * lavenderCoverScale(w, h))
        val fieldTop = lavenderFieldTop(coverY, 0f, 0f)
        val fraction = lavenderStalkHeight(coverY)
        if (stems != null && fraction > 0f) {
            // The two sprays keep their natural aspect even in a wide split-screen window.
            val artworkWidth = (w / lavenderStalkSpan(w, h, fraction)).roundToInt()
            val edge = (0.062f * artworkWidth).roundToInt()
            val half = artworkWidth / 2
            val height = (fraction * h).roundToInt()
            for (side in 0..1) {
                val start = if (side == 0) -edge else w.roundToInt() + edge - half
                val sourceX = if (side == 0) 0 else stems.width / 2
                val amount = LavenderWindMath.stalkSway(0.14f + 0.72f * side, 1f, wind.angle, wind.strength)
                // Shear about the bottom edge, keeping the entire root line planted.
                val lean = amount + 0.084f * leanStrength + 0.012f * windMag * sin(3f * wind.angle + side)
                val canvas = drawContext.canvas.nativeCanvas
                canvas.save()
                try {
                    canvas.translate(0f, h)
                    canvas.skew(-lean * artworkWidth / height.coerceAtLeast(1), 0f)
                    canvas.translate(0f, -h)
                    drawImage(stems, srcOffset = IntOffset(sourceX, 0),
                        srcSize = IntSize(stems.width / 2, stems.height),
                        dstOffset = IntOffset(start, h.roundToInt() - height + 2),
                        dstSize = IntSize(half.coerceAtLeast(1), height.coerceAtLeast(1)),
                        alpha = 1f - 0.22f * wake)
                } finally {
                    canvas.restore()
                }
            }
        }
        if (wind.burst < 1f) {
            val t = wind.burst
            val spread = size.minDimension * (1f - (1f - t).pow(3))
            for (i in 1..16) {
                val p = Offset(wind.originX * w, wind.originY * h) +
                    Offset(0.27f * sin(i * 2.4f) + 0.18f * t, -0.12f + 0.10f * cos(i * 2.4f)) * spread
                drawCircle(Color(0xFFFFD8FC), density * 2.3f, p, alpha = 0.82f * sin(t * PI.toFloat()))
            }
        }
        val emit = wind.emitters
        if (emit.active) clipRect(top = fieldTop * h) {
            for (slot in 0 until emit.slots) {
                val t = emit.pos[slot * 4 + 2]
                val power = emit.pos[slot * 4 + 3]
                if (power <= 0f) continue
                val origin = Offset(emit.pos[slot * 4] * w, maxOf(emit.pos[slot * 4 + 1], fieldTop + 0.1f) * h)
                val dir = Offset(emit.dir[slot * 2], emit.dir[slot * 2 + 1])
                val spread = size.minDimension * t * (2f - t)
                val alpha = power * (t * 18f).coerceAtMost(1f)
                for (i in 0 until 12) {
                    val a = i * 2.4f + slot + t * (4f + i)
                    val p = origin + (dir * (0.17f + i * 0.023f) +
                        Offset(0.19f * sin(a), 0.07f * cos(a) - 0.014f * i)) * spread
                    if (i % 5 == 0) {
                        drawCircle(Color(0xFFFFF4CF), 1.65f * density, p, alpha)
                    } else {
                        val r = (4.6f + 1.8f * sin(2f * a)) * density
                        rotate(a * 60f, p) {
                            drawOval(if (i % 2 == 0) Color(0xFFFFCDEB) else Color(0xFFCC9CFF),
                                p - Offset(r, 0.44f * r), Size(2f * r, 0.88f * r), alpha)
                        }
                    }
                }
            }
        }
        val cycle = wind.angle / LavenderWindMath.PERIOD
        for (i in 1..76) {
            val field = i % 3 == 0
            val x = (0.618034f * i + cycle * (1 + i % 3) + if (field) wind.driftX else 0f) % 1f
            val y = (0.41421f * i + 2f - cycle + 0.023f * sin(i + time * PI.toFloat()) +
                if (field) wind.driftY else 0f) % 1f
            val row = if (field) fieldTop + (1f - fieldTop) * y else fieldTop * y
            val py = (row + 0.08f * y - 0.04f) * h
            val petal = i % 4 == 0
            val radius = density * (if (petal) 2.1f else 0.9f) * (if (field) 1f + 0.12f * windMag else 1f)
            val fade = if (field) ((py - fieldTop * h - radius) / (0.04f * h)).coerceIn(0f, 1f)
                else ((1f - y) / 0.08f).coerceIn(0f, 1f)
            drawCircle(if (petal) Color(0xFFEBCCFF) else Color(0xFFFFF6DA),
                radius, Offset((1.08f * x - 0.04f) * w, py),
                alpha = fade * (0.50f + 0.25f * cos(i + time * PI.toFloat())))
        }
    }
}
