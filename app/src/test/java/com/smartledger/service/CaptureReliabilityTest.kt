package com.smartledger.service

import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.data.db.entity.Transaction
import com.smartledger.util.FxRates
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class CaptureReliabilityTest {
    private val now = LocalDateTime.parse("2027-01-01T01:00:00").atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val tx = Transaction(42, 10.0, "expense", merchant = "书店", paymentMethod = "支付宝",
        source = "auto", transactionTime = now - 7_200_000)
    private fun refund(amount: Double) = RefundRecord(amount = amount, paymentMethod = "支付宝",
        refundTime = now, merchant = "书店", noticeKeys = "wallet,ow:1")

    @Test fun partialRefundUsesItsOwnFxAmountAndQuote() {
        for (code in listOf("JPY", "HKD", "USD", "EUR", "GBP")) {
            val body = "原消费${code}100.00（人民币720.00），本次退款金额：${code}20.00（人民币144.50）"
            val sms = parseSmsEvent("95555", body, now) { error("quoted") }!!
            val notice = NotificationParser.parse("招商银行", body, "cmb.pb") { error("quoted") }!!
            assertEquals("income", sms.type)
            assertEquals("income", notice.type)
            assertEquals(code, sms.currency)
            assertEquals(code, notice.currency)
            assertEquals(20.0, sms.originalAmount!!, 0.0)
            assertEquals(20.0, notice.originalAmount!!, 0.0)
            assertEquals(144.50, sms.amount, 0.0)
            assertEquals(144.50, notice.amount, 0.0)
        }
    }

    @Test fun partialCnyRefundWinsOverPurchaseInEitherOrder() {
        for (original in listOf("原消费USD20.00", "原消费100.00元")) {
            for (body in listOf("$original，退款成功３．２０元", "退款成功３．２０元，$original")) {
                val sms = parseSmsEvent("95555", body, now)!!
                val pay = NotificationParser.parse("招商银行", body, "cmb.pb")!!
                assertEquals(body, 3.2, sms.amount, 0.0)
                assertEquals(body, 3.2, pay.amount, 0.0)
                assertEquals("CNY", pay.currency)
                assertEquals("CNY", sms.currency)
            }
        }
    }

    @Test fun laterOriginalChargeCannotProvideTheRefundExchangeRate() {
        for (original in listOf("原消费USD100.00（人民币720.00）", "原支付USD50.00，折合人民币360元")) {
            val text = "退款成功USD2.00，$original"
            val sms = parseSmsEvent("95555", text, now) { 7.1 }!!
            val notice = NotificationParser.parse("招商银行", text, "cmb.pb") { 7.1 }!!
            assertEquals(14.2, notice.amount, 0.0)
            assertEquals(14.2, sms.amount, 0.0)
        }
    }

    @Test fun originalMerchantAndBareRefundLabelDoNotMakeAnExpense() {
        for (body in listOf("原消费(书店)100.00元，本次退款金额：20.00元", "原消费100.00元，本次退款金额：20.00")) {
            val sms = parseSmsEvent("95555", body, now)!!
            val notice = NotificationParser.parse("招商银行", body, "cmb.pb")!!
            assertEquals("income", notice.type)
            assertEquals("income", sms.type)
            assertEquals(20.0, notice.amount, 0.0)
            assertEquals(20.0, sms.amount, 0.0)
        }
    }

    @Test fun malformedRefundDoesNotFallBackToOriginalCharge() {
        for (body in listOf("原消费100.00元，退款金额：12.345元", "退款金额：人民币1.234元")) {
            assertNull(NotificationParser.parse("招商银行", body, "cmb.pb"))
            assertNull(parseSmsEvent("95555", body, now))
        }
    }

    @Test fun malformedSmsPrecisionIsNeverTruncated() {
        assertNull(parseSmsEvent("95555", "消费12.345元", now))
        assertNull(parseSmsEvent("95555", "退款人民币1,234.567元", now))
        assertEquals(12.34, parseSmsEvent("95555", "消费12.34，商户书店", now)!!.amount, 0.0)
    }

    @Test fun futureAccessibilityStampCannotOffsetAnOrder() {
        fun cards(stamp: String) = AccessibilityRefundParser.parse("com.eg.android.AlipayGphone",
            listOf("退款成功", "退款金额 ￥２．３０", "到账时间 $stamp"), now)
        assertTrue(cards("2028-01-01 01:00").isEmpty())
        assertTrue(cards("2027-01-01 01:01:01").isEmpty())
        assertEquals(2.3, cards("2027-01-01 01:01:00").single().amount, 0.0)
    }

    @Test fun oneCentRemainingIsPartialAndCanBeRefundedAcrossNewYear() {
        val first = RefundReconciler.assignOriginal(listOf(tx), refund(9.99))
        val partial = RefundReconciler.withRefunds(tx, listOf(first))
        assertEquals("partial", partial.refundStatus)
        assertEquals(0.01, partial.netAmount, 1e-9)
        val last = RefundReconciler.assignOriginal(listOf(partial), refund(0.01))
        assertEquals(tx.id, last.originalTransactionId)
        val full = RefundReconciler.withRefunds(tx, listOf(first, last))
        assertEquals("full", full.refundStatus)
        assertEquals(tx.transactionTime, full.transactionTime)
        assertEquals("pending", RefundReconciler.assignOriginal(listOf(tx), refund(10.01)).status)
    }

    @Test fun distinctCentsAreNotDuplicateCreditsOrExactMatches() {
        val other = refund(9.99).copy(noticeKeys = "bank,os:1")
        assertNull(RefundReconciler.findDuplicateRefund(listOf(refund(10.0)), other))
        val exact = tx.copy(id = 2, amount = 9.99)
        assertEquals(2L, RefundReconciler.rankOriginalCandidates(listOf(tx, exact), other).originalId)
    }

    @Test fun unrelatedForeignCurrenciesCannotMergeAtSameCnyValue() {
        val usd = DedupHelper.PaymentSignature(1000, "expense", "书店", "支付宝", now, currency = "USD")
        assertFalse(DedupHelper.paymentsAreDuplicate(usd, usd.copy(currency = "GBP")))
        val eur = refund(10.0).copy(currency = "EUR")
        assertNull(RefundReconciler.findDuplicateRefund(listOf(eur), eur.copy(currency = "JPY")))
        assertNull(RefundReconciler.assignOriginal(listOf(tx.copy(currency = "HKD")), eur).originalTransactionId)
        assertTrue(DedupHelper.paymentsAreDuplicate(usd, usd.copy(currency = "CNY", amountCents = 1030)))
        for (code in listOf("JPY", "HKD", "USD", "EUR", "GBP")) {
            assertEquals(1.01, FxRates.convertToCny(1.0, code, 1.005), 0.0)
        }
    }

    @Test fun listenerPackageAndClassMustBelongToOneEntry() {
        val pkg = "com.smartledger"
        val cls = ".service.PaymentNotificationListener"
        fun matches(flat: String) = ListenerRecovery.secureListContainsListener(flat, pkg)
        assertFalse(matches("$pkg/.Other:other/other$cls"))
        assertFalse(matches("$pkg.clone/$pkg$cls"))
        assertFalse(matches("$pkg/$pkg${cls}Copy"))
        assertTrue(matches("other/.Other:$pkg/$cls"))
        assertTrue(matches("$pkg/$pkg$cls"))
    }

    @Test fun damagedPendingValuesDoNotPoisonTheNextCapture() {
        PendingConfirmStore.resetForTest()
        try {
            fun row(id: Int, amount: String, type: String = "expense") =
                listOf("$id", amount, type, "Shop", "Bank", "fp", "$now", "", "", "", "", "USD", "NaN", "Infinity")
                    .joinToString("\t")
            PendingConfirmStore.loadJournalForTest(listOf(row(1, "NaN"), row(2, "Infinity"), row(3, "-2"),
                row(4, "2", "invalid"), row(5, "0"), row(6, "1.23")).joinToString("\n"))
            val pending = PendingConfirmStore.listForTest()
            assertEquals(listOf(6L, 5L), pending.map { it.id })
            val ok = PendingConfirmStore.bulkBookable(pending + pending.first().copy(amount = Double.POSITIVE_INFINITY)).single()
            assertNull(ok.originalAmount)
            assertEquals(1.0, ok.exchangeRate, 0.0)
        } finally {
            PendingConfirmStore.resetForTest()
        }
    }

    @Test fun slowOrMalformedNoticeCannotReorderOrStopLaterEvents() = runBlocking {
        val lifecycle = SupervisorJob()
        val completed = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val sequence = mutableListOf<Int>()
        val errors = mutableListOf<String>()
        val queue = NoticeQueue<Int>(CoroutineScope(lifecycle + Dispatchers.IO), { errors.add(it.message.orEmpty()) }) {
            if (it == 0) { started.complete(Unit); release.await() }
            if (it == 3) error("malformed")
            if (it == 7) throw CancellationException("superseded")
            sequence.add(it)
            if (it == 99) completed.complete(Unit)
        }
        try {
            withTimeout(5000) {
                repeat(100) { assertTrue(queue.offer(it)) }
                started.await()
                assertTrue(sequence.isEmpty())
                release.complete(Unit)
                completed.await()
            }
            assertEquals((0..99).filter { it != 3 && it != 7 }, sequence)
            assertEquals(listOf("malformed", "superseded"), errors)
        } finally {
            lifecycle.cancelAndJoin()
        }
        assertFalse(queue.offer(100))
    }

    @Test fun cancelledServiceDiscardsItsBacklog() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val lifecycle = SupervisorJob()
        val seen = mutableListOf<Int>()
        val queue = NoticeQueue<Int>(CoroutineScope(lifecycle + Dispatchers.Default), { error(it) }) {
            seen.add(it)
            started.complete(Unit)
            awaitCancellation()
        }
        try {
            repeat(20) { assertTrue(queue.offer(it)) }
            withTimeout(5000) { started.await() }
        } finally {
            lifecycle.cancelAndJoin()
        }
        assertEquals(listOf(0), seen)
        assertFalse(queue.offer(21))
    }

    @Test fun reconnectWaitsForBinderAndSkipsRedundantRetries() = runBlocking {
        var calls = 0
        var connected = false
        assertTrue(ListenerRecovery.recheckConnection({ connected }, { calls++ }) {
            assertEquals(4000L, it)
            connected = true
        })
        assertTrue(ListenerRecovery.recheckConnection({ connected }, { calls++ }) { error("already recovered") })
        assertEquals(1, calls)
        assertFalse(ListenerRecovery.recheckConnection({ false }, { calls++ }) { })
        assertEquals(2, calls)
    }

    @Test fun partialRefundExtrasNeverOfferAnUnlabelledOrder() {
        assertTrue(refundChoices(null, arrayOf("A")).isEmpty())
        assertTrue(refundChoices(longArrayOf(1), null).isEmpty())
        assertTrue(refundChoices(longArrayOf(1, 2), arrayOf("B")).isEmpty())
        assertEquals(listOf(2L to "B", 1L to "A"), refundChoices(longArrayOf(2, 1), arrayOf("B", "A")))
    }

    @Test fun deniedNoticeDoesNotPreventConfirmationCleanup() = runBlocking {
        var pending = true
        assertTrue(PendingConfirmBooker.bookOnce({ pending }, { pending = false }) {
            com.smartledger.util.NotificationStyle.optionalNotice { throw SecurityException("denied") }
        })
        assertFalse(pending)
    }

    @Test fun competingConfirmationsCanOnlyCommitOnceAndFailureKeepsTheItem() = runBlocking {
        var pending = true
        var writes = 0
        suspend fun attempt(fail: Boolean) = PendingConfirmBooker.bookOnce({ pending }, { pending = false }) {
            if (fail) error("write failed")
            yield()
            writes++
        }
        assertTrue(runCatching { attempt(true) }.isFailure)
        assertTrue(pending)
        val results = List(32) { async(Dispatchers.Default) { attempt(false) } }.awaitAll()
        assertEquals(1, results.count { it })
        assertEquals(1, writes)
        assertFalse(pending)
    }

    @Test fun ignoreBatchPreservesLateAndReplacedPayments() {
        val item = PendingConfirmStore.Pending(1, 2.0, "expense", "Shop", "Card", null, now, null, null)
        val current = listOf(item, item.copy(id = 2), item.copy(id = 3)).associateBy { it.id }
        val shown = listOf(item, item.copy(id = 2, amount = 10.0), item.copy(id = 4))
        assertEquals(listOf(item), PendingConfirmStore.stillPending(shown, current))
    }
}
