package com.smartledger.service

import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.RefundReconciler.AmountlessAction
import com.smartledger.service.RefundReconciler.Decision
import com.smartledger.service.RefundReconciler.Route
import org.junit.Assert.*
import org.junit.Test

class PlatformRefundAndAutoOffsetTest {
    private val now = 1_800_000_000_000L
    private val minute = 60_000L
    private val hour = 60 * minute
    private val cmb = "com.cmbchina.ccd.pluto.cmbActivity"
    private val platforms = mapOf(
        "com.sankuai.meituan" to "美团", "com.sankuai.meituan.takeoutnew" to "美团",
        "com.xunmeng.pinduoduo" to "拼多多", "com.taobao.idlefish" to "闲鱼",
        "com.jingdong.app.mall" to "京东", "com.jd.jrapp" to "京东", "com.jd.jdlite" to "京东",
        "com.ss.android.ugc.aweme" to "抖音", "com.ss.android.ugc.live" to "抖音",
        "com.ss.android.ugc.aweme.lite" to "抖音",
    )
    private val tx = Transaction(id = 1, type = "expense", amount = 12.50, merchant = "美团外卖",
        paymentMethod = "支付宝", source = "auto", transactionTime = now - 5 * minute)
    private val refund = RefundRecord(amount = 12.50, merchant = "美团", paymentMethod = "美团",
        channelHint = "美团", noticeKeys = "platform,ch:美团,op:1", refundTime = now)

    @Test fun allSelectedNotificationPackagesRouteOnlyConfirmedRefundsAsPlatformCredits() {
        for ((pkg, platform) in platforms) {
            assertTrue(pkg, PaymentNotificationListener.isMonitoredPackage(pkg))
            val body = "退款成功，退款金额：￥１２.５０，已原路退回"
            val parsed = requireNotNull(NotificationParser.parse(platform, body, pkg)) { pkg }
            assertEquals("income", parsed.type)
            assertEquals(12.50, parsed.amount, 0.0)
            assertEquals(platform, parsed.paymentMethod)
            assertEquals(platform, parsed.channelHint)
            assertEquals(platform, parsed.merchant)
            assertEquals(DedupHelper.ORIGIN_PLATFORM, parsed.notifyOrigin)
            assertEquals(Route.REFUND, RefundReconciler.route(parsed.type, body))
            assertNull(parsed.rawSnippet)
        }
        for (pkg in listOf("com.taobao.taobao", "com.tmall.wireless", "com.jd.fake", "com.taobao.idlefish.clone")) {
            assertFalse(PaymentNotificationListener.isMonitoredPackage(pkg))
            assertNull(NotificationParser.parsePlatformRefund("", "退款成功12元", pkg))
        }
    }

    @Test fun amountFormatsAndLabeledRefundTakePriorityOverOriginalOrder() {
        for (body in listOf("已退款12.50", "退款金额: 12.50", "退款到账 ¥12.50", "已原路退回￥12.50",
                "退款成功： 12.5", "退款¥12.5", "退款￥12.50", "退款12.5元", "退回12.5元",
                "已退款，退回12.5", "已为您退款12.5元", "成功退款12.5元", "原订单¥89，退款金额12.5元",
                "退款到账，12.50元")) {
            val payment = NotificationParser.parse("闲鱼", body, "com.taobao.idlefish")
            assertNotNull(body, payment)
            assertEquals(body, 12.5, payment!!.amount, 0.0)
        }
        val parsed = NotificationParser.parse("京东", "商品名称：手冲壶，退款成功USD 12.50", "com.jd.jdlite") { 7.2 }!!
        assertEquals("手冲壶", parsed.merchant)
        assertEquals("USD", parsed.currency)
        assertEquals(12.5, parsed.originalAmount!!, 0.0)
        assertEquals(90.0, parsed.amount, 0.0)
    }

