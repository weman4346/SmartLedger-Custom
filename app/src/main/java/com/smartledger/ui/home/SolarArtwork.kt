package com.smartledger.ui.home

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartledger.ui.home.CosmicPalette as P
import kotlin.math.*

@Composable
internal fun GoldenSun(
    total: Double, initial: Double, net: Double, onClick: () -> Unit,
    textScale: Float, modifier: Modifier = Modifier, revealAlpha: () -> Float = { 1f }
) {
    val showText by remember(revealAlpha) { derivedStateOf { revealAlpha() > 0.02f } }
    Box(
        modifier.size(136.dp).clip(CircleShape)
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button,
                onClickLabel = if (showText) "设置期初余额" else "唤醒账本", onClick = onClick)
            .semantics { if (!showText) contentDescription = "金色星系核心" },
        contentAlignment = Alignment.Center
    ) {
        // Keep the measured target in place, but remove hidden balances from TalkBack.
        if (!showText) return@Box
        val amount = remember(total) { cny(total) }
        val caption = remember(initial, net) {
            if (initial == 0.0) "点击设期初" else "净额 ${cny(net, signed = true)}"
        }
        val etched = P.TabularStyle.copy(color = P.EtchedAmberSecondary, shadow = P.EtchedSolarGlow)
        Column(
            Modifier.graphicsLayer {
                val a = revealAlpha()
                alpha = a
                scaleX = textScale * (0.94f + 0.06f * a)
                scaleY = scaleX
                translationY = (1f - a) * 6.dp.toPx()
            },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            FittedLine("总余额", etched.copy(fontSize = 11.sp, fontWeight = FontWeight.Normal,
                letterSpacing = 4.2.sp), Modifier.size(88.dp, 18.dp))
            FittedLine(amount, etched.copy(color = P.EtchedAmberPrimary, fontSize = 27.sp,
                fontWeight = FontWeight.Light, letterSpacing = 0.6.sp), Modifier.size(121.dp, 31.dp))
            FittedLine(caption, etched.copy(fontSize = 10.sp, fontWeight = FontWeight.Light,
                letterSpacing = 1.8.sp), Modifier.size(98.dp, 16.dp))
        }
    }
}

@Composable
internal fun PlanetSphere(
    metric: PlanetMetric, index: Int, orbit: OrbPaths, clock: GalaxyFlowClock, modifier: Modifier
) {
    val rings = if (metric.ringed) Modifier.drawWithCache {
        val halo = Stroke(3.6.dp.toPx())
        val band = Stroke(1.45.dp.toPx())
        val hair = Stroke(0.48.dp.toPx())
        val extent = Size(size.width * 0.915f, size.height * 0.31f)
        val origin = size.center - extent.center
        val ringTint = Brush.horizontalGradient(
            listOf(P.SunGold, metric.coreColor.copy(alpha = 0.6f), P.SunGold)
        )
        onDrawWithContent {
            val sun = orbit.sunDirection(index)
            fun DrawScope.arc(front: Boolean) {
                rotate(17.5f) {
                    val start = if (front) 0f else 180f
                    drawArc(ringTint, start, 180f, false, origin, extent, alpha = 0.18f, style = halo)
                    drawArc(ringTint, start, 180f, false, origin, extent, alpha = 0.62f, style = band)
                    drawArc(P.SunCore, start, 180f, false, origin, extent, alpha = 0.82f, style = hair)
                    val light = sun.x * 0.954f + sun.y * 0.301f
                    for (i in 0 until 54) {
                        val t = (start + i * (180f / 54f)) * PI.toFloat() / 180f
                        val x = cos(t)
                        val y = sin(t)
                        val drift = sin(i * 73f + clock.ambientTimeSec * 1.5707963f)
                        val pos = center + Offset(x * extent.width, y * extent.height) * (0.5f + 0.029f * drift)
                        val lit = (0.5f + 0.45f * (x * light + y * (sun.y * 0.954f - sun.x * 0.301f)))
                        drawCircle(P.SunCore, (0.28f + 0.49f * lit) * density, pos, 0.2f + 0.75f * lit)
                    }
                }
            }
            arc(false)
            drawContent()
            arc(true)
        }
    } else Modifier
    Box(modifier.then(rings), contentAlignment = Alignment.Center) {
        CelestialOrb(
            metric.baseColor, metric.coreColor, metric.accentColor, clock,
            if (metric.ringed) Modifier.size(44.dp) else Modifier.matchParentSize(),
            index, { orbit.progress }
        ) { orbit.sunDirection(index) }
        if (metric.pending) {
            Spacer(Modifier.matchParentSize().drawWithCache {
                val stroke = Stroke(1.dp.toPx())
                val marker = size.center + Offset(size.width, -size.height) * 0.29f
                onDrawBehind {
                    val pulse = 0.5f + 0.5f * sin(clock.ambientTimeSec * PI.toFloat())
                    drawCircle(P.WarningAmber, size.width * (0.42f + 0.06f * pulse),
                        alpha = 0.68f - 0.38f * pulse, style = stroke)
                    drawCircle(P.WarningAmber, 5.dp.toPx(), marker, alpha = 0.26f)
                    drawCircle(P.WarningAmber, 2.5.dp.toPx(), marker)
                    val ray = Offset(4.5.dp.toPx(), 0f)
                    val vertical = Offset(0f, ray.x)
                    drawLine(P.SunCore, marker - ray, marker + ray, 1.dp.toPx())
                    drawLine(P.SunCore, marker - vertical, marker + vertical, 1.dp.toPx())
                }
            })
        }
    }
}

