package com.smartledger.ui.home

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.smartledger.R
import kotlin.math.*

private val Plum = Color(0xFF241442)
private val SkyText = TextStyle(color = Plum, fontFeatureSettings = "tnum",
    shadow = Shadow(Color(0xF5FAFEFF), Offset.Zero, 10f))

@Stable
private class Flight(val geometry: EnvelopeGeometry, val clock: GalaxyFlowClock, awake: Boolean) {
    var path by mutableStateOf(EnvelopeChoreography.settled(awake))
        private set
    var t by mutableFloatStateOf(1f)
        private set

    val phase get() = path.phase
    fun pose() = path.pose(t, geometry, clock.ambientTimeSec)
    fun balance() = path.balance(t)
    fun veil() = path.veil(t)
    fun stream() = path.stream(t)

    suspend fun setAwake(awake: Boolean, active: Boolean, wind: LavenderWind) {
        val transition = path.transition(awake, active, t, geometry, clock.ambientTimeSec)
        // A tap mid-gust should launch from the letter's actual resting pose.
        val start = transition.from
        val next = if (phase == EnvelopePhase.RESTING && start != null) {
            val sway = wind.sympathy(clock.ambientTimeSec)
            transition.copy(from = start.copy(
                centerYPx = start.centerYPx - sway.liftDp * geometry.density,
                rotationZDeg = start.rotationZDeg + sway.rollDeg
            ))
        } else transition
        if (!active) wind.settle()
        if (next == path) return
        path = next
        if (next.durationMs == 0) {
            t = 1f
            return
        }
        t = 0f
        if (awake) wind.wake(requireNotNull(next.from), geometry)
        animate(0f, 1f, animationSpec = tween(next.durationMs, easing = LinearEasing)) { value, _ ->
            t = value
        }
        path = EnvelopeChoreography.settled(awake)
    }
}