    @Test fun chatPromosExpensesOrdinaryIncomeAndMissingAmountsAreRejectedBeforeLogging() {
        val packages = platforms.filterValues { it in setOf("美团", "拼多多", "闲鱼") }.keys
        assertEquals(packages, REFUND_ONLY_SHOPPING_PACKAGES)
        for (pkg in packages) {
            for (body in listOf("我出50元包邮吗", "降价20元", "满30减15", "领10元红包", "卖家发来一条消息",
                    "已支付¥25", "收款到账 88元", "工资到账12元", "运费险理赔退款成功12元", "退款通知 20元",
                    "申请退款中", "拒绝退款", "退款成功", "已原路退回", "退款成功¥0", "退款成功¥12.345元",
                    "退款成功 退款金额：12.5元退回白条")) {
                assertTrue(NotificationParser.requiresPlatformRefund(pkg, body))
                assertNull(body, NotificationParser.parse("", body, pkg))
                assertNull(body, NotificationParser.parsePlatformRefund("", body, pkg))
            }
        }
    }

    @Test fun noiseWinsEvenWhenRefundAndMoneyAreBothPresent() {
        for (pkg in platforms.keys) {
            for (word in listOf("出价", "降价", "包邮", "满减", "满30减15", "立减", "优惠券", "代金券", "红包",
                    "申请退款", "待退款", "退款中", "审核中", "拒绝退款", "退款失败", "我出", "砍价", "拍下",
                    "协商中", "预计退款", "退款已取消", "提交退款")) {
                assertNull("$pkg $word", NotificationParser.parse("退款成功", "$word 退款金额：12元", pkg))
            }
        }
    }

    @Test fun accessibilityHasNarrowerAllowlistAndReadsCompletedCards() {
        val excluded = setOf("com.jd.jrapp", "com.jd.jdlite", "com.ss.android.ugc.live")
        for ((pkg, platform) in platforms) {
            val cards = AccessibilityRefundParser.parse(pkg, listOf("退款成功", "￥12.50", "商品名称", "蓝牙耳机",
                "退回账户", "招商银行信用卡"), now)
            if (pkg in excluded) {
                assertTrue(cards.isEmpty())
                continue
            }
            val card = cards.single()
            assertEquals(platform, card.channelHint)
            assertEquals("招商银行", card.paymentMethod)
            assertEquals(12.50, card.amount, 0.0)
            assertEquals("蓝牙耳机", card.merchant)
            assertEquals(DedupHelper.ORIGIN_A11Y, card.payment().notifyOrigin)
        }
    }

    @Test fun standaloneMoneyIsLocalToTopTwoLines() {
        for (pkg in listOf("com.eg.android.AlipayGphone", "com.sankuai.meituan", "com.xunmeng.pinduoduo",
                "com.jingdong.app.mall", "com.ss.android.ugc.aweme", "com.taobao.idlefish")) {
            fun read(vararg lines: String) = AccessibilityRefundParser.parse(pkg, lines.toList(), now)
            for (header in listOf("退款到账通知", "退款到账", "退款成功", "已全额退款", "已部分退款", "已原路退回")) {
                for (money in listOf("¥12.50", "￥12.50", "12.50元")) {
                    assertEquals(12.5, read(header, money).single().amount, 0.0)
                    assertEquals(12.5, read(header, "人民币", money).single().amount, 0.0)
                    assertTrue(read(header, "一", "二", money).isEmpty())
                    assertTrue(read(header, "原支付金额", money).isEmpty())
                    assertTrue(read(header, "商品名称", money).isEmpty())
                    assertTrue(read(header, "查看详情", money).isEmpty())
                }
            }
        }
    }

    @Test fun shoppingDetailRequiresCompletedStatusAndRejectsChatEvenBeforeHeader() {
        fun read(vararg lines: String) = AccessibilityRefundParser.parse("com.taobao.idlefish", lines.toList(), now)
        for (status in listOf("退款成功", "退款状态：已完成", "已退款", "已原路退回")) {
            val card = read("退款详情", "退款金额：12.50元", status, "退款商品：茶杯").single()
            assertEquals("茶杯", card.merchant)
        }
        for (noise in listOf("申请退款", "协商中", "预计退款", "提交退款", "出价", "聊天", "按住说话", "退款中")) {
            assertTrue(read(noise, "退款成功", "退款金额：20元").isEmpty())
            assertTrue(read("退款成功", "¥20", noise).isEmpty())
        }
        assertTrue(read("退款详情", "退款金额：20元").isEmpty())
        assertEquals(20.0, read("退款详情", "退款状态", "已退款", "退款金额：20元").single().amount, 0.0)
        assertTrue(read("退款金额：20元").isEmpty())
        assertTrue(read("退款通知", "¥20").isEmpty())
    }

