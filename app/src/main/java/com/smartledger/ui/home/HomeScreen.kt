package com.smartledger.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.PendingConfirmStore
import com.smartledger.ui.components.PaymentChannelPicker
import com.smartledger.ui.components.SkinPicker
import com.smartledger.ui.theme.HomeSkin
import com.smartledger.ui.theme.SkinManager
import com.smartledger.ui.theme.alwaysShowBills
import com.smartledger.ui.components.SmartLedgerInputDialog
import com.smartledger.ui.navigation.OnTabResumed
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.DateUtil
import com.smartledger.util.PaymentMethods
import com.smartledger.widget.LedgerWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

@Stable
internal class CosmicHudState {
    var visible by mutableStateOf(false)
        private set
    var lastInteractionSeq by mutableIntStateOf(0)
        private set

    fun wake() {
        visible = true
        touch()
    }

    fun sleep() {
        visible = false
    }

    fun touch() {
        lastInteractionSeq++
    }

    fun onCoreTap(onOpenBalance: () -> Unit) {
        if (!visible) {
            wake()
        } else {
            touch()
            onOpenBalance()
        }
    }

    fun shouldAutoSleep(elapsedMs: Long, pausedByDialogOrScroll: Boolean): Boolean =
        visible && !pausedByDialogOrScroll && elapsedMs >= HUD_AUTO_SLEEP_MS

    fun wakeFlareTarget(flareActive: Boolean): Float = when {
        !visible -> 0f
        flareActive -> 1f
        else -> 0.38f
    }

    companion object {
        const val HUD_AUTO_SLEEP_MS = 20_000L
    }
}

/** Refresh the timer on contact, even if a child consumes the press or cancels the click. */
internal fun Modifier.observeHudTouches(onInteract: () -> Unit) = pointerInput(onInteract) {
    awaitPointerEventScope {
        while (true) {
            val type = awaitPointerEvent(PointerEventPass.Initial).type
            if (type == PointerEventType.Press || type == PointerEventType.Scroll) onInteract()
        }
    }
}

/** Map the actual balance target into the full-bleed background, preserving subpixel translations. */
@Stable
private class SolarGeometry {
    private var root: LayoutCoordinates? = null
    private var sun: LayoutCoordinates? = null
    var center by mutableStateOf(Offset.Unspecified)
        private set
    var radiusPx by mutableFloatStateOf(0f)
        private set

    fun positionRoot(coords: LayoutCoordinates) {
        root = coords
        measure()
    }

    fun positionSun(coords: LayoutCoordinates) {
        sun = coords
        measure()
    }

    private fun measure() {
        val screen = root?.takeIf { it.isAttached } ?: return
        val core = sun?.takeIf { it.isAttached } ?: return
        val half = Offset(core.size.width * 0.5f, core.size.height * 0.5f)
        val middle = screen.localPositionOf(core, half)
        center = middle
        radiusPx = (middle - screen.localPositionOf(core, Offset(0f, half.y))).getDistance()
    }
}

@Composable
private fun HomeSky(
    clock: GalaxyFlowClock,
    bottomBarPadding: Dp,
    isActive: Boolean = true,
    coreBoost: () -> Float,
    stage: @Composable (Modifier, (LayoutCoordinates) -> Unit) -> Unit,
    stream: @Composable (Modifier) -> Unit
) {
    val geometry = remember { SolarGeometry() }
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned(geometry::positionRoot)) {
        val fallback = Offset(constraints.maxWidth * GalaxyRenderConfig.SUN_X,
            constraints.maxHeight * GalaxyRenderConfig.SUN_Y)
        val defaultRadius = with(LocalDensity.current) { GalaxyRenderConfig.SUN_RADIUS_DP.dp.toPx() }
        CosmicStarfield(
            clock = clock,
            isActive = isActive,
            coreBoost = coreBoost,
            sunCenter = { if (geometry.center == Offset.Unspecified) fallback else geometry.center },
            sunRadiusPx = { geometry.radiusPx.takeIf { it > 0f } ?: defaultRadius }
        )
        val safeWidth = Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        if (maxHeight < 480.dp && maxWidth > maxHeight) {
            // Keep the entire short reading viewport usable when the device is sideways.
            Row(safeWidth) {
                stage(Modifier.weight(0.47f).fillMaxHeight().padding(bottom = bottomBarPadding), geometry::positionSun)
                stream(Modifier.weight(0.53f).fillMaxHeight().statusBarsPadding())
            }
        } else {
            Column(safeWidth) {
                stage(Modifier.fillMaxWidth().weight(0.47f), geometry::positionSun)
                stream(Modifier.fillMaxWidth().weight(0.53f))
            }
        }
    }
}

