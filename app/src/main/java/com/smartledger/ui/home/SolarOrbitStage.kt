package com.smartledger.ui.home

import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartledger.ui.home.CosmicPalette as P
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.*

internal data class PlanetMetric(
    val label: String,
    val value: String,
    val baseColor: Color,
    val coreColor: Color,
    val accentColor: Color,
    val diameter: Dp,
    val refund: String? = null,
    val pending: Boolean = false,
    val ringed: Boolean = false,
    val action: (() -> Unit)? = null
) {
    val highlight get() = coreColor
}

private const val PLANETS = 5
private const val STEP = 360f / PLANETS

/** Drag writes synchronously. Only settling needs a coroutine, which the next drag cancels. */
@Stable
internal class OrbitMotion(
    private val scope: CoroutineScope,
    private val userDegrees: MutableFloatState,
    private val scrollDegrees: State<Float>
) {
    private var settling: Job? = null
    var orbsVisible by mutableStateOf(false)
        private set
    var lastInteractionSeq by mutableIntStateOf(0)
        private set
    var dragging by mutableStateOf(false)
        private set

    fun revealOrbs() {
        orbsVisible = true
        touchOrbs()
    }

    fun hideOrbs() {
        orbsVisible = false
    }

    fun stop() {
        settling?.cancel()
        settling = null
        dragging = false
    }

    fun touchOrbs() {
        lastInteractionSeq++
    }

    val degrees get() = userDegrees.floatValue + scrollDegrees.value
    val focused by derivedStateOf {
        (OrbitMath.normalizePositiveDegrees(-degrees) / STEP).roundToInt() % PLANETS
    }

    fun drag(delta: Float) {
        dragging = true
        touchOrbs()
        settling?.cancel()
        settling = null
        userDegrees.floatValue += delta
    }

    fun release(velocity: Float) {
        dragging = false
        touchOrbs()
        settling?.cancel()
        settling = scope.launch {
            var speed = velocity.coerceIn(-1000f, 1000f)
            if (abs(speed) > 45f) {
                animateDecay(userDegrees.floatValue, speed,
                    FloatExponentialDecaySpec(frictionMultiplier = 1.55f, absVelocityThreshold = 45f)
                ) { angle, remaining ->
                    userDegrees.floatValue = angle
                    speed = remaining
                }
            }
            springTo(OrbitMath.nearestSnapAngle(degrees, PLANETS) - scrollDegrees.value, speed)
        }
    }

    fun select(index: Int, action: (() -> Unit)?) {
        touchOrbs()
        val angle = OrbitMath.normalizeSignedDegrees(degrees + index * STEP)
        if (focused == index) action?.invoke()
        val target = userDegrees.floatValue - angle
        settling?.cancel()
        settling = scope.launch { springTo(target, 0f) }
    }

    private suspend fun springTo(target: Float, velocity: Float) {
        animate(
            initialValue = userDegrees.floatValue, targetValue = target, initialVelocity = velocity,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        ) { value, _ -> userDegrees.floatValue = value }
        userDegrees.floatValue = OrbitMath.normalizeSignedDegrees(target)
    }
}

@Composable
internal fun rememberOrbitMotion(scrollDegrees: State<Float>): OrbitMotion {
    val scope = rememberCoroutineScope()
    val user = rememberSaveable { mutableFloatStateOf(0f) }
    return remember(scope, user, scrollDegrees) { OrbitMotion(scope, user, scrollDegrees) }
}

/** Share the same projection between placement, crescent lighting and the spark trails. */
@Stable
internal class OrbPaths(
    private val motion: OrbitMotion,
    private val reveal: State<Float>,
    val rx: Float, val ry: Float, val fit: Float
) {
    val progress get() = reveal.value
    val expansion get() = 0.86f + 0.14f * progress
    val offset get() = motion.degrees + (1f - progress) * 32f
    fun angleRad(index: Int) = OrbitMath.normalizeSignedDegrees(offset + index * STEP) * PI.toFloat() / 180f

    fun sunDirection(index: Int): Offset {
        val angle = angleRad(index)
        val vector = Offset(-rx * sin(angle), -ry * cos(angle))
        return vector / vector.getDistance().coerceAtLeast(0.0001f)
    }
}