    @Test fun platformBonusFindsWalletAndBankPurchasesByMerchantOrNote() {
        val merchants = listOf("美团" to "美团外卖", "拼多多" to "拼多多", "京东" to "京东商城",
            "抖音" to "抖音电商", "闲鱼" to "闲鱼")
        for ((platform, shop) in merchants) {
            val incoming = refund.copy(channelHint = platform, merchant = "小店", paymentMethod = platform)
            for (method in listOf("微信", "支付宝", "招商银行", "交通银行")) {
                val other = tx.copy(id = 2, merchant = "书店", paymentMethod = method)
                for (original in listOf(tx.copy(merchant = shop), tx.copy(merchant = "茶杯", note = shop))) {
                    val match = RefundReconciler.rankOriginalCandidates(
                        listOf(other, original.copy(paymentMethod = method)), incoming)
                    assertEquals(Decision.AUTO_LINK, match.decision)
                    assertEquals(1L, match.originalId)
                    assertEquals(150, match.candidates.first().score)
                }
            }
        }
    }

    @Test fun recencyRequiresExactRemaindersAndBothTimeBounds() {
        fun match(age: Long, gap: Long, amount: Double = 12.50): RefundReconciler.Match {
            val newest = tx.copy(transactionTime = now - age, amount = amount + 5, refundedAmount = 5.0)
            val second = tx.copy(id = 2, transactionTime = now - age - gap, amount = amount)
            return RefundReconciler.rankOriginalCandidates(listOf(second, newest), refund)
        }
        assertEquals(1L, match(5 * minute, 72 * hour - 5 * minute).originalId)
        assertEquals(Decision.AUTO_LINK, match(2 * hour, 24 * hour).decision)
        assertEquals(Decision.AMBIGUOUS_PENDING, match(5 * minute, 10 * minute).decision)
        assertEquals(Decision.AMBIGUOUS_PENDING, match(5 * minute, 24 * hour - 1).decision)
        assertEquals(Decision.AMBIGUOUS_PENDING, match(2 * hour + 1, 25 * hour).decision)
        assertEquals(Decision.AMBIGUOUS_PENDING, match(5 * minute, 25 * hour, 20.0).decision)
        assertEquals(Decision.AMBIGUOUS_PENDING, match(-minute, 48 * hour).decision)
    }

    private fun ParsedPayment.record(key: String, time: Long) = RefundRecord(
        amount = amount, merchant = merchant, channelHint = channelHint, paymentMethod = paymentMethod,
        refundTime = time, noticeKeys = DedupHelper.appendNoticeKeys(null,
            DedupHelper.withChannelHint(listOf(key), channelHint, notifyOrigin))
    )