@Composable
internal fun LavenderStage(
    motion: OrbitMotion,
    dateCaption: String,
    clock: GalaxyFlowClock,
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
    tabActive: Boolean,
    isActive: Boolean,
    awake: Boolean,
    bottomBarPadding: Dp,
    onWake: () -> Unit,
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
    stream: @Composable (Modifier, () -> Float, (() -> Float)?) -> Unit
) {
    OrbitAutoHide(motion)
    val wind = remember { LavenderWind() }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val metrics = remember(monthExpense, monthIncome, todayExpense, refundedTotal, pendingRefundCount,
        isCurrentMonth, onOpenMonth, onRefunds) {
        listOf(
            GardenMetric(if (isCurrentMonth) "本月净支出" else "当月净支出", cny(monthExpense),
                detail = if (refundedTotal > 0) "已冲减 ${cny(refundedTotal)}" else null),
            GardenMetric(if (isCurrentMonth) "本月收入" else "当月收入", cny(monthIncome)),
            GardenMetric("今日支出", cny(todayExpense)),
            GardenMetric("退款冲减", cny(refundedTotal),
                action = if (pendingRefundCount > 0) onRefunds else null),
            GardenMetric("月度结余", cny(monthIncome - monthExpense), action = onOpenMonth)
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val safe = WindowInsets.safeDrawing
        val left = safe.getLeft(density, direction).toFloat()
        val right = safe.getRight(density, direction).toFloat()
        val status = WindowInsets.statusBars.getTop(density).toFloat()
        val d = density.density
        val layout = remember(w, h, d, status, bottomBarPadding, left, right) {
            lavenderLayout(w, h, d, status, bottomBarPadding.value * d, left, right)
        }
        val (geometry, stageWidth, stageHeight, room, radiusY, listLeft, streamTop) = layout
        val centerY = geometry.restCenterYPx
        val letterWidth = geometry.envelopeHeightPx / 0.75f
        // Lifecycle changes discard partial flights. A return to Home never advances hidden time.
        val flight = remember(geometry, isActive, clock) { Flight(geometry, clock, awake) }
        LaunchedEffect(awake, flight) { flight.setAwake(awake, isActive, wind) }
        LavenderFieldBackdrop(clock, wind, flight::veil, tabActive)

        val phase = flight.phase
        val returning = phase == EnvelopePhase.RETURNING_FROM_BOTTOM
        val flying = phase == EnvelopePhase.FLYING_UP
        val wipe: (() -> Float)? = if (returning || flight.path.reversing) {
            {
                flight.path.wipe(flight.t, geometry, clock.ambientTimeSec, streamTop, h - streamTop)
            }
        } else null
        val region = Modifier.align(AbsoluteAlignment.TopLeft)
        Box(region.absoluteOffset(x = (left / d).dp)
            .size((stageWidth / d).dp, (stageHeight / d).dp)
            .orbitGestures(motion, clock, d, onHudInteract, onStageEmptyTap)) {
            val orbitVisible = motion.orbsVisible
            val petals = if (!isActive) rememberUpdatedState(0f) else animateFloatAsState(
                if (orbitVisible) 1f else 0f, tween(if (orbitVisible) 460 else 520),
                label = "lavender petals"
            )
            val compact = room < 176f * d
            val center = Offset(stageWidth / 2f, centerY)
            BalancePocket(flight, petals, totalBalance, initialBalance, cumulativeNet,
                if (phase == EnvelopePhase.RESTING) onWake else onCoreTap,
                center, compact, stageWidth / d)
            // Keep the envelope at 21% on tall phones. Only the far arc needs extra
            // clearance for controls when the status bar has a large display cutout.
            val orbitY = maxOf(centerY, stageHeight - room + radiusY + 20f * d)
            PetalRibbon(motion, clock, petals, metrics, Offset(center.x, orbitY),
                radiusY, compact, onHudInteract)
            LavenderControls(dateCaption, yearMonth, isCurrentMonth, pendingNoticeCount,
                clock, isActive, onPrevious, onNext, onOpenMonth, onSearch, onExport, onOpenSkins,
                onHudInteract)
        }
        val listWidth = (w - right - listLeft).coerceAtLeast(1f)
        val fieldDrag = if (isActive && phase == EnvelopePhase.RESTING) {
            Modifier.pointerInput(motion, wind, isActive, flight.phase, layout) {
                detectDragGestures(
                    onDragStart = { start ->
                        wind.beginStroke((start.x + listLeft) / w, (start.y + streamTop) / h)
                    },
                    onDragEnd = { wind.endStroke() },
                    onDragCancel = { wind.endStroke() }
                ) { change, dragAmount ->
                    wind.dragStroke(
                        (change.position.x + listLeft) / w, (change.position.y + streamTop) / h,
                        dragAmount.x, dragAmount.y, d
                    )
                    if (motion.orbsVisible) motion.hideOrbs()
                }
            }
        } else Modifier
        val listModifier = region.absoluteOffset(x = (listLeft / d).dp, y = (streamTop / d).dp)
            .size((listWidth / d).dp, ((h - streamTop).coerceAtLeast(1f) / d).dp)
            .then(fieldDrag)
            .pointerInput(motion, onStageEmptyTap) {
                detectTapGestures {
                    if (motion.orbsVisible) motion.hideOrbs() else onStageEmptyTap()
                }
            }
        stream(listModifier, flight::stream, wipe)
        // No clip or safe-area padding on the flying artwork, even across the bottom bar.
        EnvelopeOverlay(flight, wind, letterWidth / d, region)
        if (returning || flying) {
            // A second tap follows the moving letter even when it is crossing a bill or the +.
            Spacer(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() },
                indication = null, role = Role.Button, onClickLabel = "唤醒账本",
                onClick = if (returning) onWake else onHudInteract))
        }
    }
}