@Composable
internal fun OrbitAutoHide(motion: OrbitMotion) {
    // Observe touch activity without invalidating composition on each pointer move.
    LaunchedEffect(motion) {
        snapshotFlow { if (motion.orbsVisible && !motion.dragging) motion.lastInteractionSeq else null }
            .collectLatest { activity ->
                if (activity != null) {
                    delay(8000L)
                    motion.hideOrbs()
                }
            }
    }
}

internal fun Modifier.orbitGestures(
    motion: OrbitMotion, clock: GalaxyFlowClock, density: Float,
    onHudInteract: () -> Unit, onStageEmptyTap: () -> Unit
): Modifier = this
    .observeHudTouches(onHudInteract)
    .pointerInput(motion, clock, density, onHudInteract) {
        val tracker = VelocityTracker()
        var degreesPerPixel = 0f
        detectHorizontalDragGestures(
            onDragStart = {
                onHudInteract()
                degreesPerPixel = 210f / size.width.coerceAtLeast(1)
                motion.revealOrbs()
                tracker.resetTracking()
                motion.drag(0f)
            },
            onHorizontalDrag = { change, dx ->
                tracker.addPosition(change.uptimeMillis, change.position)
                clock.impulse(abs(dx), density)
                motion.drag(dx * degreesPerPixel)
            },
            onDragEnd = { motion.release(tracker.calculateVelocity().x * degreesPerPixel) },
            onDragCancel = { motion.release(0f) }
        )
    }
    .pointerInput(motion, onStageEmptyTap, onHudInteract) {
        // Child clickables consume their down events before this detector.
        detectTapGestures {
            if (motion.orbsVisible) {
                onHudInteract()
                motion.hideOrbs()
            } else onStageEmptyTap()
        }
    }

