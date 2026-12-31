package com.smartledger.service

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.FxRates
import com.smartledger.util.RawCaptureLogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

class PaymentAccessibilityService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = Channel<String>(Channel.CONFLATED)
    private val seen = mutableMapOf<String, Long>()

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            for (pkg in changes) {
                val wallet = AccessibilityRefundParser.wallet(pkg) ?: continue
                val cards = runCatching {
                    val selected = readWindow(pkg)
                    AccessibilityRefundParser.parseSelected(wallet, selected, System.currentTimeMillis()) {
                        FxRates.getRate(applicationContext, it)
                    }
                }.getOrNull() ?: continue
                val now = SystemClock.elapsedRealtime()
                seen.entries.removeAll { now - it.value >= 3_000 }
                for (card in cards) {
                    if (seen.put(card.fingerprint, now) != null ||
                        ProcessedNoticeStore.isProcessed(applicationContext, card.fingerprint)) continue
                    val summary = "${card.channelHint}退款金额 ¥${CurrencyUtil.fixed(card.amount)}"
                    try {
                        // 固定退款路由，屏幕原文绝不进入普通流水或 AI 分类。
                        val outcome = AutoCapture.record(applicationContext, card.payment(), "退款成功",
                            card.refundTime, listOf(card.fingerprint))
                        RawCaptureLogStore.record(applicationContext, "无障碍", pkg, summary, outcome.status, outcome.detail)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        seen.remove(card.fingerprint)
                        RawCaptureLogStore.record(applicationContext, "无障碍", pkg, summary, "解析失败", "退款保存失败")
                    }
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == "com.tencent.mm" || pkg.startsWith("com.tencent.mm.")) return
        if ((event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) || event.isPassword) return
        if (AccessibilityRefundParser.wallet(pkg) != null) changes.trySend(pkg)
    }

    @Suppress("DEPRECATION")
    private fun readWindow(pkg: String): AccessibilityRefundParser.CardLines {
        val lines = AccessibilityRefundParser.CardLines()
        val shopping = DedupHelper.isShoppingPlatform(AccessibilityRefundParser.wallet(pkg))
        val root = rootInActiveWindow ?: return lines
        var remaining = 600
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            try {
                if (node.packageName?.toString() != pkg || node.isPassword || node.isEditable) return
                if (node.isVisibleToUser) {
                    val value = node.text?.takeIf { it.isNotBlank() } ?: node.contentDescription
                    if (value != null && value.length in 1..1024) lines.accept(value)
                }
                if (depth >= 40) return
                for (index in 0 until node.childCount) {
                    if (--remaining < 0 || (shopping && lines.unsafeShoppingScreen)) break
                    node.getChild(index)?.let { visit(it, depth + 1) }
                }
            } finally {
                node.recycle()
            }
        }
        visit(root, 0)
        return lines
    }

    override fun onInterrupt() { changes.tryReceive() }

    override fun onDestroy() {
        changes.close()
        scope.cancel()
        super.onDestroy()
    }
}