@Composable
private fun EnvelopeOverlay(flight: Flight, wind: LavenderWind, widthDp: Float, modifier: Modifier) {
    val letter = lavenderBitmap(R.drawable.lavender_envelope) ?: return
    if (flight.phase == EnvelopePhase.AWAKE) return
    Image(letter, contentDescription = null, modifier = modifier
        .size(widthDp.dp, (widthDp * 0.75f).dp)
        .graphicsLayer {
            val pose = flight.pose()
            translationX = pose.centerXPx - size.width / 2f
            translationY = pose.centerYPx - size.height / 2f
            rotationZ = pose.rotationZDeg
            if (flight.phase == EnvelopePhase.RESTING) {
                val sway = wind.sympathy(flight.clock.ambientTimeSec)
                translationY -= sway.liftDp * density
                rotationZ += sway.rollDeg
            }
            rotationX = pose.rotationXDeg
            scaleX = pose.scale
            scaleY = pose.scale
            alpha = pose.alpha
            cameraDistance = 12f * density
        }
        .drawWithCache {
            val r = size.width * 0.56f
            val at = Offset(size.width * 0.51f, size.height * 0.96f)
            val shadow = Brush.radialGradient(listOf(Color(0xFF50316C), Color.Transparent), at, r)
            onDrawBehind {
                scale(1f, 0.24f, at) { drawCircle(shadow, r, at, alpha = flight.pose().shadowAlpha) }
            }
        })
}

@Composable
private fun BoxScope.BalancePocket(
    flight: Flight, petals: State<Float>, total: Double, initial: Double, net: Double,
    onClick: () -> Unit, center: Offset, compact: Boolean, widthDp: Float
) {
    val resting = flight.phase == EnvelopePhase.RESTING
    val target = if (resting) 112.dp else minOf(170.dp, (widthDp * 0.48f).dp)
    val show by remember(flight) { derivedStateOf { flight.balance() > 0.01f } }
    val height = if (compact) 62.dp else 78.dp
    Box(
        Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset { IntOffset((center.x - target.toPx() * 0.5f).roundToInt(),
            (center.y - height.toPx() * 0.5f).roundToInt()) }.size(target, height)
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button,
                enabled = resting || flight.phase == EnvelopePhase.AWAKE,
                onClickLabel = if (resting) "唤醒账本" else "设置期初余额", onClick = onClick)
            .semantics { if (resting) contentDescription = "点击唤醒账本" },
        contentAlignment = Alignment.Center
    ) {
        if (show) {
            val amount = remember(total) { cny(total) }
            val caption = remember(initial, net) {
                if (initial == 0.0) "点击设期初" else "净额 ${cny(net, signed = true)}"
            }
            Column(Modifier.graphicsLayer {
                alpha = flight.balance()
                scaleX = (0.94f + 0.06f * alpha) * (1f - petals.value * if (compact) 0.25f else 0.15f)
                scaleY = scaleX
                translationY = (1f - alpha) * 6.dp.toPx()
            }.skyHalo(), horizontalAlignment = Alignment.CenterHorizontally) {
                FittedLine("总余额", SkyText.copy(fontSize = 12.sp, letterSpacing = 3.sp,
                    fontWeight = FontWeight.Medium), Modifier.height(if (compact) 15.dp else 19.dp))
                FittedLine(amount, SkyText.copy(fontSize = 29.sp, fontWeight = FontWeight.Medium),
                    Modifier.fillMaxWidth().height(if (compact) 28.dp else 35.dp))
                FittedLine(caption, SkyText.copy(fontSize = 11.sp, letterSpacing = 1.2.sp),
                    Modifier.height(if (compact) 15.dp else 18.dp))
            }
        }
    }
}

private fun Modifier.skyHalo() = drawWithCache {
    val radius = size.width * 0.64f
    if (radius <= 0f) return@drawWithCache onDrawBehind {}
    val halo = Brush.radialGradient(listOf(Color(0x80F9FCFF), Color.Transparent), radius = radius)
    onDrawBehind { scale(1f, (size.height / size.width).coerceAtLeast(0.5f)) { drawCircle(halo, radius) } }
}

