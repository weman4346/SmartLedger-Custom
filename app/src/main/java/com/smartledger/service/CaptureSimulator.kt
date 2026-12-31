package com.smartledger.service

import android.content.Context
import com.smartledger.data.db.AppDatabase
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.FxRates
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class CaptureScenario(val title: String) {
    COFFEE("模拟微信 + 交行95559 双通道消费去重"),
    SUBSCRIPTION("模拟招行万事达 USD $20 OpenAI 订阅"),
    CROSS_MONTH("模拟微信 + 交行延迟退款冲销"),
    PARTIAL("模拟凑单部分退款"),
}

internal object CaptureSimulator {
    private const val HOUR = 3_600_000L

    // 使用相对月初的时间，让月底运行时原订单仍处于 30 天匹配窗口内。
    fun events(scenario: CaptureScenario, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<SmsPart> {
        val firstDay = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().withDayOfMonth(1)
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val offset = now % HOUR
        fun wechat(text: String, time: Long) = SmsPart("com.tencent.mm", text, time)
        return when (scenario) {
            CaptureScenario.COFFEE -> listOf(
                wechat("向瑞幸咖啡付款¥35.50", now),
                SmsPart("95559", "【交通银行】您尾号1234卡财付通支出35.50元，余额1200.00元。", now + 10_000)
            )
            CaptureScenario.SUBSCRIPTION -> listOf(
                SmsPart("95555", "【招商银行】您尾号5678的万事达卡消费USD20.00 (OPENAI)。", now)
            )
            CaptureScenario.CROSS_MONTH -> listOf(
                wechat("向京东商城付款¥120.00", firstDay - 2 * HOUR + offset),
                wechat("退款成功120.00元，商户京东商城", firstDay + offset),
                SmsPart("95559", "【交通银行】您尾号1234卡财付通退货入账120.00元，余额300元", firstDay + offset + 12 * HOUR)
            )
            CaptureScenario.PARTIAL -> listOf(
                wechat("向京东商城付款¥200.00", now),
                wechat("退款成功65.00元，商户京东商城", now + 60_000)
            )
        }
    }

    suspend fun run(context: Context, scenario: CaptureScenario): String = withContext(Dispatchers.IO) {
        val db = AppDatabase.getInstance(context)
        val run = "sim:${UUID.randomUUID()}"
        val results = events(scenario, System.currentTimeMillis()).map { event ->
            if (event.sender == "com.tencent.mm") {
                val text = NotificationParser.normalizeNotificationText("微信支付 ${event.body}")
                val payment = checkNotNull(NotificationParser.parse("微信支付", event.body, event.sender) {
                    FxRates.getRate(context, it)
                })
                val fingerprint = ProcessedNoticeStore.fingerprint("$run:${event.timestamp}", text)
                AutoCapture.record(context, payment, text, event.timestamp, listOf(fingerprint), simulation = run)
            } else {
                AutoCapture.sms(context, event, run)
            }
        }
        val id = results.first().txId ?: return@withContext "未识别模拟消费，请检查解析规则"
        val row = db.transactionDao().getById(id) ?: return@withContext "模拟账单已撤销"
        val amount = "¥${CurrencyUtil.fixed(row.amount)}"
        when (scenario) {
            CaptureScenario.COFFEE -> if (results.last().txId == id && DedupHelper.hasBothSides(row.notificationKey)) {
                "微信与交行合并为 1 笔 · ${row.merchant} $amount"
            } else "双通道未合并，请检查账单"
            CaptureScenario.SUBSCRIPTION -> {
                val category = row.categoryId?.let { db.categoryDao().getById(it)?.name } ?: "未分类"
                "${CurrencyUtil.foreignLabel(row.currency, row.originalAmount)} 折合 $amount · $category"
            }
            CaptureScenario.CROSS_MONTH, CaptureScenario.PARTIAL -> {
                val refunds = results.drop(1).mapNotNull { it.refund }
                val linked = db.refundDao().getByOriginalIdOnce(id).singleOrNull()
                when {
                    refunds.size != results.size - 1 -> "模拟退款未全部识别"
                    refunds.any { it.status == "pending" } -> "退款待关联，请在首页处理"
                    linked == null || refunds.any { it.id != linked.id } -> "退款未合并，请检查账单"
                    scenario == CaptureScenario.CROSS_MONTH ->
                        "微信与 12 小时后交行退款合并为 1 笔，上月冲减 ¥${CurrencyUtil.fixed(row.refundedAmount)}，净支出 ¥${CurrencyUtil.fixed(row.netAmount)}"
                    else -> "原 $amount · 已退 ¥${CurrencyUtil.fixed(row.refundedAmount)} · 净支出 ¥${CurrencyUtil.fixed(row.netAmount)}"
                }
            }
        }
    }
}