@Composable
fun HomeScreen(
    onNavigateToRecord: () -> Unit = {},
    onNavigateToSearch: () -> Unit = {},
    onNavigateToPending: () -> Unit = {},
    onNavigateToCalendar: (String) -> Unit = {},
    onExport: () -> Unit = {},
    editTransactionId: Long = -1,
    onEditConsumed: () -> Unit = {},
    bottomBarPadding: Dp = 0.dp,
    isActive: Boolean = true,
    viewModel: HomeViewModel = viewModel()
) {
    val todayExpense by viewModel.todayExpense.collectAsState()
    val pendingRefunds by viewModel.pendingRefunds.collectAsState()
    val refundedTotal by viewModel.monthRefundedTotal.collectAsState()
    var showRefunds by remember { mutableStateOf(false) }
    val monthExpense by viewModel.monthExpense.collectAsState()
    val monthIncome by viewModel.monthIncome.collectAsState()
    val totalBalance by viewModel.totalBalance.collectAsState()
    val initialBalance by viewModel.initialBalance.collectAsState()
    val totalIncome by viewModel.totalIncome.collectAsState()
    val totalExpense by viewModel.totalExpense.collectAsState()
    val recentTransactions by viewModel.recentTransactions.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val selectedYearMonth by viewModel.selectedYearMonth.collectAsState()
    val context = LocalContext.current
    val today by viewModel.today.collectAsState()
    val isCurrentMonth = selectedYearMonth == remember(today) { DateUtil.formatMonth(today) }
    val dateCaption = remember(today) {
        monthAndDay(DateUtil.formatDate(today)) + " · " + DateUtil.getDayOfWeek(today)
    }
    var pendingCount by remember { mutableIntStateOf(0) }
    OnTabResumed(isActive) {
        pendingCount = withContext(Dispatchers.IO) {
            viewModel.refreshDateRange()
            LedgerWidgetProvider.refresh(context)
            PendingConfirmStore.list(context).size
        }
    }

    var editingTransaction by remember { mutableStateOf<Transaction?>(null) }
    var showActionMenu by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showCategorySelect by remember { mutableStateOf(false) }
    var showInitialBalanceDialog by remember { mutableStateOf(false) }
    var initialBalanceInput by remember { mutableStateOf("") }
    val skin by SkinManager.skin
    var showSkins by rememberSaveable(isActive) { mutableStateOf(false) }
    val hud = remember { CosmicHudState() }
    val onHudInteract = remember(hud) { { if (hud.visible) hud.touch() } }

    LaunchedEffect(editTransactionId, isActive) {
        if (isActive && editTransactionId > 0) {
            hud.wake()
            val row = viewModel.transactionById(editTransactionId)
            showActionMenu = false
            showDeleteConfirm = false
            showCategorySelect = false
            showInitialBalanceDialog = false
            showRefunds = false
            editingTransaction = row
            showEditDialog = row != null
            if (row == null) android.widget.Toast.makeText(context, "账单已不存在", android.widget.Toast.LENGTH_SHORT).show()
            onEditConsumed()
        }
    }
    LaunchedEffect(pendingRefunds.isEmpty()) {
        if (pendingRefunds.isEmpty()) showRefunds = false
    }
    if (isActive && showRefunds && pendingRefunds.isNotEmpty()) {
        PendingRefundDialog(pendingRefunds, viewModel) { showRefunds = false }
    }

    val listState = key(selectedYearMonth) { rememberLazyListState() }
    val alwaysVisible = skin.alwaysShowBills()
    val clock = rememberGalaxyFlowClock(active = isActive && !alwaysVisible)
    val (scroll, motion) = rememberOrbitControls(selectedYearMonth, clock)
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animateHome = isActive && lifecycleState == Lifecycle.State.RESUMED
    LaunchedEffect(animateHome, motion, listState) {
        if (!animateHome) {
            motion.stop()
            if (listState.isScrollInProgress) listState.stopScroll()
        }
    }
    val openRefunds = { showRefunds = true }
    val dialogOpen = showRefunds || showActionMenu || showEditDialog || showDeleteConfirm ||
        showCategorySelect || showInitialBalanceDialog || showSkins
    if (!alwaysVisible) {
        val window = LocalWindowInfo.current
        LaunchedEffect(hud, listState, motion, dialogOpen, window) {
            // Window focus also covers the overflow popup and the activity's CSV dialog.
            fun paused() = dialogOpen || !window.isWindowFocused || listState.isScrollInProgress || motion.dragging
            snapshotFlow { if (hud.visible && !paused()) hud.lastInteractionSeq else null }
                .collectLatest { seq ->
                    if (seq != null) {
                        delay(CosmicHudState.HUD_AUTO_SLEEP_MS)
                        if (seq == hud.lastInteractionSeq &&
                            hud.shouldAutoSleep(CosmicHudState.HUD_AUTO_SLEEP_MS, paused())
                        ) hud.sleep()
                    }
                }
        }
    }

    val awake = hud.visible
    val openBalance = {
        initialBalanceInput = if (initialBalance == 0.0) "" else CurrencyUtil.toEditableString(initialBalance)
        showInitialBalanceDialog = true
    }
    val bills: @Composable (Modifier, () -> Float, (() -> Float)?) -> Unit = { modifier, reveal, wipe ->
        TransactionStream(
            hudReveal = reveal,
            skin = skin,
            wipeEdgeYPx = wipe,
            onInteract = if (alwaysVisible) motion::hideOrbs else onHudInteract,
            state = listState,
            scroll = scroll,
            clock = clock,
            bottomBarPadding = bottomBarPadding,
            title = if (isCurrentMonth) "最近交易" else "$selectedYearMonth 交易",
            transactions = recentTransactions,
            categories = categories,
            pendingRefunds = pendingRefunds.size,
            pendingCount = pendingCount,
            onRefunds = openRefunds,
            onPending = onNavigateToPending,
            onEdit = {
                editingTransaction = it
                showEditDialog = true
            },
            onActions = {
                editingTransaction = it
                showActionMenu = true
            },
            onRecord = onNavigateToRecord,
            modifier = modifier
        )
    }
    if (alwaysVisible) {
        CustomPhotoStage(
            motion = motion,
            clock = clock,
            isActive = animateHome,
            bottomBarPadding = bottomBarPadding,
            dateCaption = dateCaption,
            yearMonth = selectedYearMonth,
            isCurrentMonth = isCurrentMonth,
            totalBalance = totalBalance,
            initialBalance = initialBalance,
            cumulativeNet = totalIncome - totalExpense,
            monthExpense = monthExpense,
            monthIncome = monthIncome,
            todayExpense = todayExpense,
            refundedTotal = refundedTotal,
            pendingRefundCount = pendingRefunds.size,
            onBalance = openBalance,
            onRefunds = openRefunds,
            onPrevious = viewModel::previousMonth,
            onNext = viewModel::nextMonth,
            onOpenMonth = { onNavigateToCalendar(selectedYearMonth) },
            onSearch = onNavigateToSearch,
            onExport = onExport,
            onOpenSkins = { showSkins = true },
            stream = bills
        )
    } else if (skin == HomeSkin.LAVENDER_CASTLE) {
        LavenderStage(
            motion = motion,
            isActive = animateHome,
            dateCaption = dateCaption,
            clock = clock,
            yearMonth = selectedYearMonth,
            isCurrentMonth = isCurrentMonth,
            totalBalance = totalBalance,
            initialBalance = initialBalance,
            cumulativeNet = totalIncome - totalExpense,
            monthExpense = monthExpense,
            monthIncome = monthIncome,
            todayExpense = todayExpense,
            refundedTotal = refundedTotal,
            pendingRefundCount = pendingRefunds.size,
            pendingNoticeCount = pendingCount + pendingRefunds.size,
            tabActive = isActive,
            awake = awake,
            bottomBarPadding = bottomBarPadding,
            onWake = hud::wake,
            onCoreTap = { hud.onCoreTap(openBalance) },
            onStageEmptyTap = hud::sleep,
            onHudInteract = onHudInteract,
            onRefunds = openRefunds,
            onPrevious = viewModel::previousMonth,
            onNext = viewModel::nextMonth,
            onOpenMonth = { onNavigateToCalendar(selectedYearMonth) },
            onSearch = onNavigateToSearch,
            onExport = onExport,
            onOpenSkins = { showSkins = true },
            stream = bills
        )
    } else {
        // Idle timers can expire behind another tab. Settle their targets without requesting frames.
        val revealTarget = if (awake) 1f else 0f
        val easeOut = remember { CubicBezierEasing(0.16f, 1f, 0.3f, 1f) }
        val balanceReveal = if (!animateHome) rememberUpdatedState(revealTarget) else animateFloatAsState(
            revealTarget,
            if (awake) tween(520, easing = CubicBezierEasing(0.33f, 1f, 0.68f, 1f))
            else tween(680, easing = FastOutSlowInEasing),
            label = "balance reveal"
        )
        val streamReveal = if (!animateHome) rememberUpdatedState(revealTarget) else animateFloatAsState(
            revealTarget,
            if (awake) tween(620, easing = easeOut) else tween(560, easing = FastOutSlowInEasing),
            label = "transaction reveal"
        )
        val coreBoostAnim = remember { Animatable(0f) }
        LaunchedEffect(awake, animateHome) {
            val resting = hud.wakeFlareTarget(false)
            if (coreBoostAnim.value == resting) return@LaunchedEffect
            if (!animateHome) {
                coreBoostAnim.snapTo(resting)
                return@LaunchedEffect
            }
            if (awake) coreBoostAnim.animateTo(hud.wakeFlareTarget(true), tween(280, easing = easeOut))
            coreBoostAnim.animateTo(resting,
                tween(if (awake) 700 else 900, easing = FastOutSlowInEasing))
        }

        HomeSky(clock, bottomBarPadding, isActive = isActive, coreBoost = { coreBoostAnim.value },
            stage = { modifier, onSunPositioned ->
                SolarOrbitStage(
                    motion = motion,
                    isActive = animateHome,
                    dateCaption = dateCaption,
                    clock = clock,
                    onSunPositioned = onSunPositioned,
                    yearMonth = selectedYearMonth,
                    isCurrentMonth = isCurrentMonth,
                    totalBalance = totalBalance,
                    initialBalance = initialBalance,
                    cumulativeNet = totalIncome - totalExpense,
                    monthExpense = monthExpense,
                    monthIncome = monthIncome,
                    todayExpense = todayExpense,
                    refundedTotal = refundedTotal,
                    pendingRefundCount = pendingRefunds.size,
                    pendingNoticeCount = pendingCount + pendingRefunds.size,
                    balanceAlpha = { balanceReveal.value },
                    onCoreTap = {
                        if (hud.visible && balanceReveal.value <= 0.5f) hud.touch()
                        else hud.onCoreTap(openBalance)
                    },
                    onStageEmptyTap = hud::sleep,
                    onHudInteract = onHudInteract,
                    onRefunds = openRefunds,
                    onPrevious = viewModel::previousMonth,
                    onNext = viewModel::nextMonth,
                    onOpenMonth = { onNavigateToCalendar(selectedYearMonth) },
                    onSearch = onNavigateToSearch,
                    onExport = onExport,
                    onOpenSkins = { showSkins = true },
                    modifier = modifier
                )
            },
            stream = { modifier -> bills(modifier, { streamReveal.value }, null) }
        )
    }

    // Dialog windows are outside the layout's hit testing and semantics.
    if (!isActive) return
    if (showSkins) SkinPicker { showSkins = false }

    // ═══ 长按操作弹窗（统一 SmartLedgerDialog）═══
    if (showActionMenu && editingTransaction != null) {
        com.smartledger.ui.components.SmartLedgerDialog(
            onDismissRequest = { showActionMenu = false },
            title = "操作",
            dismissText = "取消",
            onDismiss = { showActionMenu = false },
            content = {
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(
                    onClick = { showActionMenu = false; showEditDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Outlined.Edit, contentDescription = null, tint = SmartLedgerColors.fg, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("编辑账单", color = SmartLedgerColors.fg, modifier = Modifier.weight(1f))
                }
                TextButton(
                    onClick = { showActionMenu = false; showCategorySelect = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Outlined.GridView, contentDescription = null, tint = SmartLedgerColors.fg, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("修改分类", color = SmartLedgerColors.fg, modifier = Modifier.weight(1f))
                }
                TextButton(
                    onClick = { showActionMenu = false; showDeleteConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, tint = SmartLedgerColors.expense, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("删除账单", color = SmartLedgerColors.expense, modifier = Modifier.weight(1f))
                }
            }
        )
    }

    // ═══ 删除确认弹窗 ═══
    if (showDeleteConfirm && editingTransaction != null) {
        com.smartledger.ui.components.SmartLedgerDialog(
            onDismissRequest = { showDeleteConfirm = false },
            iconTint = SmartLedgerColors.expense,
            title = "删除账单",
            text = "确定要删除这条 ${if (editingTransaction!!.type == "expense") "支出" else "收入"} ¥${CurrencyUtil.format(editingTransaction!!.amount)} 的记录吗？\n\n删除后无法恢复。",
            confirmText = "删除",
            confirmColor = SmartLedgerColors.expense,
            onConfirm = {
                viewModel.deleteTransaction(editingTransaction!!)
                showDeleteConfirm = false
                editingTransaction = null
            },
            dismissText = "取消",
            onDismiss = { showDeleteConfirm = false }
        )
    }

    // ═══ 设置期初余额 ═══
    if (showInitialBalanceDialog) {
        SmartLedgerInputDialog(
            onDismissRequest = { showInitialBalanceDialog = false },
            title = "设置期初余额",
            label = "开始记账前已有的钱",
            value = initialBalanceInput,
            onValueChange = { raw ->
                if (raw.isEmpty() || raw.matches(Regex("^-?\\d{0,9}(\\.\\d{0,2})?$"))) {
                    initialBalanceInput = raw
                }
            },
            prefix = "¥",
            confirmText = "保存",
            onConfirm = {
                val amount = initialBalanceInput.toDoubleOrNull() ?: 0.0
                viewModel.setInitialBalance(amount)
                showInitialBalanceDialog = false
            }
        )
    }

    // ═══ 编辑账单弹窗 ═══
    if (showEditDialog && editingTransaction != null) {
        key(editingTransaction!!.id) {
            EditTransactionDialog(
                viewModel = viewModel,
                transaction = editingTransaction!!,
                categories = categories,
                onSave = { updated ->
                    viewModel.updateTransaction(updated)
                    showEditDialog = false
                    editingTransaction = null
                },
                onDismiss = { showEditDialog = false }
            )
        }
    }

    // ═══ 分类选择弹窗 ═══
    if (showCategorySelect && editingTransaction != null) {
        CategoryEditDialog(
            transaction = editingTransaction!!,
            categories = categories,
            onSelect = { newCategoryId ->
                viewModel.updateTransactionCategory(editingTransaction!!, newCategoryId)
                showCategorySelect = false
                editingTransaction = null
            },
            onDismiss = { showCategorySelect = false }
        )
    }
}

@androidx.compose.ui.tooling.preview.Preview(
    showBackground = true,
    widthDp = 393,
    heightDp = 852,
    name = "HomeScreen"
)
@Composable
private fun HomeScreenPreview() {
    com.smartledger.ui.theme.SmartLedgerTheme {
        // Standalone preview without the activity, database or notification services.
        val state = rememberLazyListState()
        val clock = remember { GalaxyFlowClock() }
        val (scroll, motion) = rememberOrbitControls("2026-12", clock)
        HomeSky(clock, 0.dp, coreBoost = { 0.38f },
            stage = { modifier, measure ->
                SolarOrbitStage(
                    clock = clock, modifier = modifier, onSunPositioned = measure,
                    motion = motion,
                    dateCaption = "12月29日 · 周二",
                    yearMonth = "2026-12", isCurrentMonth = true,
                    totalBalance = 12345678.90, initialBalance = 0.0, cumulativeNet = 12345678.90,
                    monthExpense = 268.00, monthIncome = 9000.0, todayExpense = 18.50,
                    refundedTotal = 65.0, pendingRefundCount = 1,
                    pendingNoticeCount = 1, balanceAlpha = { 1f }, onCoreTap = {},
                    onStageEmptyTap = {}, onHudInteract = {}, onRefunds = {}, onPrevious = {}, onNext = {},
                    onOpenMonth = {}, onSearch = {}, onExport = {}, onOpenSkins = {}
                )
            },
            stream = { modifier ->
                TransactionStream(
                    state, scroll, "最近交易", clock = clock, hudReveal = { 1f }, onInteract = {}, bottomBarPadding = 0.dp,
                    transactions = listOf(Transaction(id = 1L, amount = 200.0, refundedAmount = 65.0,
                        type = "expense", merchant = "咖啡店", paymentMethod = "支付宝", source = "manual",
                        transactionTime = 1798550520000L)),
                    categories = emptyList(), pendingRefunds = 1, pendingCount = 0,
                    onRefunds = {}, onPending = {}, onEdit = {}, onActions = {}, onRecord = {},
                    modifier = modifier
                )
            }
        )
    }
}

@Composable
private fun CategoryEditDialog(
    transaction: Transaction,
    categories: List<Category>,
    onSelect: (Long?) -> Unit,
    onDismiss: () -> Unit
) {
    val typeCategories = remember(categories, transaction.type) {
        categories.filter { it.type == transaction.type }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = SmartLedgerColors.surface,
        titleContentColor = SmartLedgerColors.fg,
        title = { Text("选择分类", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                typeCategories.forEach { category ->
                    val isSelected = category.id == transaction.categoryId
                    TextButton(
                        onClick = { onSelect(category.id) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            category.name,
                            color = if (isSelected) SmartLedgerColors.accent else SmartLedgerColors.fg,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                        if (isSelected) {
                            Spacer(modifier = Modifier.weight(1f))
                            Text("✓", color = SmartLedgerColors.accent, fontSize = 14.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = SmartLedgerColors.fgSecondary)
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditTransactionDialog(
    viewModel: HomeViewModel,
    transaction: Transaction,
    categories: List<Category>,
    onSave: (Transaction) -> Unit,
    onDismiss: () -> Unit
) {
    var amountText by remember { mutableStateOf(CurrencyUtil.toEditableString(transaction.amount)) }
    var merchant by remember { mutableStateOf(transaction.merchant ?: "") }
    var note by remember { mutableStateOf(transaction.note ?: "") }
    var paymentMethod by remember {
        mutableStateOf(
            transaction.paymentMethod?.takeIf { it.isNotBlank() }
                ?: PaymentMethods.PRESETS.first()
        )
    }
    var selectedCategoryId by remember { mutableStateOf(transaction.categoryId) }
    val typeCategories = remember(categories, transaction.type) {
        categories.filter { it.type == transaction.type }
    }

    val bodyHeight = (LocalConfiguration.current.screenHeightDp * 0.62f).dp
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = SmartLedgerColors.surface,
        ) {
            Column(Modifier.padding(20.dp)) {
                Text("编辑账单", color = SmartLedgerColors.fg, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Spacer(Modifier.height(12.dp))
                Column(
                    modifier = Modifier
                        .heightIn(max = bodyHeight)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                if (transaction.type == "expense") RefundHistory(transaction.id, viewModel)
                // 金额
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { if (it.matches(Regex("^\\d*\\.?\\d{0,2}$"))) amountText = it },
                    label = { Text(if (transaction.refundedAmount > 0) "原交易金额" else "金额") },
                    prefix = { Text("¥") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SmartLedgerColors.accent,
                        cursorColor = SmartLedgerColors.accent
                    )
                )
                // 商户
                OutlinedTextField(
                    value = merchant,
                    onValueChange = { merchant = it },
                    label = { Text("商户名称") },
                    placeholder = { Text("如：蒙牛、美团") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SmartLedgerColors.accent,
                        cursorColor = SmartLedgerColors.accent
                    )
                )
                // 备注
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("备注") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SmartLedgerColors.accent,
                        cursorColor = SmartLedgerColors.accent
                    )
                )
                // 渠道
                PaymentChannelPicker(
                    selected = paymentMethod,
                    onSelected = { paymentMethod = it }
                )
                // 分类选择
                Text("分类", style = MaterialTheme.typography.labelMedium, color = SmartLedgerColors.fgSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    typeCategories.forEach { category ->
                        val isSelected = category.id == selectedCategoryId
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedCategoryId = category.id },
                            label = { Text(category.name, fontSize = 12.sp) },
                            shape = RoundedCornerShape(8.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SmartLedgerColors.accent,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消", color = SmartLedgerColors.fgSecondary, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val amount = amountText.toDoubleOrNull()
                            if (amount != null && amount > 0) {
                                onSave(
                                    transaction.copy(
                                        amount = amount,
                                        merchant = merchant.ifBlank { null },
                                        note = note.ifBlank { null },
                                        paymentMethod = paymentMethod.trim().ifBlank { "其他" },
                                        categoryId = selectedCategoryId
                                    )
                                )
                            }
                        },
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SmartLedgerColors.accent)
                    ) { Text("保存", fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}