@Composable
private fun LavenderControls(
    dateCaption: String, yearMonth: String, isCurrentMonth: Boolean, pendingCount: Int,
    clock: GalaxyFlowClock, isActive: Boolean, onPrevious: () -> Unit, onNext: () -> Unit,
    onOpenMonth: () -> Unit, onSearch: () -> Unit, onExport: () -> Unit, onOpenSkins: () -> Unit,
    onHudInteract: () -> Unit
) {
    var more by remember(isActive) { mutableStateOf(false) }
    fun interact(action: () -> Unit) {
        onHudInteract()
        action()
    }
    Row(Modifier.statusBarsPadding().fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                FittedLine(dateCaption, SkyText.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    letterSpacing = 1.5.sp), Modifier.height(17.dp).skyHalo())
                if (pendingCount > 0) {
                    Canvas(Modifier.padding(start = 8.dp).size(6.dp)
                        .semantics { contentDescription = "$pendingCount 笔待处理" }) {
                        drawCircle(Color.White, size.width * 0.78f,
                            alpha = 0.7f + 0.28f * cos(clock.ambientTimeSec * PI.toFloat()))
                        drawCircle(Color(0xFF963B80))
                    }
                }
            }
            val month = yearMonth.substringAfter('-').trimStart('0')
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ interact(onPrevious) }, Modifier.size(38.dp)) {
                    Icon(Icons.Outlined.ChevronLeft, "上一月", Modifier.skyHalo(), tint = Plum)
                }
                FittedLine("${yearMonth.substringBefore('-')}年${month}月",
                    SkyText.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp),
                    Modifier.weight(1f, fill = false).height(38.dp).skyHalo()
                        .clickable(onClickLabel = "打开日历") { interact(onOpenMonth) })
                IconButton({ interact(onNext) }, Modifier.size(38.dp), enabled = !isCurrentMonth) {
                    Icon(Icons.Outlined.ChevronRight, "下一月", Modifier.skyHalo(),
                        tint = if (isCurrentMonth) Plum.copy(alpha = 0.42f) else Plum)
                }
            }
        }
        IconButton({ interact(onSearch) }) {
            Icon(Icons.Outlined.Search, "搜索", Modifier.skyHalo(), tint = Plum)
        }
        Box {
            IconButton({ interact { more = true } }) {
                Icon(Icons.Outlined.MoreVert, "更多", Modifier.skyHalo(), tint = Plum)
            }
            if (isActive) DropdownMenu(expanded = more, onDismissRequest = { interact { more = false } },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                containerColor = Color(0xFFFCF9FF)) {
                DropdownMenuItem(text = { Text("切换皮肤", color = Plum) },
                    leadingIcon = { Icon(Icons.Outlined.Palette, null, tint = Color(0xFF7049C7)) },
                    onClick = { more = false; interact(onOpenSkins) })
                DropdownMenuItem(text = { Text("导出CSV", color = Plum) },
                    leadingIcon = { Icon(Icons.Outlined.FileDownload, null, tint = Color(0xFF7049C7)) },
                    onClick = { more = false; interact(onExport) })
            }
        }
    }
}

private data class GardenMetric(
    val label: String, val amount: String, val detail: String? = null, val action: (() -> Unit)? = null
)

