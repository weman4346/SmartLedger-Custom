package com.smartledger.ui.home

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.DedupHelper
import com.smartledger.ui.category.CategoryIcons
import com.smartledger.ui.home.CosmicPalette as P
import com.smartledger.ui.theme.HomeSkin
import com.smartledger.util.DateUtil
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal fun monthAndDay(date: String): String {
    val month = date.substringAfter('-').substringBefore('-').trimStart('0')
    val day = date.substringAfterLast('-').trimStart('0')
    return "${month}月${day}日"
}

/** Use only consumed distance, so overscroll cannot rotate the sky or category icons. */
@Stable
internal class OrbitScroll(
    private val distanceDp: MutableDoubleState,
    private val density: Float,
    private val clock: GalaxyFlowClock? = null,
    val degrees: State<Float> = scrollPhase(distanceDp),
    private val onVerticalScrollStart: () -> Unit = {}
) : NestedScrollConnection {
    val pixels get() = (distanceDp.doubleValue * density).toFloat()

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        val delta = abs(consumed.y)
        if (delta > 0.5f) onVerticalScrollStart()
        clock?.impulse(delta, density)
        distanceDp.doubleValue -= consumed.y.toDouble() / density
        return Offset.Zero
    }
}

private fun scrollPhase(distanceDp: MutableDoubleState) = derivedStateOf {
    OrbitMath.scrollOrbitDegrees(distanceDp.doubleValue.toFloat(), density = 1f)
}

@Composable
internal fun rememberOrbitControls(month: String, clock: GalaxyFlowClock): Pair<OrbitScroll, OrbitMotion> {
    val density = LocalDensity.current.density
    val distance = rememberSaveable(month) { mutableDoubleStateOf(0.0) }
    val degrees = remember(distance) { scrollPhase(distance) }
    val motion = rememberOrbitMotion(degrees)
    return remember(distance, density, clock, motion) {
        OrbitScroll(distance, density, clock, degrees, onVerticalScrollStart = motion::hideOrbs) to motion
    }
}