@Composable
internal fun SolarOrbitStage(
    motion: OrbitMotion,
    dateCaption: String,
    clock: GalaxyFlowClock,
    onSunPositioned: (LayoutCoordinates) -> Unit,
    yearMonth: String,
    isCurrentMonth: Boolean,
    totalBalance: Double,
    initialBalance: Double,
    cumulativeNet: Double,
    monthExpense: Double,
    monthIncome: Double,
    todayExpense: Double,
    refundedTotal: Double,
    pendingRefundCount: Int,
    pendingNoticeCount: Int,
    balanceAlpha: () -> Float,
    onCoreTap: () -> Unit,
    onStageEmptyTap: () -> Unit,
    onHudInteract: () -> Unit,
    onRefunds: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onOpenMonth: () -> Unit,
    onSearch: () -> Unit,
    onExport: () -> Unit,
    onOpenSkins: () -> Unit,
    isActive: Boolean = true,
    modifier: Modifier = Modifier
) {
    OrbitAutoHide(motion)
    val visible = motion.orbsVisible
    val reveal = if (!isActive) rememberUpdatedState(0f) else animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (visible) tween(460, easing = FastOutSlowInEasing)
            else tween(680, easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)),
        label = "stardust"
    )
    val designHeight = if (refundedTotal > 0) 328.dp else 296.dp
    val metrics = remember(
        monthExpense, monthIncome, todayExpense, refundedTotal, pendingRefundCount,
        isCurrentMonth, onOpenMonth, onRefunds
    ) {
        listOf(
            PlanetMetric(if (isCurrentMonth) "本月净支出" else "当月净支出", cny(monthExpense),
                P.Mars, P.MarsCore, Color(0xFFFF4474), 50.dp,
                refund = if (refundedTotal > 0) "已冲减 ${cny(refundedTotal)}" else null),
            PlanetMetric(if (isCurrentMonth) "本月收入" else "当月收入", cny(monthIncome),
                P.Emerald, P.EmeraldCore, Color(0xFF03BFD4), 50.dp),
            PlanetMetric("今日支出", cny(todayExpense), P.Ice, P.IceCore,
                Color(0xFF53CFFF), 48.dp),
            PlanetMetric("退款冲减", cny(refundedTotal), P.Amethyst, P.AmethystCore,
                Color(0xFFEE87F8), 48.dp,
                pending = pendingRefundCount > 0, action = if (pendingRefundCount > 0) onRefunds else null),
            PlanetMetric("月度结余", cny(monthIncome - monthExpense), P.Ring, P.SunTextSecondary,
                P.SunAmber, 74.dp,
                ringed = true, action = onOpenMonth)
        )
    }
    val density = LocalDensity.current.density
    Column(
        modifier.statusBarsPadding()
            .orbitGestures(motion, clock, density, onHudInteract, onStageEmptyTap),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CosmicControls(dateCaption, yearMonth, isCurrentMonth, pendingNoticeCount, balanceAlpha, clock,
            onPrevious, onNext, onOpenMonth, onSearch, onExport, onOpenSkins, onHudInteract, isActive)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            BoxWithConstraints(Modifier.sizeIn(maxWidth = 490.dp, maxHeight = designHeight).fillMaxSize()) {
                val fit = minOf(1f, maxWidth / OrbitMath.STAGE_WIDTH_DP.dp, maxHeight / designHeight)
                val rx = constraints.maxWidth / 2f - OrbitMath.SIDE_RESERVE_DP * density * fit
                val ry = OrbitMath.ORBIT_HEIGHT_RADIUS_DP * density * fit
                val orbit = remember(motion, reveal, rx, ry, fit) { OrbPaths(motion, reveal, rx, ry, fit) }
                CoalescingDust(orbit, metrics, Modifier.matchParentSize())
                PlanetarySystem(motion, orbit, metrics, clock, onHudInteract) {
                    GoldenSun(totalBalance, initialBalance, cumulativeNet, onCoreTap,
                        revealAlpha = balanceAlpha,
                        textScale = (fit / 0.83f).coerceIn(0.72f, 1f),
                        modifier = Modifier.onGloballyPositioned(onSunPositioned))
                }
            }
        }
    }
}

@Composable
private fun PlanetarySystem(
    motion: OrbitMotion,
    orbit: OrbPaths,
    metrics: List<PlanetMetric>,
    clock: GalaxyFlowClock,
    onHudInteract: () -> Unit,
    sun: @Composable () -> Unit
) {
    // Removing the children also removes hit targets and accessibility nodes.
    val shown by remember(orbit) { derivedStateOf { orbit.progress >= 0.05f } }
    val focused = if (shown) motion.focused else -1
    Layout(
        content = {
            sun()
            if (shown) metrics.forEachIndexed { index, metric ->
                val select = {
                    onHudInteract()
                    motion.select(index, metric.action)
                }
                PlanetSphere(metric, index, orbit, clock, Modifier.size(metric.diameter)
                    .clearAndSetSemantics { }
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = select))
                MetricBadge(metric, index == focused, select)
            }
        },
        modifier = Modifier.fillMaxSize()
    ) { measurables, constraints ->
        val children = measurables.map { it.measure(Constraints()) }
        val cx = constraints.maxWidth / 2f
        val cy = constraints.maxHeight / 2f
        val margin = 3.dp.toPx() * orbit.fit
        layout(constraints.maxWidth, constraints.maxHeight) {
            // Let the visible orbs take precedence over the outer part of the 136 dp target.
            children[0].placeWithLayer(0, 0, zIndex = -2f) {
                translationX = cx - size.width / 2f
                translationY = cy - size.height / 2f
            }
            if (children.size == 1) return@layout
            val p = orbit.progress
            val rx = orbit.rx * orbit.expansion
            val ry = orbit.ry * orbit.expansion
            val scale = orbit.fit * (0.48f + 0.52f * p)
            repeat(PLANETS) { index ->
                val node = OrbitMath.computeOrbitNode(index, PLANETS, orbit.offset, cx, cy, rx, ry)
                val z = if (node.isInFrontOfSun) 1f + node.depth else node.depth - 1f
                val orb = children[index * 2 + 1]
                val badge = children[index * 2 + 2]
                orb.placeWithLayer(0, 0, zIndex = z) {
                    translationX = node.x - size.width / 2f
                    translationY = node.y - size.height / 2f
                    scaleX = scale * node.scale
                    scaleY = scaleX
                    alpha = p
                }
                val badgeScale = scale * (1f + 0.10f * node.focusFactor)
                val bx = OrbitMath.badgeCoordinate(node.x, cx, rx, badge.width * badgeScale / 2f, margin)
                val by = OrbitMath.badgeCoordinate(node.y, cy, ry, badge.height * badgeScale / 2f, margin)
                badge.placeWithLayer(0, 0, zIndex = z + 0.01f) {
                    translationX = bx - size.width / 2f
                    translationY = by - size.height / 2f
                    scaleX = badgeScale
                    scaleY = badgeScale
                    alpha = p
                }
            }
        }
    }
}

