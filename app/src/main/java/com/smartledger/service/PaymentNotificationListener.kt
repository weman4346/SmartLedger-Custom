package com.smartledger.service

import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.smartledger.data.db.AppDatabase
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.FxRates
import com.smartledger.util.NotificationStyle
import com.smartledger.util.OverlayPrefs
import com.smartledger.util.RawCaptureLogStore
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

internal val REFUND_ONLY_SHOPPING_PACKAGES = setOf(
    "com.sankuai.meituan", "com.sankuai.meituan.takeoutnew",
    "com.xunmeng.pinduoduo", "com.taobao.idlefish"
)

/** Keep payment events in arrival order even while a Room call suspends. Only monitored packages enter here. */
internal class NoticeQueue<T>(
    scope: CoroutineScope,
    private val onFailure: (Exception) -> Unit,
    private val process: suspend (T) -> Unit,
) {
    private val events = Channel<T>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (event in events) {
                ensureActive()
                try {
                    process(event)
                } catch (e: Exception) {
                    // A cancelled child operation must not close the queue while the service is alive.
                    ensureActive()
                    onFailure(e)
                }
            }
        }.invokeOnCompletion { events.cancel() }
    }

    fun offer(event: T) = events.trySend(event).isSuccess
}

class PaymentNotificationListener : NotificationListenerService() {