@Composable
internal fun TransactionStream(
    state: LazyListState,
    scroll: OrbitScroll,
    title: String,
    clock: GalaxyFlowClock,
    hudReveal: () -> Float,
    onInteract: () -> Unit,
    bottomBarPadding: Dp,
    transactions: List<Transaction>,
    categories: List<Category>,
    pendingRefunds: Int,
    pendingCount: Int,
    onRefunds: () -> Unit,
    onPending: () -> Unit,
    onEdit: (Transaction) -> Unit,
    onActions: (Transaction) -> Unit,
    onRecord: () -> Unit,
    modifier: Modifier = Modifier,
    skin: HomeSkin = HomeSkin.GALAXY,
    wipeEdgeYPx: (() -> Float)? = null
) {
    val mounted by remember(hudReveal) { derivedStateOf { hudReveal() >= 0.02f } }
    if (!mounted) {
        // Preserve the stage's weight in both orientations without any list or button hit targets.
        Spacer(modifier)
        return
    }
    val ink = when (skin) {
        HomeSkin.GALAXY -> galaxyInk
        HomeSkin.LAVENDER_CASTLE -> gardenInk
        HomeSkin.CUSTOM_PHOTO -> photoInk
    }
    val byDate = remember(transactions) { transactions.groupBy { DateUtil.formatDate(it.transactionTime) } }
    val byId = remember(categories) { categories.associateBy { it.id } }
    BoxWithConstraints(modifier.graphicsLayer {
        val r = hudReveal()
        alpha = r
        translationY = (1f - r) * 44.dp.toPx()
    }.observeHudTouches(onInteract)) {
        // The live sky extends beneath navigation. The reading band ends above it.
        val viewport = (maxHeight - bottomBarPadding).coerceAtLeast(1.dp)
        val feather = 88.dp
        val tail = if (transactions.isEmpty()) 104.dp else
            maxOf(104.dp, viewport * (1f - OrbitMath.FOCAL_FRACTION) - 32.dp)
        // The photo list uses a normal clipped viewport, without the offscreen fade or wipe mask.
        val list = Modifier.fillMaxSize().nestedScroll(scroll)
        val readingArea = if (ink.photo) list.padding(bottom = bottomBarPadding) else
            list
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    val h = viewport.toPx()
                    val fade = minOf(24.dp.toPx(), h * 0.45f) / h
                    val mask = Brush.verticalGradient(
                        0f to Color.Transparent,
                        fade * 0.25f to Color.White.copy(alpha = 0.15625f),
                        fade * 0.75f to Color.White.copy(alpha = 0.84375f),
                        fade to Color.White, (1f - fade) to Color.White,
                        (1f - fade * 0.75f) to Color.White.copy(alpha = 0.84375f),
                        (1f - fade * 0.25f) to Color.White.copy(alpha = 0.15625f),
                        1f to Color.Transparent, endY = h
                    )
                    val half = feather.toPx() / 2f
                    val wipe = if (wipeEdgeYPx == null) null else Brush.verticalGradient(
                        0f to Color.White,
                        0.25f to Color.White.copy(alpha = 0.84375f),
                        0.5f to Color.White.copy(alpha = 0.5f),
                        0.75f to Color.White.copy(alpha = 0.15625f),
                        1f to Color.Transparent, startY = -half, endY = half
                    )
                    onDrawWithContent {
                        drawContent()
                        drawRect(mask, blendMode = BlendMode.DstIn)
                        val edge = wipeEdgeYPx?.invoke()
                        if (wipe != null && edge != null && edge.isFinite()) {
                            // Move the cached brush, keeping its destination over the entire viewport.
                            translate(top = edge) {
                                drawRect(wipe, topLeft = Offset(0f, -edge), size = size,
                                    blendMode = BlendMode.DstIn)
                            }
                        }
                    }
                }
        LazyColumn(
            state = state,
            modifier = readingArea,
            contentPadding = if (ink.photo) PaddingValues(top = 12.dp, bottom = 92.dp)
                else PaddingValues(top = 30.dp, bottom = tail + bottomBarPadding)
        ) {
            if (pendingRefunds > 0) {
                item(key = "refunds") {
                    AlertBanner("待关联退款 ($pendingRefunds)", "选择原账单",
                        Icons.AutoMirrored.Outlined.Undo, ink.amethyst, ink) { onInteract(); onRefunds() }
                }
            }
            if (pendingCount > 0) {
                item(key = "pending") {
                    AlertBanner("$pendingCount 笔账单待确认", null,
                        Icons.AutoMirrored.Outlined.FactCheck, ink.warning, ink) { onInteract(); onPending() }
                }
            }
            item(key = "summary") {
                Row(Modifier.padding(horizontal = 20.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(title, color = ink.primary, fontWeight = FontWeight.Light, letterSpacing = 2.4.sp,
                        style = MaterialTheme.typography.titleLarge.copy(shadow = ink.shadow))
                    Text("${transactions.size} 笔", style = ink.text.copy(color = ink.accent.copy(alpha = 0.85f),
                        fontSize = 13.sp, fontWeight = FontWeight.Light, letterSpacing = 1.4.sp))
                    Starlight(ink, Modifier.weight(1f))
                }
            }
            if (transactions.isEmpty()) item(key = "empty") { EmptyStateCard(ink) }
            var nextIndex = 0
            byDate.forEach { (date, rows) ->
                val start = nextIndex
                nextIndex += rows.size
                item(key = "date-$date", contentType = "date_header") { DateHeader(date, rows, ink) }
                itemsIndexed(rows, key = { _, row -> row.id }, contentType = { _, _ -> "transaction" }) { i, row ->
                    TransactionItem(row, byId[row.categoryId], state, scroll.degrees, start + i, bottomBarPadding, ink,
                        onClick = { onInteract(); onEdit(row) }, onLongClick = { onInteract(); onActions(row) })
                }
            }
        }
        val button = Modifier.align(Alignment.BottomEnd)
            .padding(end = 20.dp, bottom = bottomBarPadding + 18.dp)
        val fadedButton = if (wipeEdgeYPx == null) button else button.graphicsLayer {
            alpha = recordButtonWipeAlpha(viewport.toPx() - 45.dp.toPx(), wipeEdgeYPx(), feather.toPx())
        }
        RecordButton(clock, { onInteract(); onRecord() }, fadedButton, ink)
    }
}

private class StreamInk(
    val primary: Color, val secondary: Color, val income: Color, val expense: Color,
    val accent: Color, val warning: Color, val shadow: Shadow, val hairline: Brush,
    val empty: String, val amethyst: Color = secondary, val ice: Color = secondary,
    val garden: Boolean = false, val photo: Boolean = false
) {
    val text = P.TabularStyle.copy(shadow = shadow)
    val metadataStyle = text.copy(fontSize = 11.sp, lineHeight = 14.sp,
        fontWeight = FontWeight.Light, letterSpacing = 0.6.sp)
}