    @Test fun shoppingAlipayAndBankRefundsMergeExactlyOnceRegardlessOfArrivalOrder() {
        for (pkg in listOf("com.sankuai.meituan", "com.xunmeng.pinduoduo", "com.jingdong.app.mall",
                "com.ss.android.ugc.aweme", "com.taobao.idlefish")) {
            val shop = NotificationParser.parse("", "退款成功12.50元", pkg)!!.record("shop", now)
            val wallet = AccessibilityRefundParser.parse("com.eg.android.AlipayGphone", listOf("退款到账通知", "¥12.50"),
                now).single().payment().record("card", now + hour)
            for (bankPkg in listOf(cmb, "com.bankcomm")) {
                val bank = NotificationParser.parse("", "退货入账12.50元", bankPkg)!!.record("bank", now + 72 * hour)
                val events = listOf(shop, wallet, bank)
                for (first in events) for (second in events - first) {
                    val rows = mutableListOf<RefundRecord>()
                    val expense = tx.copy(amount = 50.0, merchant = shop.channelHint)
                    for (incoming in listOf(first, second, (events - first - second).single())) {
                        val old = RefundReconciler.findDuplicateRefund(rows, incoming)
                        if (old == null) {
                            rows.add(RefundReconciler.assignOriginal(listOf(expense), incoming).copy(id = 8))
                        } else rows[0] = RefundReconciler.mergeRefund(old, incoming, listOf(expense))
                    }
                    val merged = rows.single()
                    assertEquals("支付宝", merged.channelHint)
                    assertTrue(merged.noticeKeys!!.split(',').containsAll(listOf("op:1", "oa:1", "ob:1")))
                    assertEquals(12.5, RefundReconciler.withRefunds(expense, rows).refundedAmount, 0.0)
                    assertNull(RefundReconciler.findDuplicateRefund(rows,
                        wallet.copy(channelHint = "微信", noticeKeys = "other,ow:1")))
                }
            }
        }
    }

    @Test fun latePlatformEvidenceRespectsReviewHoldsAndAmbiguity() {
        val bank = refund.copy(merchant = null, channelHint = null, paymentMethod = "招商银行", noticeKeys = "b,ob:1")
        val held = RefundReconciler.assignOriginal(listOf(tx), bank, holdForReview = true)
        assertEquals("pending", RefundReconciler.mergeRefund(held, refund, listOf(tx)).status)
        val tied = listOf(tx, tx.copy(id = 2))
        assertEquals("pending", RefundReconciler.mergeRefund(bank, refund, tied).status)
        val ignored = bank.copy(status = "ignored")
        assertEquals("ignored", RefundReconciler.mergeRefund(ignored, refund, listOf(tx)).status)
    }

    @Test fun stickyPlatformOriginDoesNotActAsFingerprintOrExtendSameOriginWindow() {
        val keys = DedupHelper.appendNoticeKeys("op:1", (1..12).map { "n$it" })
        assertEquals("op:1", DedupHelper.originToken(DedupHelper.ORIGIN_PLATFORM))
        assertEquals(DedupHelper.ORIGIN_PLATFORM, DedupHelper.originFromStoredKey(keys))
        fun duplicate(time: Long, origin: String) = RefundReconciler.findDuplicateRefund(listOf(refund),
            refund.copy(refundTime = time, noticeKeys = "new,$origin"))
        assertNull(duplicate(now + 15_001, "op:1"))
        assertNotNull(duplicate(now + 72 * hour, "ow:1"))
        assertNull(duplicate(now + 72 * hour + 1, "ow:1"))
    }

    private fun decide(
        rows: List<Transaction> = listOf(tx), refunds: List<RefundRecord> = emptyList(),
        enabled: Boolean = true, start: Long = now - 30 * minute,
    ) = RefundReconciler.decideAmountlessRefund(now, refunds, rows, enabled, start)

    @Test fun recentRealRefundTakesPrecedenceEvenWhenAutoOffsetIsDisabled() {
        for (delay in listOf(-120_000L, -5_000L, 60_000L)) {
            val recent = listOf(refund.copy(refundTime = now + delay))
            assertEquals(AmountlessAction.SUPPRESS_RECENT_REFUND to null, decide(refunds = recent))
            assertEquals(AmountlessAction.SUPPRESS_RECENT_REFUND to null, decide(refunds = recent, enabled = false))
        }
        val excluded = listOf(refund.copy(refundTime = now - 120_001), refund.copy(refundTime = now + 60_001),
            refund.copy(status = "ignored"), refund.copy(status = "income_converted"), refund.copy(noticeKeys = "sim:1"))
        assertEquals(AmountlessAction.AUTO_OFFSET_SINGLE to tx, decide(refunds = excluded))
    }