@Composable
private fun MetricBadge(metric: PlanetMetric, focused: Boolean, onClick: () -> Unit) {
    val focus = animateFloatAsState(if (focused) 1f else 0f, label = "spotlight")
    Column(
        Modifier.width(if (metric.ringed) 58.dp else 68.dp)
            .drawWithCache {
                val half = 9.dp.toPx()
                val y = size.height - 0.75.dp.toPx()
                val start = Offset(size.width / 2f - half, y)
                val end = Offset(size.width / 2f + half, y)
                val line = Brush.horizontalGradient(
                    listOf(Color.Transparent, P.SunGold, Color.Transparent), start.x, end.x
                )
                onDrawBehind {
                    drawLine(line, start, end, 1.5.dp.toPx(), alpha = focus.value)
                }
            }
            .semantics { selected = focused }
            .clickable(remember { MutableInteractionSource() }, indication = null,
                role = Role.Button, onClick = onClick, onClickLabel = when {
                    !focused -> "移到前方"
                    metric.pending -> "待关联退款"
                    metric.ringed -> "打开日历"
                    else -> "聚焦"
                })
            .padding(horizontal = 2.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val style = P.TabularStyle.copy(fontWeight = FontWeight.Light, letterSpacing = 0.8.sp)
        FittedLine(metric.label, style.copy(color = metric.highlight.copy(alpha = 0.85f),
            fontSize = 11.sp), Modifier.height(15.dp))
        FittedLine(metric.value, style.copy(color = P.TextPrimary,
            fontSize = 13.sp, fontWeight = FontWeight.Normal), Modifier.height(17.dp))
        metric.refund?.let {
            FittedLine(it, style.copy(color = P.WarningAmber, fontSize = 10.sp), Modifier.height(14.dp))
        }
    }
}

@Composable
private fun CosmicControls(
    dateCaption: String,
    yearMonth: String,
    isCurrentMonth: Boolean,
    pendingNoticeCount: Int,
    balanceAlpha: () -> Float,
    clock: GalaxyFlowClock,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onOpenMonth: () -> Unit,
    onSearch: () -> Unit,
    onExport: () -> Unit,
    onOpenSkins: () -> Unit,
    onHudInteract: () -> Unit,
    isActive: Boolean
) {
    var more by remember(isActive) { mutableStateOf(false) }
    val month = yearMonth.substringAfter('-').trimStart('0')
    fun interact(action: () -> Unit) {
        onHudInteract()
        action()
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(Modifier.padding(start = 9.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(dateCaption, color = P.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Light,
                    letterSpacing = 1.6.sp, style = MaterialTheme.typography.bodySmall.copy(shadow = P.ControlShadow))
                if (pendingNoticeCount > 0) PendingStar(clock, balanceAlpha)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { interact(onPrevious) }, modifier = Modifier.size(37.dp)) {
                    ControlIcon(Control.Previous)
                }
                FittedLine("${yearMonth.substringBefore('-')}年${month}月",
                    P.TabularStyle.copy(fontWeight = FontWeight.Light, color = P.TextPrimary, fontSize = 15.sp,
                        letterSpacing = 2.sp, shadow = P.ControlShadow),
                    Modifier.weight(1f, fill = false).height(37.dp)
                        .clickable(onClickLabel = "打开日历") { interact(onOpenMonth) }.padding(horizontal = 4.dp))
                IconButton(onClick = { interact(onNext) }, enabled = !isCurrentMonth, modifier = Modifier.size(37.dp)) {
                    ControlIcon(Control.Next, enabled = !isCurrentMonth)
                }
            }
        }
        IconButton(onClick = { interact(onSearch) }) { ControlIcon(Control.Search) }
        Box {
            IconButton(onClick = { interact { more = true } }) {
                ControlIcon(Control.More)
            }
            if (isActive) DropdownMenu(expanded = more, onDismissRequest = { interact { more = false } },
                containerColor = P.GlassCardElevated) {
                DropdownMenuItem(text = { Text("切换皮肤", color = P.TextPrimary) },
                    leadingIcon = { Icon(Icons.Default.Palette, null, tint = P.SunGold) },
                    onClick = { more = false; interact(onOpenSkins) })
                DropdownMenuItem(text = { Text("导出CSV", color = P.TextPrimary) },
                    leadingIcon = { Icon(Icons.Default.FileDownload, null, tint = P.SunGold) },
                    onClick = { more = false; interact(onExport) })
            }
        }
    }
}