@Composable
private fun PetalRibbon(
    motion: OrbitMotion, clock: GalaxyFlowClock, reveal: State<Float>, metrics: List<GardenMetric>,
    origin: Offset, radiusY: Float, compact: Boolean, onHudInteract: () -> Unit
) {
    val visible by remember(reveal) { derivedStateOf { reveal.value > 0.02f } }
    if (!visible) return
    val density = LocalDensity.current.density
    val badgeWidth = minOf(90f, origin.x * 0.50f / density)
    val rx = minOf(194f * density, origin.x - (badgeWidth * 0.51f + 4f) * density)
    val focused = motion.focused
    Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        Canvas(Modifier.fillMaxSize()) {
            val seconds = clock.ambientTimeSec
            val degrees = motion.degrees
            val p = reveal.value
            val growth = 0.74f + p * 0.26f
            for (i in 0 until 94) {
                val swirl = LavenderWindMath.petalSwirl(i, 94, degrees, p, seconds)
                val a = swirl.angle
                val ribbon = growth + 0.085f * sin(i * 2.3f + 4f * a)
                val at = origin + Offset(sin(a) * rx, cos(a) * radiusY) * ribbon
                if (i % 3 == 0) {
                    val tint = if (i % 2 == 0) Color(0xFFFFDCF7) else Color(0xFFD6B9FF)
                    val r = density * (2.4f + 1.8f * sin(a * 2f + i))
                    rotate(-a * 180f / PI.toFloat() + 18f * sin(a + i), at) {
                        drawOval(tint, at - Offset(r, 0.43f * r), Size(2f * r, 0.86f * r), swirl.alpha)
                        drawLine(Color.White, at - Offset(r * 0.7f, 0f), at, density * 0.52f, alpha = swirl.alpha)
                    }
                } else {
                    val r = density * (0.85f + 0.44f * cos(i + 3f * a))
                    drawCircle(Color(0xFFFFECB9), r * 3.2f, at, alpha = 0.20f * swirl.alpha)
                    drawCircle(Color(0xFFFFFDF0), r, at, alpha = swirl.alpha)
                }
            }
        }
        metrics.forEachIndexed { i, metric ->
            val focus = i == focused
            Column(Modifier.width(badgeWidth.dp).height(if (compact) 44.dp else 52.dp)
                .graphicsLayer {
                    val p = reveal.value
                    val node = OrbitMath.computeOrbitNode(i, metrics.size,
                        motion.degrees + (1f - p) * 32f, origin.x, origin.y, rx, radiusY)
                    translationX = node.x - size.width * 0.5f
                    translationY = node.y - size.height * 0.5f
                    scaleX = (0.78f + 0.22f * node.depth) * (0.76f + 0.24f * p)
                    scaleY = scaleX
                    alpha = p * (0.83f + 0.17f * node.depth)
                }
                .skyHalo()
                .semantics { selected = focus }
                .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button,
                    onClickLabel = when {
                        !focus -> "移到前方"
                        i == 3 && metric.action != null -> "待关联退款"
                        i == 4 -> "打开日历"
                        else -> "聚焦"
                    }) {
                    onHudInteract()
                    motion.select(i, metric.action)
                },
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val pending = i == 3 && metric.action != null
                FittedLine(metric.label + if (pending) " •" else "",
                    SkyText.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        letterSpacing = 0.6.sp), Modifier.height(15.dp))
                FittedLine(metric.amount, SkyText.copy(fontSize = 15.sp,
                    fontWeight = if (focus) FontWeight.Bold else FontWeight.Medium), Modifier.height(18.dp))
                metric.detail?.let {
                    FittedLine(it, SkyText.copy(fontSize = 10.sp), Modifier.height(12.dp))
                }
                Canvas(Modifier.size(44.dp, 5.dp)) {
                    if (focus) {
                        val length = size.width * 0.32f
                        for (side in listOf(-1f, 1f)) {
                            val at = center + Offset(length * 0.57f * side, 0f)
                            rotate(-side * 9f, at) {
                                drawOval(Color(0xFFFFE4FA), at - Offset(length * 0.5f, density * 1.5f),
                                    Size(length, density * 3f))
                                drawOval(Color(0xFFA574D8), at - Offset(length * 0.5f, 0f),
                                    Size(length, density * 1.4f))
                            }
                        }
                        drawCircle(Color(0xFFFFF4C5), 1.7.dp.toPx())
                    }
                }
            }
        }
    }
}
