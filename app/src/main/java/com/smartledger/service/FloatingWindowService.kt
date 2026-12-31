package com.smartledger.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import androidx.core.app.NotificationCompat
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.BorderStroke
import com.smartledger.R
import com.smartledger.data.db.AppDatabase
import com.smartledger.data.db.entity.RefundRecord
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.*
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.smartledger.MainActivity
import com.smartledger.SmartLedgerApp
import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.Transaction
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.ui.theme.SmartLedgerTheme
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.NotificationStyle
import com.smartledger.util.OverlayPrefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class FloatingWindowService : Service(), LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    companion object {
        private const val ID = "extra_transaction_id"

        private const val ACTION_QUICK_REFUND = "com.smartledger.QUICK_REFUND"
        private const val ACTION_REFUND_RESULT = "com.smartledger.REFUND_RESULT"
        private const val ACTION_UNDO = "com.smartledger.UNDO_AUTO_REFUND"
        private const val ACTION_RESELECT = "com.smartledger.RESELECT_AUTO_REFUND"

        suspend fun showQuickRefund(context: Context, walletName: String, noticeTitle: String) {
            val now = System.currentTimeMillis()
            val orders = runCatching {
                val rows = AppDatabase.getInstance(context).transactionDao().getByTimeRangeOnce(
                    now - RefundReconciler.ORIGINAL_MATCH_LOOKBACK_MS, now)
                RefundReconciler.quickCandidates(rows, walletName, now)
            }.getOrDefault(emptyList())
            val date = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
            val labels = orders.map {
                "${(it.merchant ?: it.paymentMethod ?: "未识别商户").take(12)} · ¥${CurrencyUtil.fixed(it.netAmount)} · " +
                    date.format(Instant.ofEpochMilli(it.transactionTime))
            }
            present(context, Intent(context, FloatingWindowService::class.java).apply {
                action = ACTION_QUICK_REFUND
                putExtra("wallet", walletName)
                putExtra("title", if (noticeTitle == "改选退款原单") noticeTitle else "检测到${walletName}退款通知（无金额）")
                putExtra("detail", "点下方近期消费 1 秒全额冲销，或打开${walletName}退款详情自动读金额")
                putExtra("fallback", "$noticeTitle · 点此手动记退款，或打开${walletName}退款详情自动读金额")
                putExtra("ids", orders.map { it.id }.toLongArray())
                putExtra("labels", labels.toTypedArray())
            })
        }

        fun showRefundResult(context: Context, refund: RefundRecord, matchedOriginalTx: Transaction?,
                             autoOffsetWallet: String? = null) {
            val money = "¥${CurrencyUtil.fixed(refund.amount)}"
            val merchant = refund.merchant ?: matchedOriginalTx?.merchant ?: refund.paymentMethod ?: "未识别商户"
            present(context, Intent(context, FloatingWindowService::class.java).apply {
                action = ACTION_REFUND_RESULT
                putExtra(ID, refund.id)
                putExtra("original", matchedOriginalTx?.id ?: -1L)
                putExtra("title", if (matchedOriginalTx != null) "已自动冲减原单" else "收到退款 $money · 待关联原单")
                val detail = if (matchedOriginalTx == null) merchant else
                    "$merchant · 退 $money\n净支出 ¥${CurrencyUtil.fixed(matchedOriginalTx.netAmount)}"
                if (autoOffsetWallet != null) {
                    putExtra("wallet", autoOffsetWallet)
                    putExtra("detail", "无金额通知命中近期唯一消费，已自动冲减\n$detail")
                } else putExtra("detail", detail)
            })
        }

        private fun refundTarget(context: Context, intent: Intent) = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            when {
                intent.action == ACTION_QUICK_REFUND ->
                    putExtra(MainActivity.EXTRA_MANUAL_REFUND, intent.getStringExtra("wallet"))
                intent.getLongExtra("original", -1) > 0 ->
                    putExtra(MainActivity.EXTRA_OPEN_TRANSACTION_ID, intent.getLongExtra("original", -1))
                else -> putExtra(MainActivity.EXTRA_PENDING_REFUNDS, true)
            }
        }

        private fun notifyRefund(context: Context, intent: Intent) {
            NotificationStyle.ensureChannels(context)
            val quick = intent.action == ACTION_QUICK_REFUND
            val id = if (quick) -101 else -1000 - intent.getLongExtra(ID, 0).toInt()
            val pi = PendingIntent.getActivity(context, id, refundTarget(context, intent),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val detail = intent.getStringExtra("fallback") ?: intent.getStringExtra("detail")
            val channel = if (quick) NotificationStyle.CHANNEL_CONFIRM else NotificationStyle.CHANNEL_PAYMENT
            val notification = NotificationCompat.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_notification)
                .setContentTitle(intent.getStringExtra("title")).setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(pi).setAutoCancel(true)
            if (!quick && intent.hasExtra("wallet")) {
                for ((action, label) in listOf(ACTION_UNDO to "撤销", ACTION_RESELECT to "换一笔")) {
                    val command = Intent(intent).setAction(action).putExtra("notificationId", id)
                    val pending = PendingIntent.getForegroundService(context, id, command,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    notification.addAction(0, label, pending)
                }
            }
            context.getSystemService(NotificationManager::class.java)?.notify(id, notification.build())
        }

        fun show(context: Context, tx: Transaction) {
            val intent = Intent(context, FloatingWindowService::class.java).apply {
                putExtra(ID, tx.id)
                putExtra("amount", tx.amount)
                putExtra("merchant", tx.merchant)
                putExtra("method", tx.paymentMethod)
                putExtra("type", tx.type)
            }
            present(context, intent)
        }

        private fun present(context: Context, intent: Intent) {
            try {
                if (!OverlayPrefs(context).enabled || !Settings.canDrawOverlays(context) ||
                    context.startForegroundService(intent) == null
                ) notifySaved(context, intent)
            } catch (_: Exception) {
                notifySaved(context, intent)
            }
        }

        private fun notifySaved(context: Context, intent: Intent) {
            // 系统也可能未授权通知。无论哪种展示方式被拒绝，账单已成功保存。
            runCatching {
                if (intent.action == ACTION_QUICK_REFUND || intent.action == ACTION_REFUND_RESULT) {
                    notifyRefund(context, intent)
                    return
                }
                NotificationStyle.notifyPaymentDetected(
                    context, intent.getDoubleExtra("amount", 0.0), intent.getStringExtra("merchant"),
                    intent.getStringExtra("method").orEmpty(), intent.getStringExtra("type").orEmpty(),
                    intent.getLongExtra(ID, -1)
                )
            }
        }
    }

    private val registry = LifecycleRegistry(this)
    private val controller = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry
    override val viewModelStore = ViewModelStore()
    private val windows by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private var floatingView: ComposeView? = null

    override fun onCreate() {
        super.onCreate()
        controller.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(ID, -1) ?: -1
        val quick = intent?.action == ACTION_QUICK_REFUND
        val result = intent?.action == ACTION_REFUND_RESULT
        if (intent == null || (!quick && id <= 0)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        dismiss()
        try {
            val notification = NotificationStyle.buildForegroundPlaceholder(this, if (quick || result) "退款提醒" else "已自动记账")
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NotificationStyle.ID_FLOATING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NotificationStyle.ID_FLOATING, notification)
            }
            val app = application as SmartLedgerApp
            if (intent.action == ACTION_UNDO || intent.action == ACTION_RESELECT) {
                getSystemService(NotificationManager::class.java)?.cancel(intent.getIntExtra("notificationId", 0))
                undoRefund(app, id, intent.getStringExtra("wallet").takeIf { intent.action == ACTION_RESELECT }, startId)
                return START_NOT_STICKY
            }
            check(Settings.canDrawOverlays(this))
            registry.currentState = Lifecycle.State.RESUMED
            val dao = app.database.transactionDao()
            val seconds = OverlayPrefs(this).autoDismissSeconds
            var categoryWrite: Job? = null
            fun afterWrite(action: () -> Unit) {
                lifecycleScope.launch {
                    categoryWrite?.join()
                    action()
                }
            }
            val view = ComposeView(this).apply {
                setViewTreeLifecycleOwner(this@FloatingWindowService)
                setViewTreeSavedStateRegistryOwner(this@FloatingWindowService)
                setViewTreeViewModelStoreOwner(this@FloatingWindowService)
                setContent {
                    if (quick || result) {
                        SmartLedgerTheme(syncSystemBars = false) {
                            RefundCard(intent, quick, onOpen = {
                                runCatching { startActivity(refundTarget(app, intent)) }
                                    .onFailure { notifySaved(app, intent) }
                                stopSelf(startId)
                            }, onUndo = { reselect ->
                                undoRefund(app, id, intent.getStringExtra("wallet").takeIf { reselect }, startId)
                            }, onAction = { txId ->
                                lifecycleScope.launch {
                                    val message = runCatching {
                                        val saved = RefundReconciler.recordQuickFullRefund(
                                            app.database, txId, intent.getStringExtra("wallet").orEmpty())
                                        if (saved != null) "已全额冲销 · 退 ¥${CurrencyUtil.fixed(saved.amount)}"
                                        else "订单已变更，请在首页核对"
                                    }.getOrDefault("操作失败，请在首页重试")
                                    Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
                                    stopSelf(startId)
                                }
                            }, onDone = { stopSelf(startId) })
                        }
                        return@setContent
                    }
                    var tx by remember { mutableStateOf<Transaction?>(null) }
                    LaunchedEffect(id) {
                        dao.observeById(id).collect {
                            tx = it
                            if (it == null) stopSelf(startId)
                        }
                    }
                    val categories by remember { app.database.categoryDao().getAll() }
                        .collectAsState(initial = emptyList())
                    tx?.let { row ->
                        SmartLedgerTheme(syncSystemBars = false) {
                            PaymentCard(
                                row, remember(categories, row.type) { categories.filter { it.type == row.type } }, seconds,
                                onCategory = { category ->
                                    categoryWrite = lifecycleScope.launch {
                                        try {
                                            DedupHelper.exclusive {
                                                AutoCapture.cancelClassification(id)
                                                if (dao.setCategory(id, category.id) == 1) {
                                                    SmartCategorizer.saveMerchantCategory(
                                                        app, row.merchant.orEmpty(), category.id, category.name
                                                    )
                                                }
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            Toast.makeText(app, "分类保存失败，请在首页重试", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                onEdit = {
                                    afterWrite {
                                        try {
                                            startActivity(Intent(app, MainActivity::class.java).apply {
                                                this.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                                                putExtra(MainActivity.EXTRA_EDIT_TRANSACTION_ID, id)
                                            })
                                        } catch (_: Exception) {
                                            notifySaved(app, intent)
                                        }
                                        stopSelf(startId)
                                    }
                                },
                                onUndo = {
                                    lifecycleScope.launch {
                                        runCatching { app.transactionRepository.delete(row) }
                                            .onSuccess { stopSelf(startId) }
                                            .onFailure { Toast.makeText(app, "撤销失败，请在首页重试", Toast.LENGTH_SHORT).show() }
                                    }
                                },
                                onDone = { afterWrite { stopSelf(startId) } }
                            )
                        }
                    }
                }
            }
            floatingView = view
            windows.addView(view, WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP
                y = (32 * resources.displayMetrics.density).toInt()
            })
        } catch (_: Exception) {
            dismiss()
            notifySaved(this, intent)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun undoRefund(app: SmartLedgerApp, id: Long, reselectWallet: String?, startId: Int) {
        lifecycleScope.launch {
            val message = runCatching {
                if (!RefundReconciler.deleteRefundAndRecompute(app.database, id)) "退款记录已变更"
                else {
                    if (reselectWallet != null) showQuickRefund(app, reselectWallet, "改选退款原单")
                    "已撤销退款"
                }
            }.getOrDefault("操作失败，请在首页重试")
            Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            stopSelf(startId)
        }
    }

    private fun dismiss() {
        floatingView?.let { view ->
            runCatching { windows.removeViewImmediate(view) }
            runCatching { view.disposeComposition() }
        }
        floatingView = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        dismiss()
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
        super.onDestroy()
    }
}

internal fun refundChoices(ids: LongArray?, labels: Array<String>?): List<Pair<Long, String>> {
    if (ids == null || labels == null || ids.size != labels.size) return emptyList()
    return ids.asList().zip(labels.asList())
}

@Composable
private fun RefundCard(
    intent: Intent, quick: Boolean, onOpen: () -> Unit, onUndo: (Boolean) -> Unit,
    onAction: (Long) -> Unit, onDone: () -> Unit,
) {
    val linked = intent.getLongExtra("original", -1) > 0
    val accent = if (linked) SmartLedgerColors.income else SmartLedgerColors.accent
    var touching by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var left by remember { mutableLongStateOf(8_000L) }
    val secondsLeft by remember { derivedStateOf { (left + 999) / 1000 } }
    LaunchedEffect(Unit) {
        var last = withFrameMillis { it }
        while (left > 0) {
            val now = withFrameMillis { it }
            if (!touching && !busy) left = (left - (now - last)).coerceAtLeast(0)
            last = now
        }
        onDone()
    }
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
            .graphicsLayer { alpha = (left / 220f).coerceAtMost(1f) }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) touching = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                }
            },
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(0.5.dp, SmartLedgerColors.border),
        colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
    ) {
        LinearProgressIndicator(progress = { left / 8000f }, modifier = Modifier.fillMaxWidth().height(3.dp),
            color = accent, trackColor = SmartLedgerColors.surfaceHover)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(intent.getStringExtra("title").orEmpty(), Modifier.weight(1f), fontSize = 16.sp,
                    fontWeight = FontWeight.Bold, color = accent)
                Text("${secondsLeft}s", fontSize = 12.sp, color = SmartLedgerColors.fgSecondary)
            }
            Text(intent.getStringExtra("detail").orEmpty(), fontSize = 14.sp, color = SmartLedgerColors.fg)
            if (quick) {
                val choices = remember(intent) {
                    refundChoices(intent.getLongArrayExtra("ids"), intent.getStringArrayExtra("labels"))
                }
                if (choices.isEmpty()) Text("近 30 天暂无可冲销消费", color = SmartLedgerColors.fgSecondary)
                choices.forEach { (id, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f), color = SmartLedgerColors.fg,
                            fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        FilledTonalButton(enabled = !busy, onClick = { busy = true; onAction(id) },
                            contentPadding = PaddingValues(horizontal = 12.dp)) { Text("全额冲销") }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!quick) TextButton(enabled = !busy, onClick = { busy = true; onUndo(false) }) {
                    Text("撤销", color = SmartLedgerColors.expense)
                }
                if (linked && intent.hasExtra("wallet")) {
                    Button(enabled = !busy, onClick = { busy = true; onUndo(true) }) { Text("换一笔") }
                }
                Spacer(Modifier.weight(1f))
                TextButton(enabled = !busy, onClick = onDone) { Text("关闭", color = SmartLedgerColors.fgSecondary) }
                if (!linked) Button(enabled = !busy, onClick = onOpen) { Text(if (quick) "手动记退款" else "去关联") }
            }
        }
    }
}

