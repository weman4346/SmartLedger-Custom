package com.smartledger.service

import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.data.db.entity.Transaction
import com.smartledger.util.CurrencyUtil
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class CaptureSimulatorTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDate.of(2026, 1, 31).atStartOfDay(zone).toInstant().toEpochMilli() + 777L

    private fun wechat(event: SmsPart) = NotificationParser.parse("微信支付", event.body, event.sender)!!

    @Test fun dualChannelCoffeeHasTwoMatchingSignatures() {
        val (wallet, bank) = CaptureSimulator.events(CaptureScenario.COFFEE, now, zone)
        val pay = wechat(wallet)
        val sms = parseSmsEvent(bank.sender, bank.body, bank.timestamp)!!
        assertEquals("瑞幸咖啡", pay.merchant)
        assertEquals(35.5, pay.amount, 0.0)
        assertTrue(DedupHelper.paymentsAreDuplicate(
            DedupHelper.PaymentSignature(CurrencyUtil.toCents(pay.amount), pay.type, pay.merchant,
                pay.paymentMethod, wallet.timestamp, pay.channelHint, pay.notifyOrigin),
            DedupHelper.PaymentSignature(CurrencyUtil.toCents(sms.amount), sms.type, sms.merchant,
                sms.paymentMethod, bank.timestamp, sms.channelHint, DedupHelper.ORIGIN_BANK_SMS)
        ))
    }

    @Test fun simulatedSubscriptionUsesConfiguredRateAndLocalCategory() {
        val event = CaptureSimulator.events(CaptureScenario.SUBSCRIPTION, now, zone).single()
        val pay = parseSmsEvent(event.sender, event.body, event.timestamp) { 7.15 }!!
        assertEquals(143.0, pay.amount, 0.0)
        assertEquals("$20.00 USD", CurrencyUtil.foreignLabel(pay.currency, pay.originalAmount))
        val categories = listOf(Category(1, "AI与软件订阅", "AutoAwesome", 0, "expense"))
        assertEquals(1L, SmartCategorizer.categorize(pay.merchant, pay.paymentMethod, null, categories))
    }

    @Test fun refundSamplesMatchOriginalAndOnlyWithinTheirOwnRun() {
        val monthStart = LocalDate.of(2026, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        for (scenario in listOf(CaptureScenario.CROSS_MONTH, CaptureScenario.PARTIAL)) {
            val events = CaptureSimulator.events(scenario, now, zone)
            val original = wechat(events.first())
            val credit = wechat(events[1])
            assertEquals("expense", original.type)
            assertEquals(RefundReconciler.Route.REFUND, RefundReconciler.route(credit.type, events[1].body))
            assertFalse(credit.amountUnclear)
            val tx = Transaction(id = 1, amount = original.amount, type = original.type, merchant = original.merchant,
                paymentMethod = original.paymentMethod, transactionTime = events.first().timestamp,
                source = "auto", notificationKey = "tx,sim:abc,ch:微信")
            val refund = RefundRecord(amount = credit.amount, merchant = credit.merchant, paymentMethod = credit.paymentMethod,
                channelHint = credit.channelHint, refundTime = events[1].timestamp, noticeKeys = "ref,sim:abc,ow:1")
            val real = tx.copy(id = 2, notificationKey = "tx2,ch:微信")
            val other = tx.copy(id = 3, notificationKey = "tx3,sim:def")
            val linked = RefundReconciler.assignOriginal(listOf(real, tx, other), refund)
            assertEquals(1L, linked.originalTransactionId)
            assertNull(RefundReconciler.assignOriginal(listOf(tx, other), refund.copy(noticeKeys = "real")).originalTransactionId)
            val net = RefundReconciler.withRefunds(tx, listOf(linked)).netAmount
            if (scenario == CaptureScenario.CROSS_MONTH) {
                assertTrue(tx.transactionTime < monthStart)
                assertTrue(refund.refundTime >= monthStart)
                assertEquals(12 * 3_600_000L, events.last().timestamp - refund.refundTime)
                val bank = events.last()
                val parsed = parseSmsEvent(bank.sender, bank.body, bank.timestamp)!!
                val late = RefundRecord(amount = parsed.amount, paymentMethod = parsed.paymentMethod,
                    channelHint = parsed.channelHint, refundTime = bank.timestamp, noticeKeys = "sms,sim:abc,os:1")
                assertEquals(linked, RefundReconciler.findDuplicateRefund(listOf(linked), late))
                assertNull(RefundReconciler.findDuplicateRefund(listOf(linked), late.copy(noticeKeys = "sms,os:1")))
                assertEquals(0.0, net, 0.0)
            } else assertEquals(135.0, net, 0.0)
        }
    }
}