private val galaxyInk = StreamInk(
    primary = P.TextPrimary, secondary = P.TextSecondary, income = P.IncomeEmerald, expense = P.ExpenseCoral,
    accent = P.SunGold, amethyst = P.AmethystCore, warning = P.WarningAmber, ice = P.IceCore,
    shadow = P.TextShadow, empty = "星空静谧 · 暂无交易记录",
    hairline = Brush.horizontalGradient(listOf(
        Color.Transparent, Color.White.copy(alpha = 0.10f), P.SunGold.copy(alpha = 0.12f), Color.Transparent
    ))
)
private val gardenInk = StreamInk(
    garden = true, primary = Color(0xFFFFFDFB), secondary = Color(0xFFEAE2FF),
    income = Color(0xFF8FF2C6), expense = Color(0xFFFFB0BE),
    accent = Color(0xFFFFE8FA), warning = Color(0xFFFFEDBE),
    shadow = Shadow(Color(0xDD211044), Offset(0f, 1.5f), 8f), empty = "花海静谧 · 暂无交易记录",
    hairline = Brush.horizontalGradient(listOf(
        Color.Transparent, Color(0x4FFFFAF0), Color(0x55EAD8FF), Color.Transparent
    ))
)
private val photoInk = StreamInk(
    photo = true, primary = Color.White, secondary = Color(0xFFE6ECF5),
    income = Color(0xFF7EEFC0), expense = Color(0xFFFFA2B0),
    accent = Color.White, warning = Color(0xFFFFE8B2),
    shadow = photoTextShadow, empty = "暂无交易记录",
    hairline = Brush.horizontalGradient(listOf(Color.Transparent, Color(0x54FFFFFF), Color.Transparent))
)

private fun Modifier.starlightDivider(ink: StreamInk) = drawWithCache {
    val stroke = 0.5.dp.toPx()
    val start = Offset(0f, size.height - stroke / 2f)
    val end = Offset(size.width, start.y)
    onDrawBehind { drawLine(ink.hairline, start, end, stroke) }
}

@Composable
private fun Starlight(ink: StreamInk, modifier: Modifier) {
    Spacer(modifier.height(0.5.dp).background(ink.hairline))
}

@Composable
private fun AlertBanner(
    title: String, hint: String?, icon: ImageVector, tint: Color, ink: StreamInk, onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp)
            .starlightDivider(ink).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CategoryOrb(icon, tint, null)
        Text(title, Modifier.weight(1f).padding(horizontal = 9.dp), style = ink.text,
            color = tint, fontSize = 14.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.6.sp)
        if (hint != null) Text(hint, color = ink.secondary, fontSize = 12.sp, style = ink.text)
        Icon(Icons.Outlined.ChevronRight, null, tint = ink.accent, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun DateHeader(date: String, rows: List<Transaction>, ink: StreamInk) {
    val net = remember(rows) { rows.sumOf { if (it.type == "income") it.netAmount else -it.netAmount } }
    Row(
        Modifier.fillMaxWidth().padding(start = 21.dp, end = 21.dp, top = 11.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.size(5.dp).drawWithCache {
            val glow = Brush.radialGradient(listOf(ink.accent, Color.Transparent), radius = 7.dp.toPx())
            onDrawBehind {
                drawCircle(glow, 7.dp.toPx(), alpha = 0.50f)
                drawCircle(ink.accent)
            }
        })
        val dateStyle = ink.text.copy(color = ink.secondary, fontSize = 12.sp,
            fontWeight = FontWeight.Light, letterSpacing = 1.6.sp)
        Text(monthAndDay(date), Modifier.padding(start = 8.dp), style = dateStyle)
        Starlight(ink, Modifier.weight(1f).padding(horizontal = 8.dp))
        Text(remember(net) { "净额 ${cny(net, signed = true)}" }, style = dateStyle)
    }
}

@Composable
private fun EmptyStateCard(ink: StreamInk) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp)
            .starlightDivider(ink).padding(horizontal = 4.dp, vertical = 22.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CategoryOrb(Icons.Outlined.AutoAwesome, ink.accent, null)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(ink.empty, color = ink.primary, fontWeight = FontWeight.Medium, style = ink.text)
            Spacer(Modifier.height(6.dp))
            Text("自动记账运行中，或点击右下角记一笔", color = ink.secondary, fontSize = 12.sp, style = ink.text)
        }
    }
}