@Composable
private fun PaymentCard(
    tx: Transaction, categories: List<Category>, seconds: Int,
    onCategory: (Category) -> Unit, onEdit: () -> Unit, onUndo: () -> Unit, onDone: () -> Unit,
) {
    var paused by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(tx.id) {
        val start = withFrameMillis { it }
        while (!paused && progress > 0f) {
            val elapsed = withFrameMillis { it } - start
            if (!paused) progress = (1f - elapsed / (seconds * 1000f)).coerceAtLeast(0f)
        }
        if (!paused) onDone()
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    // 先于子控件接收按下事件，不消费事件，保留横向滚动及点击。
                    while (true) {
                        if (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) {
                            paused = true
                        }
                    }
                }
            },
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(0.5.dp, SmartLedgerColors.border),
        colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
    ) {
        LinearProgressIndicator(
            progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp),
            color = SmartLedgerColors.accent, trackColor = SmartLedgerColors.accentDim
        )
        Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
            val income = tx.type == "income"
            val category = categories.find { it.id == tx.categoryId }?.name ?: "其他"
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (DedupHelper.simulationKey(tx.notificationKey) != null) {
                    BadgeLabel("模拟")
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (income) "已记收入" else "已记支出", color = SmartLedgerColors.fgSecondary, fontSize = 13.sp)
                Spacer(Modifier.width(10.dp))
                Text("¥${CurrencyUtil.fixed(tx.amount)}", fontSize = 26.sp, fontWeight = FontWeight.Bold,
                    color = if (income) SmartLedgerColors.income else SmartLedgerColors.expense)
                CurrencyUtil.foreignLabel(tx.currency, tx.originalAmount)?.let {
                    Spacer(Modifier.width(8.dp))
                    BadgeLabel(it)
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tx.merchant ?: "未识别商户", Modifier.weight(1f), color = SmartLedgerColors.fg,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                BadgeLabel(tx.paymentMethod ?: "未知")
                Text(category, Modifier.padding(start = 8.dp).widthIn(max = 104.dp),
                    color = SmartLedgerColors.accent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (tx.refundedAmount > 0) {
                Text("已退 ¥${CurrencyUtil.fixed(tx.refundedAmount)} · 净支出 ¥${CurrencyUtil.fixed(tx.netAmount)}",
                    color = SmartLedgerColors.accent, fontSize = 13.sp)
            }
            val choices = remember(categories) {
                val quick = listOf("餐饮", "交通", "购物", "日用", "AI与软件订阅", "娱乐", "医疗", "其他")
                categories.sortedBy { quick.indexOf(it.name).takeIf { i -> i >= 0 } ?: quick.size }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                choices.forEach { item ->
                    FilterChip(selected = item.id == tx.categoryId,
                        onClick = { paused = true; onCategory(item) }, label = { Text(item.name) })
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onUndo) { Text("撤销", color = SmartLedgerColors.expense) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onEdit) { Text("编辑", color = SmartLedgerColors.fg) }
                Button(onClick = onDone, colors = ButtonDefaults.buttonColors(containerColor = SmartLedgerColors.accent)) {
                    Text("完成")
                }
            }
        }
    }
}

@Composable
private fun BadgeLabel(text: String) {
    Text(text, Modifier.background(SmartLedgerColors.accentDim, RoundedCornerShape(6.dp))
        .padding(horizontal = 7.dp, vertical = 3.dp), color = SmartLedgerColors.accent, fontSize = 12.sp)
}
