package com.smartledger.ui.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartledger.ui.components.PhotoPicker
import com.smartledger.ui.components.rememberPhotoPicker
import com.smartledger.ui.theme.CustomPhotoStore
import com.smartledger.ui.theme.SkinManager
import com.smartledger.ui.theme.SmartLedgerColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val photoTextShadow = Shadow(Color(0xD9080A12), Offset(0f, 2f), blurRadius = 10f)
private val photoText = CosmicPalette.TabularStyle.copy(color = Color.White, shadow = photoTextShadow)
private val fallback = Brush.verticalGradient(listOf(Color(0xFF39435B), Color(0xFF10131A)))
private val scrim = Brush.verticalGradient(
    0f to Color(0x7A0A0D14), 0.24f to Color.Transparent,
    0.34f to Color.Transparent, 0.58f to Color(0x5A0A0D14), 1f to Color(0x96090B12)
)

@Composable
internal fun CustomPhotoStage(
    motion: OrbitMotion,
    clock: GalaxyFlowClock,
    isActive: Boolean,
    bottomBarPadding: Dp,
    dateCaption: String,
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
    onBalance: () -> Unit,
    onRefunds: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onOpenMonth: () -> Unit,
    onSearch: () -> Unit,
    onExport: () -> Unit,
    onOpenSkins: () -> Unit,
    stream: @Composable (Modifier, () -> Float, (() -> Float)?) -> Unit
) {
    val context = LocalContext.current.applicationContext
    // TabHostBox keeps this producer mounted, so switching tabs never starts a new decode.
    val bitmap by produceState<ImageBitmap?>(null, SkinManager.customPhotoVersion.value) {
        value = withContext(Dispatchers.IO) {
            CustomPhotoStore.loadBitmap(context)?.apply { prepareToDraw() }?.asImageBitmap()
        }
    }
    val picker = rememberPhotoPicker()
    OrbitAutoHide(motion)
    val metrics = remember(monthExpense, monthIncome, todayExpense, refundedTotal, pendingRefundCount,
        isCurrentMonth, onRefunds, onOpenMonth) {
        listOf(
            PhotoMetric(if (isCurrentMonth) "本月净支出" else "当月净支出", cny(monthExpense)),
            PhotoMetric(if (isCurrentMonth) "本月收入" else "当月收入", cny(monthIncome)),
            PhotoMetric("今日支出", cny(todayExpense)),
            PhotoMetric(if (pendingRefundCount > 0) "退款冲减 ·" else "退款冲减", cny(refundedTotal),
                if (pendingRefundCount > 0) onRefunds else null, "待关联退款"),
            PhotoMetric("月度结余", cny(monthIncome - monthExpense), onOpenMonth, "打开日历")
        )
    }
    val amount = remember(totalBalance) { cny(totalBalance) }
    val hint = remember(initialBalance, cumulativeNet) {
        if (initialBalance == 0.0) "点击设期初" else "净额 ${cny(cumulativeNet, signed = true)}"
    }
    val density = LocalDensity.current.density
    val summary: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.statusBarsPadding().orbitGestures(motion, clock, density,
            onHudInteract = {}, onStageEmptyTap = motion::hideOrbs),
            horizontalAlignment = Alignment.CenterHorizontally) {
            CustomPhotoControls(dateCaption, yearMonth, isCurrentMonth, isActive, picker,
                onPrevious, onNext, onOpenMonth, onSearch, onExport, onOpenSkins)
            PhotoBalance(motion, isActive, amount, hint, metrics, onBalance,
                Modifier.weight(1f).widthIn(max = 520.dp).fillMaxWidth())
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val photo = bitmap
        if (photo == null) Spacer(Modifier.matchParentSize().background(fallback))
        else Image(photo, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        Spacer(Modifier.matchParentSize().background(scrim))
        val safe = Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        if (maxHeight < 480.dp && maxWidth > maxHeight) {
            Spacer(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0.34f to Color.Transparent, 0.58f to Color(0x570A0D14))))
            Row(safe) {
                summary(Modifier.weight(0.47f).fillMaxHeight().padding(bottom = bottomBarPadding))
                stream(Modifier.weight(0.53f).fillMaxHeight().statusBarsPadding(), { 1f }, null)
            }
        } else {
            Column(safe) {
                summary(Modifier.weight(0.47f).fillMaxWidth())
                stream(Modifier.weight(0.53f).fillMaxWidth(), { 1f }, null)
            }
        }
    }
}