    companion object {
        private const val TAG = "PaymentListener"

        private val SMS_APP_PACKAGES = setOf(
            "com.android.mms", "com.miui.mms", "com.google.android.apps.messaging", "com.android.messaging"
        )

        internal fun isSmsAppPackage(packageName: String): Boolean = packageName in SMS_APP_PACKAGES

        // ═══ 支付 / 电商收银台 ═══
        private val MONITORED_PACKAGES = setOf(
            "com.eg.android.AlipayGphone", // 支付宝
            "com.unionpay",                // 云闪付
            "com.ss.android.ugc.aweme",    // 抖音
            "com.ss.android.ugc.live",
            "com.ss.android.ugc.aweme.lite", // 抖音极速版
            "com.jd.jrapp",                // 京东金融（银行卡支付确认）
            "com.jingdong.app.mall",       // 京东
            "com.jd.jdlite",               // 京东极速版
        )

        // ═══ 银行类 App（精确包名；另有 contains 宽松匹配）═══
        private val BANK_PACKAGES = setOf(
            "com.icbc",                 // 工商银行
            "com.icbc.im",              // 工商银行(融e联)
            "com.icbc.icbcmb",          // 工商银行(手机银行)
            "com.icbc.android",         // 工商银行(部分机型)
            "com.chinapost.pbs",        // 邮政储蓄银行
            "com.psbc",                 // 邮政储蓄银行(新)
            "com.ccb.start",            // 建设银行
            "com.ccb.main",             // 建设银行(新)
            "com.chinamworld.bocmbci",  // 中国银行
            "com.boc.bocsoft.bocmbs",   // 中国银行(新)
            "com.abchina.abcpocket",    // 农业银行
            "com.android.bankabc",      // 农业银行(新)
            "cmb.pb",                   // 招商银行
            "cmb.b2c",                  // 招商银行(新)
            "com.cmbchina.ccd.pluto.cmbActivity", // 招行掌上生活
            "com.chinamworld.main",     // 中信银行
            "com.pingan.paces.ccms",    // 平安银行
            "com.spdb.mobilebank",      // 浦发银行
            "com.cmbc",                 // 民生银行
            "com.cebbank",              // 光大银行
            "com.cib",                  // 兴业银行
            "com.bankcomm",             // 交通银行
            "com.bocomm"                // 交通银行(新)
        )

        /** 包名片段：兼容厂商定制包名（如 com.icbc.xxx） */
        private val BANK_PACKAGE_HINTS = listOf(
            "icbc", "psbc", "chinapost", "ccb", "abchina", "bankabc",
            "bocmbci", "bocsoft", "cmb.pb", "cmb.b2c", "pingan.paces",
            "spdb", "cmbc", "cmbchina", "cebbank", "bankcomm", "bocomm", "cib"
        )

        internal fun shouldIgnorePackage(packageName: String): Boolean =
            packageName == "com.tencent.mm" || packageName.startsWith("com.tencent.mm.")

        internal fun isBankPackage(packageName: String): Boolean =
            !shouldIgnorePackage(packageName) &&
                (packageName in BANK_PACKAGES || BANK_PACKAGE_HINTS.any { packageName.contains(it, ignoreCase = true) })

        internal fun isMonitoredPackage(packageName: String): Boolean =
            packageName in MONITORED_PACKAGES || packageName in REFUND_ONLY_SHOPPING_PACKAGES ||
                isBankPackage(packageName)

        // 招行「收款人民币9.99」没有元，工行截断时也可能只有支出(...)35....
        internal fun hasAmount(text: String): Boolean =
            text.contains("元") || text.contains("￥") || text.contains("¥") ||
                Regex("人民币\\s*\\d").containsMatchIn(text) ||
                Regex("(?:快捷支付|网络支付|网上支付|收款|入账|退款|退货)\\s*(?:人民币)?\\s*[￥¥]?\\d").containsMatchIn(text) ||
                Regex("支付\\s*[\\d.]+").containsMatchIn(text) ||
                Regex("支出\\([^)]*\\)\\s*[\\d.]+").containsMatchIn(text) ||
                Regex("消费\\([^)]*\\)\\s*[\\d.]+").containsMatchIn(text)

        // ═══ 支出关键词（不含「动账」：工行工资等到账通知也会带「动账」字样）═══
        private val EXPENSE_KEYWORDS = listOf(
            "付款", "支付", "消费", "支出", "转出", "扣款", "已付", "成功付款",
            "购买", "缴费", "还款", "充值", "已扣", "交易支出"
        )

        // ═══ 收入关键词 ═══
        private val INCOME_KEYWORDS = listOf(
            "退款", "退回", "到账", "收款", "转入", "已收", "存入",
            "收入", "入账", "已到账", "退款成功", "红包", "奖励",
            "工资", "奖金", "利息", "返现", "报销"
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val notices = NoticeQueue<StatusBarNotification>(
        scope, { Log.e(TAG, "Notification processing failed", it) }, ::processNotice
    )
    private val rebind = Runnable { ListenerStatus.requestRebindIfNeeded(applicationContext) }
    private val refundReminders = mutableMapOf<String, Long>()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        NotificationStyle.ensureChannels(this)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        mainHandler.removeCallbacks(rebind)
        ListenerStatus.setConnected(applicationContext, true)
        ListenerStatus.clearPendingInAppPrompt(applicationContext)
        NotificationStyle.cancelListenerDown(applicationContext)
        ListenerStatus.clearAfterUpdatePrompt(applicationContext)
        KeepAliveService.start(applicationContext)
        KeepAliveService.refreshNotification(applicationContext)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.w(TAG, "Listener disconnected, will requestRebind")
        ListenerStatus.setConnected(applicationContext, false)
        KeepAliveService.refreshNotification(applicationContext)
        KeepAliveService.start(applicationContext)
        // 只 requestRebind，不要短时间 forceReconnect（会拆组件导致一直断开）
        mainHandler.removeCallbacks(rebind)
        mainHandler.postDelayed(rebind, 1500L)
        mainHandler.postDelayed(rebind, 6000L)
    }

    override fun onDestroy() {
        // 服务销毁 ≠ 权限撤销；勿标断开，否则冷启动/组件抖动会一直显示「已断开」
        scope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val packageName = sbn.packageName
        if (shouldIgnorePackage(packageName)) return
        if (!isSmsAppPackage(packageName)) {
            ListenerStatus.markAliveFromNotification(applicationContext)
            if (!isMonitoredPackage(packageName)) return
        }
        notices.offer(sbn)
    }

    private suspend fun processNotice(sbn: StatusBarNotification) {
        val packageName = sbn.packageName
        val notification = sbn.notification ?: return
        if (isSmsAppPackage(packageName)) {
            val (title, content, text) = normalizedTextOf(sbn) ?: return
            val eventTime = DedupHelper.stableEventTime(sbn.postTime, notification.`when`, System.currentTimeMillis())
            captureBankSms(applicationContext, "短信通知", SmsPart(title, content.ifBlank { text }, eventTime))
            return
        }
        if (packageName in REFUND_ONLY_SHOPPING_PACKAGES &&
            (notification.category == Notification.CATEGORY_MESSAGE ||
                notification.extras?.containsKey(Notification.EXTRA_MESSAGES) == true)) return

        // 兼容各渠道把金额放在 BIG_TEXT / ticker / 同组子通知里
        val extracted = normalizedTextOf(sbn) ?: return
        var title = extracted.title
        var content = extracted.content
        val rawText = extracted.text
        var text = rawText
        val arrivedAt = System.currentTimeMillis()
        // postTime 在通知被刷新时会跳成“现在”；when 通常仍是原交易时间
        var eventTime = DedupHelper.stableEventTime(sbn.postTime, notification.`when`, arrivedAt)
        var adoptedChildKey: String? = null

        val isGroupSummary =
            notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
        val isBankPkg = isBankPackage(packageName)

        // 在聚合补全、指纹和诊断之前拦截，聊天或营销通知不能借用其他通知的金额。
        val platformRefund = if (NotificationParser.requiresPlatformRefund(packageName, text)) {
            NotificationParser.parsePlatformRefund(title, content, packageName) {
                FxRates.getRate(applicationContext, it)
            } ?: return
        } else null

        // 先处理无金额的原始横幅，避免聚合补全时借用上一笔消费的金额。
        if (NotificationParser.isAmountlessRefundNotice(title, content, packageName)) {
            val now = SystemClock.elapsedRealtime()
            refundReminders.entries.removeAll { now - it.value >= 15_000 }
            val key = ProcessedNoticeStore.fingerprint("refund_banner", "$packageName|$text")
            if (key in refundReminders) return
            refundReminders[key] = now
            val wallet = DedupHelper.walletFromPackage(packageName) ?: return
            val noticeTitle = NotificationParser.refundBannerSummary(text) ?: "退款通知"
            handleAmountlessRefund(packageName, wallet, noticeTitle)
            return
        }

        // 全渠道聚合补全：系统栏可能显示「[N条]…金额」，extras 却只有「[N条]」
        // 支付宝/云闪付/抖音/京东/各银行 App 均适用
        val looksGrouped = isGroupSummary || NotificationParser.looksLikeGroupedSummary(text)
        val needGroupEnrich = platformRefund == null && looksGrouped &&
            !NotificationParser.hasPayableAmountSignal(text) &&
            !NotificationParser.hasBankLedgerSignal(text)
        if (needGroupEnrich) {
            val enriched = enrichPaymentTextFromGroup(sbn)
            if (enriched != null) {
                title = enriched.title
                content = enriched.content
                eventTime = enriched.eventTime
                adoptedChildKey = enriched.childKey
                text = NotificationParser.normalizeNotificationText("$title $content")
            }
        }

        // 指纹用「真正入账的正文」。不能把「[N条]支付宝」这种没金额的摘要前缀记进去，
        // 否则下一次聚合刷新会把新的一笔也跳过。
        val refundNotice = RefundReconciler.isRefundText(text) || RefundReconciler.isFreightInsuranceOrClaim(text)
        // 群组或聊天应用的 extras 可能混有私信。只保留匹配的账务短语，不保存发信人或整段正文。
        val summary = platformRefund?.let { "${it.channelHint}退款金额 ¥${CurrencyUtil.fixed(it.amount)}" }
            ?: diagnosticSummary(packageName, text)
        fun diagnostic(status: String, detail: String) {
            if (summary != null) scope.launch {
                RawCaptureLogStore.record(applicationContext, "通知", packageName, summary, status, detail)
            }
        }
        val noticeKeys = buildList {
            add(noticeFingerprint(sbn.key, text, eventTime))
            if (rawText != text && NotificationParser.looksLikeLedgerChild(rawText)) {
                add(noticeFingerprint(sbn.key, rawText, eventTime))
            }
            adoptedChildKey?.let { childKey ->
                add(noticeFingerprint(childKey, text, eventTime))
            }
        }.distinct()
        if (noticeKeys.any { ProcessedNoticeStore.isProcessed(applicationContext, it) }) {
            diagnostic("已去重合并", "重复推送")
            return
        }
        if (isStaleGroupedReplay(sbn, text)) {
            noticeKeys.forEach { ProcessedNoticeStore.mark(applicationContext, it) }
            return
        }

        // 聚合摘要：仅监控渠道且补全/原文已像真实账务时才解析，其它 App 的摘要一律跳过
        if (isGroupSummary && platformRefund == null) {
            val looksLikePay = NotificationParser.looksLikeLedgerChild(text) ||
                text.contains("已支付") || text.contains("付款") || text.contains("动账")
            if (!looksLikePay) {
                return
            }
        }

        // 信用卡消费已经记过，储蓄卡再还信用卡不能再记一笔
        if (NotificationParser.isCreditCardRepayment(text)) {
            diagnostic("已忽略", "信用卡还款")
            noticeKeys.forEach { ProcessedNoticeStore.mark(applicationContext, it) }
            return
        }

        // 白条 / 花呗 / 抖音月付等信贷支付：不记账，并记住金额以便忽略对应退款
        if (NotificationParser.isCreditProductPayment(text)) {
            diagnostic("已忽略", "信贷支付")
            if (NotificationParser.shouldRememberSkippedCredit(text)) {
                val cents = NotificationParser.looseAmountCents(text)
                if (cents != null) {
                    SkippedCreditStore.remember(applicationContext, packageName, cents)
                }
            }
            noticeKeys.forEach { ProcessedNoticeStore.mark(applicationContext, it) }
            return
        }

        // 营销 / 额度 / 物流 / 提现提醒等
        if (platformRefund == null && NotificationParser.isPromotionalOrNonPayment(text)) {
            diagnostic("已忽略", "营销或非动账通知")
            return
        }

        // 判断是否包含收入或支出关键词
        val hasExpenseKeyword = EXPENSE_KEYWORDS.any { text.contains(it) }
        val hasIncomeKeyword = refundNotice || INCOME_KEYWORDS.any { text.contains(it) }

        val isShopping = NotificationParser.platformName(packageName) != null

        // 已授权渠道中涉及银行卡的通知还需验证动账信号。
        val isBankRelated = isBankPkg ||
                text.contains("银行") || text.contains("工商") || text.contains("邮政") ||
                text.contains("工行") || text.contains("邮储") || text.contains("建设") ||
                text.contains("中国银行") || text.contains("农业") || text.contains("招商") ||
                text.contains("动账通知") || text.contains("交易提醒") ||
                text.contains("支付信息确认") || text.contains("储蓄卡") || text.contains("借记卡") ||
                Regex("尾号\\d{4}卡").containsMatchIn(text)

        // 银行类：必须有动账信号，禁止营销/余额/还款提醒误记
        if (platformRefund == null && isBankRelated &&
            !NotificationParser.hasBankLedgerSignal(text) &&
            !NotificationParser.hasStrongPaymentSignal(text)
        ) {
            diagnostic("已忽略", "缺少动账信号")
            return
        }

        val isAlipay = packageName == "com.eg.android.AlipayGphone"

        // 支付宝/抖音/电商：无明确支付确认时直接跳过（防企业号「每天5元干饭」）
        if (platformRefund == null && (isShopping || isAlipay) && !NotificationParser.hasStrongPaymentSignal(text)) {
            return
        }

        if (!hasExpenseKeyword && !hasIncomeKeyword) {
            // 银行动账截断可能只有「支出(...)35」；其它仍需关键词或强信号
            if (isShopping || isAlipay || !hasAmount(text)) return
        }

        val parsed = platformRefund ?: NotificationParser.parse(title, content, packageName) { FxRates.getRate(applicationContext, it) }
        if (parsed == null) {
            diagnostic("解析失败", "未识别金额或支付方向")
            if (summary != null && isDebugEnabled()) {
                mainHandler.post {
                    if (!scope.isActive) return@post
                    android.widget.Toast.makeText(
                        applicationContext,
                        "未能识别：${summary.take(28)}",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
            return
        }

        val amountCents = CurrencyUtil.toCents(parsed.amount)
        val route = RefundReconciler.route(parsed.type, text)
        if (route == RefundReconciler.Route.SKIP) {
            diagnostic("已忽略", "退款未完成")
            return
        }
        val bookedAt = eventTime
        try {
            val possibleCredit = route == RefundReconciler.Route.REFUND &&
                !NotificationParser.refundLandsInBank(text) &&
                SkippedCreditStore.consumeRefund(applicationContext, packageName, amountCents)
            var confirmId: Long? = null
            val outcome = AutoCapture.record(applicationContext, parsed, text, bookedAt, noticeKeys, possibleCredit) {
                val similarPending = PendingConfirmStore.findSimilar(
                    applicationContext,
                    amountCents,
                    parsed.type,
                    parsed.merchant,
                    parsed.paymentMethod,
                    bookedAt,
                    parsed.channelHint,
                    parsed.currency,
                )
                if (shouldAskConfirm(parsed)) {
                    if (similarPending != null) {
                        return@record true
                    }
                    confirmId = PendingConfirmStore.put(
                        context = applicationContext,
                        amount = parsed.amount,
                        type = parsed.type,
                        merchant = parsed.merchant,
                        paymentMethod = parsed.paymentMethod,
                        notificationKey = DedupHelper.appendNoticeKeys(
                            null,
                            DedupHelper.withChannelHint(noticeKeys, parsed.channelHint, parsed.notifyOrigin),
                        ),
                        transactionTime = bookedAt,
                        reason = parsed.uncertainReason ?: "请再确认一次",
                        rawSnippet = parsed.rawSnippet,
                        channelHint = parsed.channelHint,
                        notifyOrigin = parsed.notifyOrigin,
                        currency = parsed.currency,
                        originalAmount = parsed.originalAmount,
                        exchangeRate = parsed.exchangeRate,
                    )
                    return@record true
                }

                // 银行通知已经能确定入账时，撤掉收银台那条还没确认的重复弹窗
                if (similarPending != null) {
                    PendingConfirmStore.remove(applicationContext, similarPending.id)
                    val pendingId = similarPending.id
                    mainHandler.post {
                        NotificationStyle.cancelConfirm(
                            applicationContext,
                            pendingId
                        )
                    }
                }

                false
            }
            diagnostic(outcome.status, outcome.detail)
            val pendingId = confirmId
            if (pendingId != null) {
                mainHandler.post { if (scope.isActive) showConfirmUi(pendingId, parsed) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnostic("解析失败", "保存失败")
            Log.e(TAG, "Failed to save transaction", e)
        }
    }

    private suspend fun handleAmountlessRefund(packageName: String, wallet: String, title: String) {
        val context = applicationContext
        fun log(status: String, detail: String) =
            RawCaptureLogStore.record(context, "通知", packageName, title, status, detail)
        val now = System.currentTimeMillis()
        val prefs = OverlayPrefs(context)
        val zone = ZoneId.systemDefault()
        val start = if (prefs.autoOffsetWindowMinutes == 1440) {
            Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        } else now - 30 * 60_000L
        val result = try {
            RefundReconciler.processAmountlessRefund(AppDatabase.getInstance(context), wallet, now,
                prefs.autoOffsetUniqueRecentRefund, start)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            log("解析失败", "自动冲减失败，请手动核对")
            FloatingWindowService.showQuickRefund(context, wallet, title)
            return
        }
        when (result.action) {
            RefundReconciler.AmountlessAction.SUPPRESS_RECENT_REFUND ->
                log("已去重合并", "近期已通过电商/银行自动冲减，跳过无金额提醒")
            RefundReconciler.AmountlessAction.AUTO_OFFSET_SINGLE -> {
                log("已冲减退款", "无金额通知命中近期唯一消费，已自动冲减")
                FloatingWindowService.showRefundResult(context, requireNotNull(result.refund), result.original,
                    autoOffsetWallet = wallet)
            }
            RefundReconciler.AmountlessAction.SHOW_PICKER -> {
                log("无金额退款提醒", "请核对近期消费或打开退款详情")
                FloatingWindowService.showQuickRefund(context, wallet, title)
            }
        }
    }

    /** 设置：模糊需确认（默认开）；或全部自动记账都确认 */
    private fun shouldAskConfirm(parsed: ParsedPayment): Boolean {
        val prefs = getSharedPreferences("smart_ledger", MODE_PRIVATE)
        if (prefs.getBoolean("confirm_all_auto", false)) return true
        // 截断金额不能按残缺数字静默入账，即使用户关掉了「模糊账单需确认」
        if (NotificationParser.mustConfirmParsed(parsed.amountUnclear, parsed.uncertainReason)) return true
        if (!prefs.getBoolean("confirm_uncertain", true)) return false
        return parsed.confidence == ParseConfidence.UNCERTAIN
    }

    private fun showConfirmUi(pendingId: Long, parsed: ParsedPayment) {
        val shown = parsed.uncertainReason
        NotificationStyle.notifyNeedsConfirm(
            applicationContext,
            pendingId,
            parsed.amount,
            parsed.paymentMethod,
            shown
        )
        try {
            val intent = android.content.Intent(
                applicationContext,
                com.smartledger.ConfirmPaymentActivity::class.java
            ).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(com.smartledger.ConfirmPaymentActivity.EXTRA_PENDING_ID, pendingId)
            }
            startActivity(intent)
        } catch (e: Exception) {
            // 部分机型后台禁弹 Activity：仍可通过「待确认」通知点开
            Log.w(TAG, "Confirm activity blocked, use notification tap", e)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {}

    /**
     * 从通知 extras 中提取完整的标题和正文
     * 兼容把金额放在 EXTRA_BIG_TEXT / EXTRA_TEXT_LINES 的通知
     */
    private fun notificationTitle(extras: android.os.Bundle): String {
        // 标题：优先 EXTRA_TITLE，其次 EXTRA_TITLE_BIG
        return (
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
                ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim()
                ?: ""
        )
    }

    private fun extractNotificationText(extras: android.os.Bundle): Pair<String, String> {
        val title = notificationTitle(extras)
        // 正文：按优先级收集各字段，去重拼接
        val parts = mutableListOf<String>()

        fun addIfNew(text: CharSequence?) {
            val trimmed = text?.toString()?.trim() ?: return
            if (trimmed.isEmpty()) return
            // 查找已存在且与新文本有包含关系的条目
            val existingIndex = parts.indexOfFirst { it.contains(trimmed) || trimmed.contains(it) }
            if (existingIndex >= 0) {
                // 新文本更长 → 替换旧的短文本（保留信息量更大的版本）
                if (trimmed.length > parts[existingIndex].length) {
                    parts[existingIndex] = trimmed
                }
                // 新文本更短或相同 → 跳过
            } else {
                parts.add(trimmed)
            }
        }

        // a) EXTRA_TEXT（标准正文）
        addIfNew(extras.getCharSequence(Notification.EXTRA_TEXT))
        // b) EXTRA_BIG_TEXT（展开后的长文本）
        addIfNew(extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        // c) EXTRA_TEXT_LINES（CharSequence[]，逐行拼接）
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        if (lines != null) {
            for (line in lines) {
                addIfNew(line)
            }
        }
        // d) EXTRA_SUB_TEXT / SUMMARY
        addIfNew(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        addIfNew(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))
        // e) EXTRA_INFO_TEXT
        addIfNew(extras.getCharSequence(Notification.EXTRA_INFO_TEXT))
        // f) MessagingStyle 消息列表
        try {
            @Suppress("DEPRECATION")
            val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (messages != null) {
                for (msg in messages) {
                    if (msg is android.os.Bundle) {
                        addIfNew(msg.getCharSequence("text"))
                    }
                }
            }
        } catch (_: Exception) {
        }

        val content = parts.joinToString(" ")

        return title to content
    }

    private data class NoticeText(
        val title: String,
        val content: String,
        val text: String,
    )

    private data class EnrichedPayText(
        val title: String,
        val content: String,
        val eventTime: Long,
        val childKey: String,
    )

    /**
     * 与 [onNotificationPosted] 使用同一套标题/正文/ticker 拼接，
     * 这样子通知的指纹和摘要补全时算出的指纹一致。
     */
    private fun normalizedTextOf(sbn: StatusBarNotification): NoticeText? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null
        if (isSmsAppPackage(sbn.packageName)) {
            val title = notificationTitle(extras)
            if (!isBankSmsCandidate(title)) return null
            // 只取单条短信，不拼接历史消息、跨会话摘要或 SIM 卡标签。
            @Suppress("DEPRECATION")
            val latest = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? android.os.Bundle
            val content = latest?.getCharSequence("text")
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull()
            val body = content?.toString()?.trim().orEmpty()
            return NoticeText(title, body, body.ifBlank { notification.tickerText?.toString().orEmpty() })
        }
        var (title, content) = extractNotificationText(extras)
        val ticker = notification.tickerText?.toString()?.trim().orEmpty()
        if (ticker.isNotBlank() && !content.contains(ticker) && !title.contains(ticker)) {
            content = if (content.isBlank()) ticker else "$content $ticker"
        }
        val text = NotificationParser.normalizeNotificationText("$title $content")
        return NoticeText(title, content, text)
    }

    // 同一个通知槽可能先后承载多笔同额退款，摘要和子通知也必须使用相同的指纹规则。
    private fun noticeFingerprint(key: String, text: String, eventTime: Long): String {
        val timed = RefundReconciler.isRefundText(text) || RefundReconciler.isFreightInsuranceOrClaim(text)
        return ProcessedNoticeStore.fingerprint(if (timed) "$key:$eventTime" else key, text)
    }

    /**
     * 分组摘要在下午被刷新时，不能把早上还留在通知栏里的那笔金额再抄进来。
     * 只有「还没记过、且和这条摘要几乎同时」的子通知才能用来补全。
     */
    private fun acceptLedgerChild(
        child: StatusBarNotification,
        summary: StatusBarNotification,
    ): EnrichedPayText? {
        val extracted = normalizedTextOf(child) ?: return null
        if (!NotificationParser.looksLikeLedgerChild(extracted.text)) return null
        val now = System.currentTimeMillis()
        val childEvent = DedupHelper.stableEventTime(child.postTime, child.notification.`when`, now)
        val fp = noticeFingerprint(child.key, extracted.text, childEvent)
        if (ProcessedNoticeStore.isProcessed(applicationContext, fp)) {
            return null
        }
        val summaryEvent = DedupHelper.stableEventTime(summary.postTime, summary.notification.`when`, now)
        val close = kotlin.math.abs(childEvent - summaryEvent) <= DedupHelper.CROSS_CHECKOUT_WINDOW_MS ||
            kotlin.math.abs(child.postTime - summary.postTime) <= DedupHelper.CROSS_CHECKOUT_WINDOW_MS
        if (!close) {
            return null
        }
        return EnrichedPayText(
            title = extracted.title,
            content = extracted.content,
            eventTime = childEvent,
            childKey = child.key,
        )
    }

    /**
     * 通知栏里只剩下已经记过账的子通知，摘要却又被刷了一遍。
     * 这种刷新不是新的一笔付款。
     */
    private fun isStaleGroupedReplay(sbn: StatusBarNotification, text: String): Boolean {
        val notification = sbn.notification ?: return false
        val grouped = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 ||
            NotificationParser.looksLikeGroupedSummary(text)
        if (!grouped || !isMonitoredPackage(sbn.packageName)) return false
        val active = try {
            activeNotifications ?: return false
        } catch (e: Exception) {
            Log.w(TAG, "activeNotifications unavailable", e)
            return false
        }
        val children = active.filter {
            it.packageName == sbn.packageName &&
                it.key != sbn.key &&
                (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
        }
        val ledger = children.mapNotNull { child ->
            val extracted = normalizedTextOf(child) ?: return@mapNotNull null
            if (!NotificationParser.looksLikeLedgerChild(extracted.text)) return@mapNotNull null
            child to extracted.text
        }
        if (ledger.isEmpty()) return false
        val now = System.currentTimeMillis()
        val summaryEvent = DedupHelper.stableEventTime(sbn.postTime, notification.`when`, now)
        val hasFresh = ledger.any { (child, childText) ->
            val childEvent = DedupHelper.stableEventTime(child.postTime, child.notification.`when`, now)
            val fp = noticeFingerprint(child.key, childText, childEvent)
            if (ProcessedNoticeStore.isProcessed(applicationContext, fp)) return@any false
            kotlin.math.abs(childEvent - summaryEvent) <= DedupHelper.CROSS_CHECKOUT_WINDOW_MS
        }
        if (hasFresh) return false
        return ledger.any { (child, childText) ->
            val childEvent = DedupHelper.stableEventTime(child.postTime, child.notification.`when`, now)
            val fp = noticeFingerprint(child.key, childText, childEvent)
            ProcessedNoticeStore.isProcessed(applicationContext, fp) &&
                sameNoticeBody(text, childText)
        }
    }

    private fun sameNoticeBody(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        if (a == b) return true
        val short = if (a.length <= b.length) a else b
        val long = if (a.length <= b.length) b else a
        return short.length >= 6 && long.contains(short)
    }

    /**
     * 从同组 / 同包最近活跃通知中找出带真实账务金额的子通知。
     * 适用于支付宝聚合、银行 App 折叠动账、云闪付/电商收银台等。
     *
     * 注意：部分机型上摘要与子通知的 groupKey 不一致，不能仅依赖同组匹配。
     * 已入账或早于本条摘要数分钟的子通知一律不用，避免把早上的金额抄进下午的新通知。
     */
    private fun enrichPaymentTextFromGroup(sbn: StatusBarNotification): EnrichedPayText? {
        val active = try {
            activeNotifications ?: return null
        } catch (e: Exception) {
            Log.w(TAG, "activeNotifications unavailable", e)
            return null
        }
        val groupKey = sbn.groupKey
        val notifGroup = sbn.notification.group
        val children = active
            .asSequence()
            .filter { it.packageName == sbn.packageName }
            .filter { it.key != sbn.key }
            .filter { (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            .sortedByDescending { child ->
                DedupHelper.stableEventTime(
                    child.postTime,
                    child.notification.`when`,
                    System.currentTimeMillis()
                )
            }
            .toList()

        fun pickFrom(list: List<StatusBarNotification>): EnrichedPayText? {
            for (child in list) {
                val accepted = acceptLedgerChild(child, sbn) ?: continue
                return accepted
            }
            return null
        }

        val sameGroup = children.filter { child ->
            (!groupKey.isNullOrBlank() && child.groupKey == groupKey) ||
                (!notifGroup.isNullOrBlank() && child.notification.group == notifGroup)
        }
        pickFrom(sameGroup)?.let { return it }

        // 回退：同包、交易时间接近的子通知（覆盖 groupKey 不一致）。过旧的不采用。
        val now = System.currentTimeMillis()
        val summaryEvent = DedupHelper.stableEventTime(sbn.postTime, sbn.notification.`when`, now)
        val recent = children.filter { child ->
            val childEvent = DedupHelper.stableEventTime(child.postTime, child.notification.`when`, now)
            kotlin.math.abs(childEvent - summaryEvent) <= DedupHelper.CROSS_CHECKOUT_WINDOW_MS
        }
        pickFrom(recent)?.let { return it }

        return null
    }

    private fun diagnosticSummary(pkg: String, text: String): String? {
        if (!isMonitoredPackage(pkg) || Regex("验证码|动态码|校验码|密码|口令").containsMatchIn(text)) return null
        if (pkg in BANK_PACKAGES && !pkg.contains("cmbchina")) return text.take(160)
        if (!NotificationParser.looksLikeLedgerChild(text)) return null
        val signal = Regex("退款到账通知|退款成功|退款金额|已退款|退款|退货|退回|冲正|撤销|已支付|已付款|付款成功|支付成功|付款|支出|收入|到账|转账|收款|扣款|消费|入账|支付了")
            .find(text)?.value ?: return null
        val money = Regex("(?:¥|USD|[$]|HKD|EUR|GBP)\\s*[\\d,.]+|[\\d,.]+\\s*元").find(text)?.value
        return listOfNotNull(signal, money).joinToString(" ")
    }

    private fun isDebugEnabled(): Boolean {
        return getSharedPreferences("smart_ledger", MODE_PRIVATE).getBoolean("debug_toasts", false)
    }
}