/** Shared light and particle model for the five metric spheres. */
@Composable
internal fun CelestialOrb(
    body: Color, core: Color, accent: Color, clock: GalaxyFlowClock, modifier: Modifier,
    index: Int = 0, progress: () -> Float = { 1f }, sunDirection: () -> Offset
) {
    val shader = rememberCosmicShader(CELESTIAL_ORB_SHADER)
    val specks = remember(index) { Array(28) { OrbSpeck(it, index) } }
    Spacer(modifier.drawWithCache {
        val r = size.width * 0.34f
        val glow = Brush.radialGradient(listOf(accent.copy(alpha = 0.42f), Color.Transparent), radius = r * 1.46f)
        // The software crescent is built along +X, then aimed at the measured sun.
        val surface = Brush.radialGradient(
            0f to P.SunCore, 0.22f to core, 0.36f to body,
            0.57f to lerp(P.SpaceMid, body, 0.32f), 1f to P.SpaceAbyss,
            center = size.center + Offset(r * 1.36f, 0f), radius = r * 2.35f
        )
        val crescent = Brush.horizontalGradient(
            listOf(body.copy(alpha = 0.27f), core.copy(alpha = 0.38f), P.SunCore),
            startX = size.center.x - r, endX = size.center.x + r
        )
        val rim = Stroke(0.82.dp.toPx())
        onDrawBehind {
            val sun = sunDirection()
            val reveal = progress()
            if (Build.VERSION.SDK_INT >= 33 && shader != null && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                shader.orb(size.width, size.height, sun.x, sun.y, body, core, reveal)
                drawRect(shader.brush)
            } else {
                drawCircle(glow, r * 1.46f)
                rotate(atan2(sun.y, sun.x) * 180f / PI.toFloat()) {
                    drawCircle(surface, r, alpha = 0.93f)
                    drawCircle(crescent, r, style = rim)
                }
            }
            val time = clock.ambientTimeSec
            for (speck in specks) speck.draw(this, r, time, sun, core)
        }
    })
}

/** Inclined orbits in front of the disk disappear when they pass behind it. */
private class OrbSpeck(i: Int, planet: Int) {
    private val seed = 2.399963f * i + planet * 0.77f
    private val orbit = 1.03f + 0.32f * (i * 11 % 27) / 27f
    private val tilt = 0.38f + 0.57f * (i % 5) / 4f
    private val axis = Offset(cos(seed * 3f), sin(seed * 3f))
    private val transverse = Offset(-axis.y, axis.x) * tilt
    private val rate = OrbitMath.GALAXY_TURN * (12 + i % 11) / 240f
    private val pointDp = 0.29f + (i % 6) * 0.084f

    fun draw(scope: DrawScope, r: Float, time: Float, sun: Offset, tint: Color) = with(scope) {
        val a = seed + rate * time
        val depth = sin(a)
        val p = (axis * cos(a) + transverse * depth) * orbit
        val distance = p.getDistanceSquared()
        if (depth < 0f && distance < 1f) return@with
        val light = (0.63f + 0.27f * (p.x * sun.x + p.y * sun.y)).coerceIn(0f, 1f)
        val shimmer = 0.78f + 0.22f * sin(6f * a + seed)
        val alpha = (light + 0.11f * depth) * shimmer
        val at = center + p * r
        val px = (pointDp * density * (1f + 0.17f * depth)).coerceAtLeast(0.6f)
        drawCircle(tint, px * 2.75f, at, alpha * 0.18f)
        drawCircle(P.SunCore, px, at, alpha.coerceIn(0f, 1f))
    }
}

/** A deterministic fan converges along the tangent to each elliptical orbit. */
@Composable
internal fun CoalescingDust(orbit: OrbPaths, metrics: List<PlanetMetric>, modifier: Modifier) {
    Canvas(modifier) {
        val p = orbit.progress
        if (p <= 0.001f || p >= 0.98f) return@Canvas
        val light = sin(PI.toFloat() * p / 0.98f)
        for (i in metrics.indices) {
            val angle = orbit.angleRad(i)
            val s = sin(angle)
            val c = cos(angle)
            val at = center + Offset(orbit.rx * s, orbit.ry * c) * orbit.expansion
            val velocity = Offset(orbit.rx * c, -orbit.ry * s)
            val tangent = velocity / velocity.getDistance().coerceAtLeast(0.001f)
            val normal = Offset(-tangent.y, tangent.x)
            for (j in 0 until 22) {
                val seed = j * 2.399963f + i
                val distance = (1f - p) * (0.34f + (j % 7) * 0.11f)
                val sweep = 74.dp.toPx() * distance * orbit.fit
                val spread = sin(seed + 4f * p) * (0.12f + 0.36f * distance)
                val point = at - tangent * sweep + normal * (sweep * spread)
                val shimmer = 0.68f + 0.32f * sin(seed * 5f + p * 19f)
                val tint = if (j % 3 == 0) P.SunGold else metrics[i].coreColor
                drawCircle(tint, (0.34f + shimmer * 0.88f) * density, point, light * shimmer)
            }
        }
    }
}