// On short displays the month arrows can sit below the top scrim, over a bright part of the photo.
private fun Modifier.photoIconShadow() = drawWithCache {
    val radius = size.minDimension.coerceAtLeast(1f) * 0.92f
    val shade = Brush.radialGradient(listOf(Color(0x99080B14), Color.Transparent), radius = radius)
    onDrawBehind { drawCircle(shade, radius) }
}

@Composable
private fun CustomPhotoControls(
    dateCaption: String, yearMonth: String, isCurrentMonth: Boolean, isActive: Boolean,
    picker: PhotoPicker, onPrevious: () -> Unit, onNext: () -> Unit, onOpenMonth: () -> Unit,
    onSearch: () -> Unit, onExport: () -> Unit, onOpenSkins: () -> Unit
) {
    var more by remember(isActive) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            FittedLine(dateCaption, photoText.copy(fontSize = 12.sp, letterSpacing = 1.4.sp),
                Modifier.padding(start = 12.dp).height(17.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onPrevious, Modifier.size(38.dp)) {
                    Icon(Icons.Outlined.ChevronLeft, "上一月", Modifier.photoIconShadow(), tint = Color.White)
                }
                val month = yearMonth.substringAfter('-').trimStart('0')
                FittedLine("${yearMonth.substringBefore('-')}年${month}月",
                    photoText.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp),
                    Modifier.weight(1f, fill = false).height(38.dp)
                        .clickable(onClickLabel = "打开日历", onClick = onOpenMonth))
                IconButton(onNext, Modifier.size(38.dp), enabled = !isCurrentMonth) {
                    Icon(Icons.Outlined.ChevronRight, "下一月", Modifier.photoIconShadow(),
                        tint = if (isCurrentMonth) Color.White.copy(alpha = 0.45f) else Color.White)
                }
            }
        }
        IconButton(onSearch) { Icon(Icons.Outlined.Search, "搜索", Modifier.photoIconShadow(), tint = Color.White) }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (picker.importing && isActive) {
                CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
            } else IconButton({ more = true }, enabled = !picker.busy) {
                Icon(Icons.Outlined.MoreVert, "更多", Modifier.photoIconShadow(), tint = Color.White)
            }
            if (isActive) DropdownMenu(expanded = more, onDismissRequest = { more = false },
                shape = RoundedCornerShape(16.dp), containerColor = SmartLedgerColors.surface) {
                DropdownMenuItem(text = { Text("切换皮肤", color = SmartLedgerColors.fg) },
                    leadingIcon = { Icon(Icons.Outlined.Palette, null, tint = SmartLedgerColors.accent) },
                    onClick = { more = false; onOpenSkins() })
                DropdownMenuItem(text = { Text("更换背景图", color = SmartLedgerColors.fg) },
                    leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, null, tint = SmartLedgerColors.accent) },
                    onClick = { more = false; picker.launch() })
                DropdownMenuItem(text = { Text("导出CSV", color = SmartLedgerColors.fg) },
                    leadingIcon = { Icon(Icons.Outlined.FileDownload, null, tint = SmartLedgerColors.accent) },
                    onClick = { more = false; onExport() })
            }
        }
    }
}

private data class PhotoMetric(
    val label: String, val amount: String, val action: (() -> Unit)? = null, val actionLabel: String? = null
)