private fun Modifier.orbitalWheel(state: LazyListState, id: Long, bottomBarPadding: Dp) = graphicsLayer {
    val info = state.layoutInfo
    val visible = info.visibleItemsInfo
    // Use the lazy layout's untransformed bounds.
    for (i in visible.indices) {
        val item = visible[i]
        if (item.key == id) {
            val transform = OrbitMath.orbitalWheelTransform(
                item.offset - info.viewportStartOffset + size.height * 0.5f,
                (info.viewportEndOffset - info.viewportStartOffset).toFloat() - bottomBarPadding.toPx(), density
            )
            scaleX = transform.scale
            scaleY = transform.scale
            alpha = transform.alpha
            translationX = transform.translationXPx
            cameraDistance = 12f * density
            rotationX = transform.rotationXDeg
            break
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun TransactionItem(
    transaction: Transaction,
    category: Category?,
    state: LazyListState,
    scrollOrbitDeg: State<Float>,
    index: Int,
    bottomBarPadding: Dp,
    ink: StreamInk,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val name = category?.name ?: "其他"
    val income = transaction.type == "income"
    val refunded = !income && transaction.refundedAmount > 0
    val fullRefund = refunded && transaction.netAmount < 0.005
    val amountColor = when {
        fullRefund -> ink.secondary
        income -> ink.income
        else -> ink.expense
    }
    val amount = remember(transaction) {
        cny(if (income) transaction.netAmount else -transaction.netAmount, signed = true)
    }
    val merchant = transaction.merchant?.takeIf { it.isNotBlank() }
    val simulated = remember(transaction.notificationKey) {
        DedupHelper.simulationKey(transaction.notificationKey) != null
    }
    val color = category?.let { Color(it.color) } ?: if (income) P.Emerald else P.Ice
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp)
            .then(if (ink.photo) Modifier else Modifier.orbitalWheel(state, transaction.id, bottomBarPadding))
            .starlightDivider(ink)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick,
                onClickLabel = "编辑账单", onLongClickLabel = "账单操作")
            .padding(horizontal = 5.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val glyph = CategoryIcons.resolve(category?.icon.orEmpty(), name)
        // Galaxy's rotating category glyphs retain their original orientation in RTL.
        val unmirror = !ink.garden && !ink.photo && glyph.autoMirror && LocalLayoutDirection.current == LayoutDirection.Rtl
        CategoryOrb(glyph, color, name, if (ink.photo) Modifier else Modifier.graphicsLayer {
            rotationZ = scrollOrbitDeg.value * 1.3f + index * 24f
            if (unmirror) scaleX = -1f
        })
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(merchant ?: name, Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = ink.primary, fontSize = 15.sp, style = ink.text,
                    fontWeight = FontWeight.Normal, letterSpacing = 0.6.sp)
                Spacer(Modifier.width(6.dp))
                FittedLine(amount, ink.text.copy(color = amountColor, fontWeight = FontWeight.Light,
                    fontSize = 17.sp, letterSpacing = 0.4.sp), Modifier.widthIn(max = 132.dp).heightIn(max = 25.dp))
            }
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(remember(transaction.transactionTime) { DateUtil.formatTime(transaction.transactionTime) },
                    Modifier.padding(vertical = 2.dp), color = ink.secondary,
                    style = ink.metadataStyle)
                if (simulated) Metadata(ink, "模拟 · $name", ink.warning)
                else if (merchant != null) Metadata(ink, name, ink.secondary)
                transaction.paymentMethod?.takeIf { it.isNotBlank() }?.let { Metadata(ink, it, ink.ice) }
                val original = transaction.originalAmount
                if (transaction.currency != "CNY" && original != null) {
                    val label = remember(transaction.currency, original) {
                        val format = if (transaction.currency == "JPY" && original % 1.0 == 0.0) "%,.0f" else "%,.2f"
                        transaction.currency + " " + String.format(Locale.US, format, original)
                    }
                    Metadata(ink, label, ink.accent)
                }
                if (refunded) {
                    if (fullRefund) Metadata(ink, "已全额退款", ink.income)
                    else Metadata(ink, remember(transaction) {
                        "原 ${cny(transaction.amount)} · 已退 ${cny(transaction.refundedAmount)}"
                    }, ink.amethyst)
                }
            }
        }
    }
}

