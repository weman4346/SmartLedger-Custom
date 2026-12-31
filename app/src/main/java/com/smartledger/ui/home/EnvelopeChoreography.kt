package com.smartledger.ui.home

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal enum class EnvelopePhase { RESTING, FLYING_UP, AWAKE, RETURNING_FROM_BOTTOM }

internal data class EnvelopeGeometry(
    val screenWidthPx: Float,
    val screenHeightPx: Float,
    val restCenterXPx: Float,
    val restCenterYPx: Float,
    val envelopeHeightPx: Float,
    val density: Float = 1f
)

internal data class LavenderLayout(
    val geometry: EnvelopeGeometry, val stageWidth: Float, val stageHeight: Float,
    val room: Float, val radiusY: Float, val streamLeft: Float, val streamTop: Float
)

/** Absolute coordinates shared by the stage, overlay and transaction viewport. */
internal fun lavenderLayout(
    width: Float, height: Float, density: Float, status: Float, bottom: Float,
    left: Float = 0f, right: Float = 0f
): LavenderLayout {
    val wide = width > height
    val usable = (width - left - right).coerceAtLeast(1f)
    val stageWidth = if (wide) usable * 0.47f else usable
    val stageHeight = if (wide) (height - bottom).coerceAtLeast(1f)
        else minOf(0.47f * height, (height - bottom - 150f * density).coerceAtLeast(0.40f * height))
    val roomTop = status + 58f * density
    val room = (stageHeight - roomTop).coerceAtLeast(1f)
    val radiusY = (room * 0.5f - 25f * density).coerceIn(0f, 76f * density)
    val centerY = if (wide) roomTop + room * 0.5f else
        (height * 0.21f).coerceIn(roomTop + minOf(room * 0.5f, 72f * density),
            roomTop + room * 0.5f)
    val letterWidth = minOf((stageWidth * 0.20f).coerceIn(60f * density, 118f * density), room * 0.92f)
    return LavenderLayout(
        EnvelopeGeometry(width, height, left + stageWidth * 0.5f, centerY, letterWidth * 0.75f, density),
        stageWidth, stageHeight, room, radiusY,
        if (wide) left + stageWidth else left, if (wide) status else stageHeight
    )
}

internal data class EnvelopePose(
    val centerXPx: Float,
    val centerYPx: Float,
    val rotationZDeg: Float,
    val rotationXDeg: Float,
    val scale: Float,
    val alpha: Float,
    val shadowAlpha: Float
)

private const val PI_F = PI.toFloat()
private fun progress(t: Float) = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun smooth(a: Float, b: Float, t: Float): Float {
    val p = progress((t - a) / (b - a))
    return p * p * (3f - 2f * p)
}

internal fun envelopePose(
    phase: EnvelopePhase, t: Float, geometry: EnvelopeGeometry,
    seconds: Float = 0f, from: EnvelopePose? = null
): EnvelopePose = with(geometry) {
    val p = progress(t)
    val h = envelopeHeightPx
    val breeze = seconds * PI_F / 2f
    val rest = EnvelopePose(restCenterXPx, restCenterYPx + 4.5f * density * sin(breeze),
        2.5f * sin(breeze * 0.8f), 3f * cos(breeze), 1f, 1f, 0.18f - 0.04f * sin(breeze))
    val hidden = EnvelopePose(restCenterXPx, -1.15f * h, 0f, 0f, 0.84f, 0f, 0f)
    val arc = minOf(screenWidthPx * 0.075f, h * 0.75f)
    when (phase) {
        EnvelopePhase.RESTING -> rest
        EnvelopePhase.AWAKE -> hidden
        EnvelopePhase.FLYING_UP -> {
            val start = from ?: rest
            if (p == 0f) return start
            if (p == 1f) return hidden
            val lift = smooth(0f, 0.16f, p)
            val travel = smooth(0.09f, 1f, p)
            val billow = sin(p * PI_F)
            val fade = 1f - smooth(0.75f, 0.97f, p)
            EnvelopePose(
                mix(start.centerXPx, restCenterXPx, travel) + arc * 0.7f * sin(2f * PI_F * travel),
                mix(start.centerYPx, hidden.centerYPx, travel) - 0.08f * h * lift * (1f - travel),
                start.rotationZDeg * (1f - travel) - 8f * sin(2f * PI_F * p),
                start.rotationXDeg * (1f - travel) + 22f * billow,
                mix(start.scale, hidden.scale, travel) + 0.07f * sin(PI_F * lift),
                mix(start.alpha, 1f, lift) * fade, start.shadowAlpha * (1f - lift)
            )
        }
        EnvelopePhase.RETURNING_FROM_BOTTOM -> {
            if (p == 1f) return rest
            // Start outside the window. A cubic Hermite curve eases into the live breeze.
            val travel = p * (1.42f + p * (0.16f - 0.58f * p))
            val settle = smooth(0.62f, 1f, p)
            val entryX = if (screenWidthPx > screenHeightPx) screenWidthPx * 0.74f else restCenterXPx
            val billow = sin(PI_F * travel)
            EnvelopePose(
                mix(entryX, restCenterXPx, smooth(0.25f, 0.88f, p)) + arc * sin(2f * PI_F * travel),
                mix(screenHeightPx + 0.65f * h, rest.centerYPx, travel),
                mix(7f, rest.rotationZDeg, travel) - 12f * sin(2f * PI_F * travel),
                mix(-9f, rest.rotationXDeg, travel) + 19f * billow,
                0.93f + 0.07f * travel + 0.08f * billow, 1f, rest.shadowAlpha * settle
            )
        }
    }
}

