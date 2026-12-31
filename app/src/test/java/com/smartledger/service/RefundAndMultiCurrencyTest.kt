package com.smartledger.service

import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.RefundReconciler.Decision
import com.smartledger.service.RefundReconciler.Route
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.FxRates
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class RefundAndMultiCurrencyTest {
    private val hour = 3_600_000L
    private val now = 1_800_000_000_000L
    private val categories = listOf(
        Category(1, "AI与软件订阅", "AutoAwesome", 0, "expense"),
        Category(2, "购物", "ShoppingBag", 0, "expense"),
        Category(3, "赔付/运费险", "VerifiedUser", 0, "income"),
    )

    private fun expense(amount: Double, id: Long = 1, time: Long = now - hour) = Transaction(
        id = id, amount = amount, type = "expense", merchant = "京东商城",
        paymentMethod = "微信", transactionTime = time, source = "auto",
    )

    private fun refund(amount: Double, time: Long = now) = RefundRecord(
        amount = amount, merchant = "京东商城", paymentMethod = "微信", channelHint = "微信",
        refundTime = time, noticeKeys = "wallet-$time,ow:1,ch:微信"
    )

    private fun smsRefund(amount: Double, time: Long) = RefundRecord(
        amount = amount, paymentMethod = "交通银行", channelHint = "财付通", refundTime = time,
        noticeKeys = "sms-$time,os:1,ch:微信"
    )

    @Test
    fun wechatAndBocomExpenseKeepMerchantAndBank() {
        val pay = NotificationParser.parse("微信支付", "向瑞幸咖啡付款¥35.50", "com.tencent.mm")!!
        val sms = parseSmsEvent(
            "95559", "【交通银行】您尾号1234卡2026年12月28日财付通支出35.50元，余额1200.00元。", now + 10_000
        )!!
        val wallet = DedupHelper.PaymentSignature(
            CurrencyUtil.toCents(pay.amount), pay.type, pay.merchant, pay.paymentMethod,
            now, pay.channelHint, pay.notifyOrigin
        )
        val bank = DedupHelper.PaymentSignature(
            CurrencyUtil.toCents(sms.amount), sms.type, sms.merchant, sms.paymentMethod,
            sms.timestamp, sms.channelHint, DedupHelper.ORIGIN_BANK_SMS
        )
        assertEquals("expense", sms.type)
        assertTrue(DedupHelper.paymentsAreDuplicate(wallet, bank))
        assertEquals("瑞幸咖啡", DedupHelper.chooseMerchant(wallet.merchant, bank.merchant))
        assertEquals("交通银行", DedupHelper.chooseMethod(wallet.paymentMethod, bank.paymentMethod))
        assertEquals(200.0, parseSmsEvent("95559", "网联支出200.00元，余额80元", now)!!.amount, 0.0)
    }

    @Test
    fun fullRefundAndDelayedBankCreditOnlyOffsetOnce() {
        val original = expense(120.0)
        val text = "退款成功120.00元，商户京东商城"
        val wallet = NotificationParser.parse("微信支付", text, "com.tencent.mm")!!
        assertEquals(Route.REFUND, RefundReconciler.route(wallet.type, text))
        val record = RefundReconciler.assignOriginal(listOf(original), refund(wallet.amount))
        assertEquals("linked", record.status)
        val body = "【交通银行】您尾号1234卡财付通退货入账120.00元，余额300元"
        val bank = parseSmsEvent("95559", body, now + 12 * hour)!!
        assertEquals(Route.REFUND, RefundReconciler.route(bank.type, body))
        val credit = smsRefund(bank.amount, bank.timestamp).copy(channelHint = bank.channelHint)
        val rows = mutableListOf(record)
        val old = RefundReconciler.findDuplicateRefund(rows, credit)
        if (old == null) rows.add(credit) else rows[0] = RefundReconciler.mergeRefund(old, credit)
        val merged = rows.single()
        assertEquals("交通银行", merged.paymentMethod)
        assertEquals("京东商城", merged.merchant)
        assertTrue(DedupHelper.hasBothSides(merged.noticeKeys))
        val result = RefundReconciler.withRefunds(original, rows)
        assertEquals("expense", result.type)
        assertEquals(120.0, result.refundedAmount, 0.0)
        assertEquals("full", result.refundStatus)
        assertEquals(0.0, result.netAmount, 0.0)
    }

    @Test
    fun partialRefundsRecomputeAfterDeletionOrAmountEdit() {
        val original = expense(200.0)
        val sms = parseSmsEvent("95559", "财付通退款入账65.00元", now)!!
        val first = RefundReconciler.assignOriginal(listOf(original), smsRefund(sms.amount, now))
        val partial = RefundReconciler.withRefunds(original, listOf(first))
        val second = RefundReconciler.assignOriginal(listOf(partial), refund(35.0, now + hour))
        val rows = listOf(first, second)
        val result = RefundReconciler.withRefunds(original, rows)
        assertEquals(100.0, result.refundedAmount, 0.0)
        assertEquals(100.0, result.netAmount, 0.0)
        assertEquals("partial", result.refundStatus)
        assertEquals("full", RefundReconciler.withRefunds(result.copy(amount = 90.0), rows).refundStatus)
        assertEquals(135.0, RefundReconciler.withRefunds(result, listOf(first)).netAmount, 0.0)
        assertEquals("none", RefundReconciler.withRefunds(result, emptyList()).refundStatus)
        assertEquals("pending", RefundReconciler.assignOriginal(listOf(result), refund(101.0)).status)
    }

    @Test
    fun aprilRefundOffsetsOnlyMarchExpense() {
        fun day(month: Int, day: Int) = LocalDate.of(2026, month, day)
            .atStartOfDay().toInstant(ZoneOffset.ofHours(8)).toEpochMilli()
        val original = expense(200.0, time = day(3, 30))
        val credit = RefundReconciler.assignOriginal(listOf(original), refund(200.0, day(4, 2)))
        val ledger = listOf(RefundReconciler.withRefunds(original, listOf(credit)))
        fun total(month: Int) = ledger.filter {
            it.transactionTime in day(month, 1) until day(month + 1, 1)
        }.sumOf { it.netAmount }
        assertEquals(day(3, 30), ledger.single().transactionTime)
        assertEquals(0.0, total(3), 0.0)
        assertEquals(0.0, total(4), 0.0)
    }

    @Test
    fun cmbMastercardHonorsQuotedRmbBeforeConfiguredRate() {
        for (body in listOf(
            "【招商银行】您尾号5678的信用卡12月28日消费美元20.00，折合人民币约145.00元，商户OPENAI *CHATGPT SUBSCR。",
            "【招商银行】您尾号5678的万事达卡消费USD20.00 (OPENAI)。",
            "【招商银行】您尾号5678卡消费$20.00，商户CLAUDE.AI。",
        )) {
            val pay = parseSmsEvent("95555", body, now)!!
            assertEquals("招商银行", pay.paymentMethod)
            assertEquals("USD", pay.currency)
            assertEquals(20.0, pay.originalAmount!!, 0.0)
            assertEquals(145.0, pay.amount, 0.0)
            assertEquals(7.25, pay.exchangeRate, 0.0)
            assertEquals(1L, SmartCategorizer.categorize(pay.merchant, pay.paymentMethod, null, categories))
        }
        val quote = parseSmsEvent("95555", "消费USD20.00，约146.60元", now) { error("不应查汇率") }!!
        assertEquals(146.6, quote.amount, 0.0)
        assertEquals(7.33, quote.exchangeRate, 1e-9)
        assertEquals(140.0, parseSmsEvent("95555", "消费$20", now) { 7.0 }!!.amount, 0.0)
        assertEquals("CNY", parseSmsEvent("95555", "消费人民币20元", now)!!.currency)
    }

    @Test
    fun tiedOrdersStayPendingAndOnlyPositiveUniqueSignalLinks() {
        val orders = listOf(expense(50.0), expense(50.0, id = 2))
        val payment = refund(50.0)
        val tied = RefundReconciler.rankOriginalCandidates(orders, payment)
        assertEquals(Decision.AMBIGUOUS_PENDING, tied.decision)
        assertEquals(150, tied.candidates.first().score)
        val pending = RefundReconciler.assignOriginal(orders, payment)
        assertEquals("pending", pending.status)
        assertNull(pending.originalTransactionId)
        val other = orders.last().copy(merchant = "书店", paymentMethod = "支付宝")
        assertEquals(1L, RefundReconciler.rankOriginalCandidates(listOf(other, orders.first()), payment).originalId)
        assertEquals(Decision.UNMATCHED_PENDING,
            RefundReconciler.rankOriginalCandidates(listOf(other), refund(5.0)).decision)
        val outside = listOf(
            expense(50.0, time = now - 30 * 24 * hour - 1), expense(50.0, time = now + hour + 1),
            expense(50.0).copy(type = "income")
        )
        assertTrue(RefundReconciler.rankOriginalCandidates(outside, payment).candidates.isEmpty())
    }

    @Test
    fun freightClaimsAreIncomeEvenWithRefundWording() {
        for (word in listOf("运费险理赔", "退货运费险", "保险赔付", "理赔", "保费赔付")) {
            val text = "$word 10元已到账，退款成功"
            val parsed = NotificationParser.parse("微信支付", text, "com.tencent.mm")!!
            assertTrue(RefundReconciler.isFreightInsuranceOrClaim(text))
            assertFalse(RefundReconciler.isRefundText(text))
            assertEquals("income", parsed.type)
            assertEquals(Route.CLAIM, RefundReconciler.route(parsed.type, text))
            assertEquals(3L, SmartCategorizer.categorize(null, "微信", null, categories, "income", extraText = text))
        }
    }

    @Test
    fun multipartSmsKeepsSenderOrderAndEarliestTimeAndRespectsLearnedRule() {
        val parts = concatenateSmsParts(listOf(
            SmsPart("95555", "消费US", 9), SmsPart("95559", "网联支出200元", 11),
            SmsPart("95555", "D20.00，商户oPeNaI。", 5)
        ))
        assertEquals(2, parts.size)
        val first = parts.first()
        assertEquals(5L, first.timestamp)
        val pay = parseSmsEvent(first.sender, first.body, first.timestamp)!!
        assertEquals(145.0, pay.amount, 0.0)
        assertEquals(1L, SmartCategorizer.categorize(pay.merchant, null, null, categories))
        assertEquals(2L, SmartCategorizer.categorize(pay.merchant, null, null, categories,
            learnedRules = mapOf("oPeNaI" to 2L)))
        assertEquals(1L, SmartCategorizer.categorize("APPLE.COM/BILL", null, null, categories))
    }

    @Test
    fun refundOriginsAndFingerprintsRespectBothWindows() {
        val original = refund(30.0)
        fun duplicate(incoming: RefundRecord) = RefundReconciler.findDuplicateRefund(listOf(original), incoming)
        assertNotNull(duplicate(refund(30.0, now + 15_000)))
        assertNull(duplicate(refund(30.0, now + 15_001)))
        assertNull(duplicate(refund(30.0, now + hour)))
        assertNotNull(duplicate(original.copy(refundTime = now + hour)))
        val bank = smsRefund(30.0, now + 72 * hour)
        assertNotNull(duplicate(bank))
        assertNull(duplicate(bank.copy(refundTime = bank.refundTime + 1)))
        assertNull(duplicate(bank.copy(channelHint = "支付宝")))
        val app = bank.copy(noticeKeys = "bank,ob:1", refundTime = now)
        assertNotNull(RefundReconciler.findDuplicateRefund(listOf(app), bank))
        val paired = RefundReconciler.mergeRefund(original, bank)
        assertNull(RefundReconciler.findDuplicateRefund(listOf(paired), refund(30.0, now + hour)))
    }

    @Test
    fun fxSymbolsAndSettlementToleranceWorkForBothDirections() {
        for ((unit, code) in mapOf("HK$" to "HKD", "港币" to "HKD", "EUR" to "EUR", "欧元" to "EUR",
            "GBP" to "GBP", "英镑" to "GBP", "$" to "USD", "美元" to "USD", "USD" to "USD")) {
            val sms = parseSmsEvent("95555", "消费${unit}20.00", now)!!
            assertEquals(code, sms.currency)
            assertEquals(FxRates.defaultRate(code) * 20, sms.amount, 1e-8)
            for (pkg in listOf("cmb.pb", "com.tencent.mm", "com.eg.android.AlipayGphone")) {
                val pay = NotificationParser.parse("", "已支付${unit}20.00", pkg)!!
                assertEquals(code, pay.currency)
                assertEquals(sms.amount, pay.amount, 0.0)
            }
        }
        val fx = DedupHelper.PaymentSignature(10000, "expense", "OPENAI", "微信", now, currency = "USD")
        val cny = fx.copy(amountCents = 10300, currency = "CNY", paymentMethod = "招商银行")
        assertTrue(DedupHelper.paymentsAreDuplicate(fx, cny))
        assertTrue(DedupHelper.paymentsAreDuplicate(cny, fx))
        assertFalse(DedupHelper.paymentsAreDuplicate(fx, cny.copy(amountCents = 10301)))
        assertFalse(DedupHelper.paymentsAreDuplicate(fx.copy(currency = "CNY"), cny))
        val foreign = refund(100.0).copy(currency = "USD")
        assertNotNull(RefundReconciler.findDuplicateRefund(listOf(foreign), smsRefund(102.0, now + hour)))
        assertNull(RefundReconciler.findDuplicateRefund(listOf(foreign), smsRefund(104.0, now + hour)))
    }

    @Test
    fun uncreditedAndUnrelatedMessagesNeverOffsetExpenses() {
        for (text in listOf("退货无忧", "退款保障", "不退换", "申请退款中", "退款处理中", "退款失败")) {
            assertFalse(RefundReconciler.isRefundText(text))
            assertEquals(Route.SKIP, RefundReconciler.route("income", text))
        }
        assertTrue(RefundReconciler.isRefundText("退款处理中，退款已到账"))
        assertTrue(RefundReconciler.isRefundText("原路退回"))
        for (text in listOf("红包退回", "工资到账", "信用卡还款")) {
            assertEquals(Route.ORDINARY, RefundReconciler.route("income", text))
        }
    }
    @Test
    fun delayedSmsHasItsOwnShortDuplicateWindow() {
        val time = now + 12 * hour
        val merged = RefundReconciler.mergeRefund(refund(50.0), smsRefund(50.0, time))
        assertEquals(now, merged.refundTime)
        assertNotNull(RefundReconciler.findDuplicateRefund(listOf(merged), smsRefund(50.0, time + 5_000)))
        assertNull(RefundReconciler.findDuplicateRefund(listOf(merged), smsRefund(50.0, time + 60_000)))
    }

    @Test
    fun fxSurvivesConfirmationJournalReload() {
        PendingConfirmStore.resetForTest()
        try {
            PendingConfirmStore.putForTest(
                146.0, "expense", "OpenAI", "招商银行", "notice", now, null, null,
                currency = "USD", originalAmount = 20.0, exchangeRate = 7.3
            )
            PendingConfirmStore.reloadForTest()
            val item = PendingConfirmStore.listForTest().single()
            assertEquals("USD", item.currency)
            assertEquals(20.0, item.originalAmount!!, 0.0)
            assertEquals(7.3, item.exchangeRate, 0.0)
        } finally {
            PendingConfirmStore.resetForTest()
        }
    }

    @Test
    fun merchantNormalizationAndSettlementToleranceApplyToRemainingAmount() {
        val tx = expense(200.0).copy(
            refundedAmount = 55.0, currency = "USD", merchant = "OpenAI *ChatGPT", paymentMethod = null
        )
        val credit = refund(147.0).copy(merchant = "openai chatgpt")
        assertEquals(1L, RefundReconciler.assignOriginal(listOf(tx), credit).originalTransactionId)
        assertEquals("pending", RefundReconciler.assignOriginal(listOf(tx), credit.copy(amount = 150.0)).status)
        assertEquals("pending", RefundReconciler.assignOriginal(listOf(tx), credit, holdForReview = true).status)
    }
}
