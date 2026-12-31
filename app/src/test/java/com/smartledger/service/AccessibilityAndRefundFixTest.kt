package com.smartledger.service

import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.RefundReconciler.Route
import com.smartledger.util.RawCaptureLogStore
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class AccessibilityAndRefundFixTest {
    private val wechat = "com.tencent.mm"
    private val alipay = "com.eg.android.AlipayGphone"
    private val hour = 3_600_000L
    private fun time(value: String) = LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val now = time("2026-12-28T15:30:00")
    private fun parse(vararg lines: String) = AccessibilityRefundParser.parse(alipay, lines.toList(), now)
    private val tx = Transaction(id = 7, type = "expense", amount = 89.0, merchant = "京东商城",
        paymentMethod = "微信", source = "auto", transactionTime = now - hour)

    @Test fun wechatAndSubpackagesAreExcludedEvenWithBankPackageHints() {
        val lines = listOf("退款成功", "退款金额 ¥89.00", "退款去向 招商银行")
        assertEquals(1, AccessibilityRefundParser.parse(alipay, lines, now).size)
        for (pkg in listOf(wechat, "$wechat.clone", "$wechat.cmbchina", "$wechat.bankcomm")) {
            assertTrue(pkg, PaymentNotificationListener.shouldIgnorePackage(pkg))
            assertFalse(pkg, PaymentNotificationListener.isMonitoredPackage(pkg))
            assertFalse(pkg, NotificationParser.isAmountlessRefundNotice("微信支付", "微信支付退款通知", pkg))
            assertNull(pkg, AccessibilityRefundParser.wallet(pkg))
            assertTrue(pkg, AccessibilityRefundParser.parse(pkg, lines, now).isEmpty())
        }
        assertFalse(PaymentNotificationListener.shouldIgnorePackage("com.tencent.mmother"))
    }

    @Test fun amountlessRefundBannerIsExactAndExcludesAmounts() {
        assertFalse(PaymentNotificationListener.shouldIgnorePackage(alipay))
        assertTrue(PaymentNotificationListener.isMonitoredPackage(alipay))
        assertTrue(NotificationParser.isAmountlessRefundNotice("支付宝", "支付宝退款通知", alipay))
        for (signal in listOf("退款通知", "退款到账通知", "退款成功", "收到一笔退款", "原路退回", "已退款")) {
            assertTrue(signal, NotificationParser.isAmountlessRefundNotice("", signal, alipay))
        }
        for (text in listOf("已支付¥12.50", "退款成功12.50元", "退款通知 ￥１２.５０", "退款成功USD 20",
                "退款通知 退款金额：12.50", "退款通知 退货无忧", "退款保障", "申请退款通知", "退款申请",
                "退款通知 退款已取消", "退款失败", "退款通知 退款处理中")) {
            assertFalse(text, NotificationParser.isAmountlessRefundNotice("支付宝", text, alipay))
        }
        assertFalse(NotificationParser.isAmountlessRefundNotice("", "退款成功", "$alipay.clone"))
    }

    @Test fun wechatRefundWithoutCurrencySymbol() {
        for (text in listOf("退款成功12.50元", "退款12.50元已退回", "退款金额：12.50", "一笔12.50元的退款",
                "退款到账通知 退回至银行卡12.50元")) {
            val payment = NotificationParser.parse("微信支付", text, wechat)!!
            assertEquals(text, 12.5, payment.amount, 0.0)
            assertEquals("income", payment.type)
            assertEquals(Route.REFUND, RefundReconciler.route(payment.type, text))
        }
    }

    @Test fun bankVerbsAndParenthesesAreCreditsViaBothPaths() {
        for (body in listOf("退货人民币25.00元", "消费冲正25.00元", "交易撤销25.00元", "入账(财付通退款)25.00元",
                "入账（退款）25.00元", "退回人民币25.00元")) {
            assertTrue(body, NotificationParser.hasBankLedgerSignal(NotificationParser.normalizeNotificationText(body)))
            val sms = parseSmsEvent("95555", body, now)!!
            val notice = NotificationParser.parse("招商银行", body, "cmb.pb")!!
            assertEquals(body, 25.0, sms.amount, 0.0)
            assertEquals(body, 25.0, notice.amount, 0.0)
            for (type in listOf(sms.type, notice.type)) {
                assertEquals(body, "income", type)
                assertEquals(body, Route.REFUND, RefundReconciler.route(type, body))
            }
        }
    }

    @Test fun noPromosBillsCancellationsOrPendingCredits() {
        for (body in listOf("本期账单 消费冲正25.00元", "退货无忧 退货人民币25.00元", "退款保障 退款25元")) {
            assertFalse(NotificationParser.hasBankLedgerSignal(body))
            assertNull(parseSmsEvent("95555", body, now))
            assertNull(NotificationParser.parse("银行", body, "cmb.pb"))
        }
        for (text in listOf("退款已取消", "退款失败", "退款金额 25元 将原路退回", "退款通知 预计1-3个工作日到账",
                "退款已撤销", "退款成功通知 退款已取消")) {
            assertEquals(text, Route.SKIP, RefundReconciler.route("income", text))
        }
    }

    @Test fun exactAlipayCard() {
        val card = parse("支付宝", "退款到账通知", "退款金额", "¥89.00", "退款商户", "京东商城",
            "退款去向", "招商银行信用卡(5678)", "到账时间", "2026-12-28 12:34:56").single()
        assertEquals(89.0, card.amount, 0.0)
        assertEquals("CNY", card.currency)
        assertEquals("京东商城", card.merchant)
        assertEquals("招商银行", card.paymentMethod)
        assertEquals("支付宝", card.channelHint)
        assertEquals(time("2026-12-28T12:34:56"), card.refundTime)
        assertEquals(DedupHelper.ORIGIN_A11Y, card.payment().notifyOrigin)
    }

    @Test fun adjacentCardsNeverBorrowFields() {
        val cards = parse("支付宝", "退款到账通知", "退款金额 ￥89.00", "商户名称：京东商城", "退款去向 招商银行",
            "退款通知", "退款金额", "12.50元", "退款商户", "退款时间", "12月27日 16:30",
            "退款详情", "商户全称", "没有金额", "退款成功", "退款金额：¥15.20", "商品说明：书店", "退回至交通银行",
            "退款金额", "¥22.00", "支付凭证", "商户名称：别的商户")
        assertEquals(listOf(89.0, 12.5, 15.2, 22.0), cards.map { it.amount })
        assertEquals(listOf("京东商城", null, "书店", null), cards.map { it.merchant })
        assertEquals(listOf("招商银行", "支付宝", "交通银行", "支付宝"), cards.map { it.paymentMethod })
        assertEquals(time("2026-12-27T16:30"), cards[1].refundTime)
    }

    @Test fun mergedAccessibilityDescriptionsAndIrrelevantNodes() {
        val card = parse("支付宝退款通知 退款金额：￥19.90，退款商户：小店 退款去向：招商银行",
            "到账时间 2026-12-28 13:45:00", "查看详情", "商品说明 不相关").single()
        assertEquals(19.90, card.amount, 0.0)
        assertEquals("小店", card.merchant)
        assertEquals("招商银行", card.paymentMethod)
        val selected = AccessibilityRefundParser.CardLines()
        listOf("普通消息", "已退款 20元", "未识别的商户").forEach(selected::accept)
        assertTrue(selected.lines.isEmpty())
    }

    @Test fun oldCardsExcludedEvenAcrossNewYear() {
        assertTrue(parse("退款通知", "退款金额 20元", "提交时间 2026年11月28日 15:29").isEmpty())
        assertEquals(1, parse("退款通知", "退款金额 20元", "提交时间 2026年11月28日 15:30").size)
        val newYear = time("2027-01-02T10:00")
        val card = AccessibilityRefundParser.parse(alipay, listOf("退款详情", "退款金额 20元",
            "退款时间 12月31日 13:50"), newYear).single()
        assertEquals(time("2026-12-31T13:50"), card.refundTime)
    }

    @Test fun completionOverridesTimingHintOnly() {
        for (completion in listOf("退款到账通知", "退款成功", "已全额退款", "已部分退款")) {
            val lines = listOf(completion, "退款金额 ¥89.00", "预计1-3个工作日", "将原路退回")
            assertEquals(1, parse(*lines.toTypedArray()).size)
            assertEquals(Route.REFUND, RefundReconciler.route("income", lines.joinToString(" ")))
        }
        assertEquals(Route.REFUND, RefundReconciler.route("income", "退款金额 89元已退回，预计退回"))
        assertTrue(parse("退款详情", "退款金额 ¥89", "预计退回").isEmpty())
    }

    @Test fun localFxAndStableSameDayFingerprint() {
        for (value in listOf("USD 20.00", "$20.00")) {
            val lines = listOf("退款详情", "已退款$value", "商家：书店", "入账账户：交通银行")
            fun read(t: Long) = AccessibilityRefundParser.parse(alipay, lines, t) { 7.2 }.single()
            val card = read(now)
            assertEquals(144.0, card.amount, 0.0)
            assertEquals("USD", card.currency)
            assertEquals(20.0, card.originalAmount!!, 0.0)
            assertEquals(7.2, card.exchangeRate, 0.0)
            assertEquals("支付宝", card.channelHint)
            assertEquals("交通银行", card.paymentMethod)
            assertEquals(card.fingerprint, read(now + hour).fingerprint)
            assertNotEquals(card.fingerprint, read(now + 24 * hour).fingerprint)
            assertEquals(ProcessedNoticeStore.fingerprint("a11y_refund", "支付宝|14400|书店|2026-12-28"), card.fingerprint)
        }
    }

    @Test fun rejectOtherPackagesChatAndMissingAmount() {
        assertTrue(AccessibilityRefundParser.parse("other", listOf("退款金额 ¥20"), now).isEmpty())
        assertTrue(parse("聊天", "记得退款", "¥20", "已退款¥20").isEmpty())
        assertTrue(parse("退款通知", "原支付金额 ¥200", "退款商户 某店").isEmpty())
        assertTrue(parse("退款通知", "退款金额", "退款商户", "商家", "¥20").isEmpty())
        assertTrue(parse("退款通知", "退款金额 0元").isEmpty())
        assertTrue(parse("退款通知", "退款金额 12.345元").isEmpty())
    }

    @Test fun walletCardAndDelayedBankSmsOffsetExactlyOnce() {
        val expense = tx.copy(paymentMethod = "支付宝")
        val quick = RefundReconciler.quickRefund(expense, "支付宝", now)!!.copy(id = 4)
        val card = parse("退款到账通知", "退款金额", "¥89", "退款去向 招商银行",
            "到账时间 2026-12-28 15:20:00").single()
        val sms = parseSmsEvent("95555", "入账(支付宝退款)89.00元", now + 71 * hour)!!
        val a11y = RefundRecord(amount = card.amount, paymentMethod = card.paymentMethod, channelHint = card.channelHint,
            refundTime = card.refundTime, noticeKeys = card.fingerprint + "," + DedupHelper.originToken(card.payment().notifyOrigin))
        val bank = RefundRecord(amount = sms.amount, paymentMethod = sms.paymentMethod, channelHint = sms.channelHint,
            refundTime = sms.timestamp, noticeKeys = "sms,os:1")
        for (order in listOf(listOf(a11y, bank), listOf(bank, a11y))) {
            val rows = mutableListOf(quick)
            for (incoming in order) {
                val match = RefundReconciler.findDuplicateRefund(rows, incoming)
                if (match == null) rows.add(incoming) else rows[0] = RefundReconciler.mergeRefund(match, incoming)
            }
            val merged = rows.single()
            assertEquals(4L, merged.id)
            assertEquals(expense.id, merged.originalTransactionId)
            assertEquals("招商银行", merged.paymentMethod)
            assertTrue(merged.noticeKeys!!.split(',').containsAll(listOf("ow:1", "oa:1", "os:1")))
            assertEquals(89.0, RefundReconciler.withRefunds(expense, rows).refundedAmount, 0.0)
            assertNull(RefundReconciler.findDuplicateRefund(rows, a11y.copy(refundTime = now + hour, noticeKeys = "another,oa:1")))
        }
        assertNull(RefundReconciler.findDuplicateRefund(listOf(quick), a11y.copy(channelHint = "微信")))
        assertNull(RefundReconciler.findDuplicateRefund(listOf(quick), a11y.copy(refundTime = now + 72 * hour + 1)))
    }

    @Test fun stickyOriginsAndPendingQuickLink() {
        val keys = DedupHelper.appendNoticeKeys("oa:1", (1..15).map { it.toString() })
        assertEquals(DedupHelper.ORIGIN_A11Y, DedupHelper.originFromStoredKey(keys))
        val pending = RefundRecord(id = 30, amount = 89.0, refundTime = now - hour, channelHint = "微信", noticeKeys = keys)
        val quick = RefundReconciler.quickRefund(tx, "微信", now)!!
        val merged = RefundReconciler.mergeRefund(RefundReconciler.findDuplicateRefund(listOf(pending), quick)!!, quick)
        assertEquals(30L, merged.id)
        assertEquals("linked", merged.status)
        assertEquals(tx.id, merged.originalTransactionId)
        assertNull(RefundReconciler.findDuplicateRefund(listOf(merged), quick.copy(originalTransactionId = 88)))
    }

    @Test fun quickCandidatesPreferMatchingWalletAndUseOnlyRemainingExpense() {
        val partial = tx.copy(refundedAmount = 35.0)
        val rows = listOf(partial, tx.copy(id = 2, paymentMethod = "招商银行", transactionTime = now),
            tx.copy(id = 3, paymentMethod = "支付宝"), tx.copy(id = 4, type = "income"),
            tx.copy(id = 5, transactionTime = now - 31 * 24 * hour), tx.copy(id = 6, refundedAmount = 88.99),
            tx.copy(id = 8, notificationKey = "sim:one"), tx.copy(id = 9, notificationKey = "ch:微信",
                paymentMethod = "交通银行", transactionTime = now))
        assertEquals(listOf(9L, 7L, 2L), RefundReconciler.quickCandidates(rows, "微信", now).map { it.id })
        assertEquals(54.0, RefundReconciler.quickRefund(partial, "微信", now)!!.amount, 0.0)
        assertNull(RefundReconciler.quickRefund(tx.copy(refundedAmount = 88.99), "微信", now))
        assertNull(RefundReconciler.quickRefund(tx.copy(refundedAmount = 89.0), "微信", now))
    }

    @Test fun diagnosticLimitsExcludePrivateMessagesAndCodes() {
        assertFalse(isBankDiagnosticSms("13800000000", "【招商银行】消费25元"))
        assertFalse(isBankDiagnosticSms("+8695555", "验证码123456"))
        assertTrue(isBankDiagnosticSms("+8695555", "消费冲正25.00元"))
        val row = RawCaptureLogStore.Entry(now, "短信", "95555", "消费冲正25.00元", "已冲减退款", "原单 #7")
        val text = RawCaptureLogStore.formatForCopy(listOf(row))
        assertTrue(text.contains("短信 95555 · 已冲减退款"))
        assertTrue(text.contains("原单 #7"))
    }
}