internal fun balanceRevealAlpha(phase: EnvelopePhase, t: Float): Float = when (phase) {
    EnvelopePhase.RESTING -> 0f
    EnvelopePhase.FLYING_UP -> smooth(0.26f, 0.88f, t)
    EnvelopePhase.AWAKE -> 1f
    EnvelopePhase.RETURNING_FROM_BOTTOM -> 1f - smooth(0.53f, 0.91f, t)
}

/** Keep an overrun on both sides so the entire feather can enter and leave the list. */
internal fun billWipeLineY(
    streamTopPx: Float, streamHeightPx: Float, envelopeCenterYPx: Float,
    envelopeHeightPx: Float, returning: Boolean
): Float {
    if (!returning || streamHeightPx <= 0f) return Float.NaN
    return envelopeCenterYPx - 0.35f * envelopeHeightPx - streamTopPx
}

internal fun billWipeAlpha(rowCenterYInStream: Float, wipeEdgeYInStream: Float, featherPx: Float): Float {
    if (!wipeEdgeYInStream.isFinite()) return 1f
    val half = featherPx.coerceAtLeast(1f) / 2f
    return 1f - smooth(wipeEdgeYInStream - half, wipeEdgeYInStream + half, rowCenterYInStream)
}

internal fun recordButtonWipeAlpha(buttonCenterYInStream: Float, wipeEdgeYInStream: Float, featherPx: Float) =
    billWipeAlpha(buttonCenterYInStream, wipeEdgeYInStream, featherPx)

/** Only the starting frame is captured. Pose and wipe are sampled together at draw time. */
internal data class EnvelopeChoreography(
    val phase: EnvelopePhase,
    val from: EnvelopePose? = null,
    val initialBalance: Float = 0f,
    val initialVeil: Float = 0f,
    private val reverseWipeY: Float? = null
) {
    val reversing get() = reverseWipeY != null
    val durationMs get() = when (phase) {
        EnvelopePhase.FLYING_UP -> 540
        EnvelopePhase.RETURNING_FROM_BOTTOM -> 800
        else -> 0
    }

    fun pose(t: Float, geometry: EnvelopeGeometry, seconds: Float) =
        envelopePose(phase, t, geometry, seconds, from)

    fun balance(t: Float): Float = mix(initialBalance, 1f, balanceRevealAlpha(phase, t))

    fun stream(t: Float): Float = when (phase) {
        EnvelopePhase.RESTING -> 0f
        EnvelopePhase.FLYING_UP -> if (reversing) 1f else smooth(0.06f, 0.95f, t)
        else -> 1f
    }

    fun veil(t: Float): Float = when (phase) {
        EnvelopePhase.RETURNING_FROM_BOTTOM -> 1f - smooth(0.27f, 0.82f, t)
        EnvelopePhase.FLYING_UP -> mix(initialVeil, 1f, smooth(0f, 0.72f, t))
        else -> stream(t)
    }

    private fun returnY(t: Float, geometry: EnvelopeGeometry, seconds: Float): Float {
        val y = pose(t, geometry, seconds).centerYPx
        // In landscape the letter banks left out of the list. Let the feather continue
        // upward along the right pane so no header suddenly disappears on landing.
        return if (geometry.screenWidthPx > geometry.screenHeightPx)
            mix(y, -48f * geometry.density, smooth(0.50f, 0.96f, t)) else y
    }

    fun wipe(t: Float, geometry: EnvelopeGeometry, seconds: Float, top: Float, height: Float): Float {
        val y = when {
            phase == EnvelopePhase.RETURNING_FROM_BOTTOM -> returnY(t, geometry, seconds)
            reverseWipeY != null -> mix(reverseWipeY, geometry.screenHeightPx + geometry.envelopeHeightPx,
                smooth(0f, 0.72f, t))
            else -> return Float.NaN
        }
        return billWipeLineY(top, height, y, geometry.envelopeHeightPx, true)
    }

    fun transition(awake: Boolean, active: Boolean, t: Float, geometry: EnvelopeGeometry, seconds: Float):
        EnvelopeChoreography {
        if (!active) return settled(awake)
        val returning = phase == EnvelopePhase.RETURNING_FROM_BOTTOM
        return when {
            awake && (phase == EnvelopePhase.RESTING || returning) ->
                EnvelopeChoreography(EnvelopePhase.FLYING_UP, pose(t, geometry, seconds),
                    balance(t), veil(t), if (returning) returnY(t, geometry, seconds) else null)
            !awake && phase == EnvelopePhase.AWAKE -> EnvelopeChoreography(EnvelopePhase.RETURNING_FROM_BOTTOM)
            else -> this
        }
    }

    companion object {
        fun settled(awake: Boolean) =
            EnvelopeChoreography(if (awake) EnvelopePhase.AWAKE else EnvelopePhase.RESTING)
    }
}