@Composable
private fun PhotoBalance(
    motion: OrbitMotion, isActive: Boolean, amount: String, hint: String,
    metrics: List<PhotoMetric>, onBalance: () -> Unit, modifier: Modifier
) {
    val visible = motion.orbsVisible
    val reveal = if (!isActive) rememberUpdatedState(0f) else animateFloatAsState(
        if (visible) 1f else 0f, tween(if (visible) 260 else 200), label = "photo metrics")
    val showMetrics by remember(reveal) { derivedStateOf { reveal.value > 0.02f } }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // Reserve a separate center pocket even on short landscape displays.
        val pocketHeight = minOf(90.dp, maxHeight * 0.42f)
        val pocketWidth = if (showMetrics) maxWidth * 0.46f else maxWidth * 0.78f
        Column(Modifier.size(pocketWidth, pocketHeight)
            .drawWithCache {
                val radius = size.width.coerceAtLeast(1f) * 0.64f
                val haze = Brush.radialGradient(listOf(Color(0x54060A13), Color.Transparent), radius = radius)
                onDrawBehind { scale(1f, size.height / radius) { drawCircle(haze, radius) } }
            }
            .clickable(remember { MutableInteractionSource() }, indication = null,
                role = Role.Button, onClickLabel = "设置期初余额", onClick = onBalance),
            horizontalAlignment = Alignment.CenterHorizontally) {
            FittedLine("总余额", photoText.copy(fontSize = 13.sp, letterSpacing = 3.sp),
                Modifier.weight(0.24f))
            FittedLine(amount, photoText.copy(fontSize = 36.sp, fontWeight = FontWeight.Medium),
                Modifier.weight(0.52f))
            FittedLine(hint, photoText.copy(fontSize = 12.sp, letterSpacing = 1.sp),
                Modifier.weight(0.24f))
        }
        if (showMetrics) {
            val cx = constraints.maxWidth * 0.5f
            val cy = constraints.maxHeight * 0.5f
            val badgeWidth = minOf(100.dp, maxWidth * 0.235f)
            val badgeHeight = minOf(52.dp, maxHeight * 0.27f)
            val focused = motion.focused
            metrics.forEachIndexed { index, metric ->
                val focus = focused == index
                Column(Modifier.align(AbsoluteAlignment.TopLeft).size(badgeWidth, badgeHeight)
                    .graphicsLayer {
                        val node = OrbitMath.computeOrbitNode(index, metrics.size, motion.degrees, cx, cy, cx, cy)
                        val halfW = size.width * 0.5f
                        val halfH = size.height * 0.5f
                        translationX = OrbitMath.badgeCoordinate(node.x, cx, cx, halfW, 3.dp.toPx()) - halfW
                        translationY = OrbitMath.badgeCoordinate(node.y, cy, cy, halfH, 2.dp.toPx()) - halfH
                        scaleX = 0.88f + node.depth * 0.12f
                        scaleY = scaleX
                        alpha = reveal.value * (0.84f + node.depth * 0.16f)
                    }
                    .semantics { selected = focus }
                    .clickable(remember { MutableInteractionSource() }, indication = null,
                        role = Role.Button, onClickLabel = if (focus && metric.action != null) metric.actionLabel else "聚焦",
                        onClick = { motion.select(index, metric.action) }),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    FittedLine(metric.label, photoText.copy(fontSize = 12.sp, letterSpacing = 0.7.sp),
                        Modifier.weight(0.42f))
                    FittedLine(metric.amount, photoText.copy(fontSize = 16.sp,
                        fontWeight = if (focus) FontWeight.SemiBold else FontWeight.Normal),
                        Modifier.weight(0.58f))
                    Spacer(Modifier.height(2.dp).width(46.dp).background(Brush.horizontalGradient(
                        listOf(Color.Transparent, if (focus) Color.White else Color.Transparent, Color.Transparent)
                    ), CircleShape))
                }
            }
        }
    }
}