@Composable
private fun PendingStar(clock: GalaxyFlowClock, balanceAlpha: () -> Float) {
    Spacer(Modifier.padding(start = 8.dp).size(4.5.dp).drawWithCache {
        val radius = 8.dp.toPx()
        val glow = Brush.radialGradient(listOf(P.SunGold, Color.Transparent), radius = radius)
        onDrawBehind {
            val visibility = (1f - balanceAlpha() / 0.2f).coerceIn(0f, 1f)
            if (visibility > 0f) {
                val pulse = 0.82f + 0.18f * sin(clock.ambientTimeSec * PI.toFloat() * 0.5f)
                drawCircle(glow, radius, alpha = visibility * pulse * 0.48f)
                drawCircle(P.SunGold, alpha = visibility * pulse)
            }
        }
    })
}

private enum class Control(val label: String) {
    Previous("上一月"), Next("下一月"), Search("搜索"), More("更多")
}

/** Draw all four glyphs with the same fine stroke and diffuse lift as the month. */
@Composable
private fun ControlIcon(control: Control, enabled: Boolean = true) {
    Spacer(Modifier.size(24.dp).semantics { contentDescription = control.label }.drawWithCache {
        val d = size.width / 24f
        val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = (if (enabled) P.TextPrimary.copy(alpha = 0.82f) else P.TextMuted).toArgb()
            strokeWidth = 1.4f * d
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
            style = if (control == Control.More) android.graphics.Paint.Style.FILL else android.graphics.Paint.Style.STROKE
            val shadow = P.ControlShadow
            setShadowLayer(shadow.blurRadius, shadow.offset.x, shadow.offset.y, shadow.color.toArgb())
        }
        val path = android.graphics.Path().apply {
            when (control) {
                Control.Previous, Control.Next -> {
                    val dx = if (control == Control.Previous) 2.3f else -2.3f
                    moveTo((12f + dx) * d, 7.4f * d)
                    lineTo((12f - dx) * d, 12f * d)
                    lineTo((12f + dx) * d, 16.6f * d)
                }
                Control.Search -> {
                    addCircle(10.5f * d, 10.5f * d, 6.6f * d, android.graphics.Path.Direction.CW)
                    moveTo(15.2f * d, 15.2f * d)
                    lineTo(20.2f * d, 20.2f * d)
                }
                Control.More -> for (y in 5..19 step 7) {
                    addCircle(12f * d, y * d, 1.35f * d, android.graphics.Path.Direction.CW)
                }
            }
        }
        onDrawBehind { drawContext.canvas.nativeCanvas.drawPath(path, ink) }
    })
}