@Composable
private fun Metadata(ink: StreamInk, text: String, color: Color) {
    Text("·  $text", Modifier.padding(vertical = 2.dp), color = color, style = ink.metadataStyle)
}

@Composable
private fun CategoryOrb(icon: ImageVector, color: Color, description: String?, modifier: Modifier = Modifier) {
    Box(
        modifier.size(38.dp).drawWithCache {
            val r = size.minDimension * 0.72f
            val glow = Brush.radialGradient(
                listOf(color.copy(alpha = 0.22f), Color.Transparent), radius = r
            )
            onDrawBehind { drawCircle(glow, r) }
        },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, description, Modifier.size(22.dp), tint = lerp(color, Color.White, 0.72f))
    }
}

@Composable
private fun RecordButton(clock: GalaxyFlowClock, onClick: () -> Unit, modifier: Modifier, ink: StreamInk) {
    val garden = ink.garden
    Spacer(modifier.size(54.dp)
        .semantics { contentDescription = "记一笔" }
        .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
        .drawWithCache {
            val ring = Stroke(1.dp.toPx())
            if (size.minDimension <= ring.width) return@drawWithCache onDrawBehind {}
            val radius = (size.minDimension - ring.width) * 0.5f
            if (ink.photo) {
                val frost = Brush.verticalGradient(listOf(Color(0x55FFFFFF), Color(0x19FFFFFF)))
                val arm = Offset(12.dp.toPx(), 0f)
                val vertical = Offset(0f, arm.x)
                val width = 1.8.dp.toPx()
                return@drawWithCache onDrawBehind {
                    drawCircle(Color(0x800A0D14), radius)
                    drawCircle(frost, radius)
                    drawCircle(Color(0xDEFFFFFF), radius, style = ring)
                    drawLine(Color.White, center - arm, center + arm, width, cap = StrokeCap.Round)
                    drawLine(Color.White, center - vertical, center + vertical, width, cap = StrokeCap.Round)
                }
            }
            val tint = if (garden) Color(0xD2F5DFFF) else lerp(P.SunGold, P.SunTextPrimary, 0.62f).copy(alpha = 0.68f)
            val glow = Brush.radialGradient(listOf(if (garden) Color(0x66512989)
                else P.SunGold.copy(alpha = 0.14f), Color.Transparent), radius = radius)
            val plus = if (garden) Color(0xFFFFFDFB) else P.SunTextPrimary.copy(alpha = 0.90f)
            val stroke = 1.4.dp.toPx()
            val x = Offset(13.dp.toPx(), 0f)
            val y = Offset(0f, x.x)
            onDrawBehind {
                drawCircle(glow, radius)
                drawCircle(tint, radius, style = ring)
                // Whole revolutions per ambient cycle keep the sparks continuous across clock wrap.
                val phase = clock.ambientTimeSec * (OrbitMath.GALAXY_TURN / 240f)
                if (garden) {
                    for (i in 0 until 9) {
                        val angle = phase * (8 + i % 3) + i * 2.399963f
                        val r = radius + density * (2f + 3f * sin(angle * 3f))
                        val at = center + Offset(cos(angle), sin(angle)) * r
                        val petal = Size(5.4f * density, 2.4f * density)
                        rotate(angle * 180f / kotlin.math.PI.toFloat() + 53f, at) {
                            drawOval(if (i % 2 == 0) Color(0xFFFFDBF8) else Color(0xFFDABEFF),
                                at - Offset(petal.width, petal.height) * 0.5f, petal,
                                alpha = 0.7f + 0.25f * sin(angle * 2f))
                        }
                    }
                } else for (i in 0 until 14) {
                    val seed = i * 2.399963f
                    val angle = seed + phase * (8 + i % 5)
                    val distance = radius + density * (2.2f + 2.8f * sin(seed + 3f * angle))
                    val point = center + Offset(cos(angle), sin(angle)) * distance
                    val shimmer = 0.62f + 0.32f * sin(5f * angle + seed)
                    val px = (0.38f + 0.14f * (i % 4)) * density
                    drawCircle(P.SunGold, px * 2.6f, point, alpha = shimmer * 0.16f)
                    drawCircle(P.SunCore, px, point, alpha = shimmer)
                }
                drawLine(plus, center - x, center + x, stroke, cap = StrokeCap.Round)
                drawLine(plus, center - y, center + y, stroke, cap = StrokeCap.Round)
            }
        })
}