    @Test fun onlyOneEligibleRealExpenseCanAutoOffsetAndUndoRestoresPriorRefund() {
        val excluded = listOf(tx.copy(type = "income"), tx.copy(notificationKey = "sim:1"),
            tx.copy(refundedAmount = 12.49), tx.copy(refundedAmount = 12.5),
            tx.copy(transactionTime = now - 30 * minute - 1), tx.copy(transactionTime = now + minute + 1))
        val partial = tx.copy(refundedAmount = 5.0, refundStatus = "partial")
        val old = refund.copy(originalTransactionId = partial.id, amount = 5.0, status = "linked")
        val (action, order) = decide(excluded + partial)
        assertEquals(AmountlessAction.AUTO_OFFSET_SINGLE, action)
        val quick = RefundReconciler.quickRefund(order!!, "支付宝", now)!!
        assertEquals(7.50, quick.amount, 0.0)
        val full = RefundReconciler.withRefunds(partial, listOf(old, quick))
        assertEquals(0.0, full.netAmount, 0.0)
        assertEquals(partial, RefundReconciler.withRefunds(full, listOf(old)))
        for (time in listOf(now - 30 * minute, now + minute)) {
            val only = tx.copy(transactionTime = time)
            assertEquals(AmountlessAction.AUTO_OFFSET_SINGLE to only, decide(listOf(only)))
        }
    }

    @Test fun pickerForZeroMultipleOrDisabledAndLongerWindowChangesEligibility() {
        val picker = AmountlessAction.SHOW_PICKER to null
        assertEquals(picker, decide(emptyList()))
        assertEquals(picker, decide(listOf(tx, tx.copy(id = 2))))
        assertEquals(picker, decide(enabled = false))
        val earlier = tx.copy(transactionTime = now - hour)
        assertEquals(picker, decide(listOf(earlier)))
        assertEquals(AmountlessAction.AUTO_OFFSET_SINGLE to earlier, decide(listOf(earlier), start = now - 4 * hour))
    }

    @Test fun bankSmsAndAppNoticesKeepWechatChannelForExpensesAndRefunds() {
        for (hint in listOf("财付通", "微信支付")) {
            for ((verb, type) in listOf("支出" to "expense", "退货入账" to "income")) {
                val body = "您尾号1234卡${hint}${verb}12.50元，余额300元"
                for ((sender, bank) in mapOf("95559" to "交通银行", "95555" to "招商银行")) {
                    val sms = requireNotNull(parseSmsEvent(sender, body, now)) { "$sender $body" }
                    assertEquals(bank, sms.paymentMethod)
                    assertEquals("微信", sms.channelHint)
                    assertEquals(type, sms.type)
                    assertEquals(12.50, sms.amount, 0.0)
                }
                for ((pkg, bank) in mapOf(cmb to "招商银行", "cmb.pb" to "招商银行", "com.bankcomm" to "交通银行")) {
                    assertFalse(PaymentNotificationListener.shouldIgnorePackage(pkg))
                    assertTrue(PaymentNotificationListener.isMonitoredPackage(pkg))
                    val notice = requireNotNull(NotificationParser.parse("动账通知", body, pkg)) { "$pkg $body" }
                    assertEquals(DedupHelper.ORIGIN_BANK, notice.notifyOrigin)
                    assertEquals(bank, notice.paymentMethod)
                    assertEquals("微信", notice.channelHint)
                    assertEquals(type, notice.type)
                    assertEquals(12.50, notice.amount, 0.0)
                    if (type == "income") assertEquals(Route.REFUND, RefundReconciler.route(type, body))
                }
            }
        }
    }

    @Test fun cmbChinaIsRecognizedAsBankAndParsesRefundWithoutBankName() {
        for (pkg in listOf(cmb, "com.cmbchina.variant")) {
            assertTrue(PaymentNotificationListener.isBankPackage(pkg))
            assertTrue(PaymentNotificationListener.isMonitoredPackage(pkg))
            val body = "您尾号1234信用卡退款入账12.50元"
            val p = NotificationParser.parse("掌上生活", body, pkg)!!
            assertEquals(DedupHelper.ORIGIN_BANK, p.notifyOrigin)
            assertEquals("招商银行", p.paymentMethod)
            assertEquals(12.50, p.amount, 0.0)
            assertEquals(Route.REFUND, RefundReconciler.route(p.type, body))
        }
    }
}
