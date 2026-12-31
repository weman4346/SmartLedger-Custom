package com.smartledger.service

import com.smartledger.data.db.entity.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CmbRealNoticeTest {
    private val title = "招商银行"
    private val debit = "【银行卡通知】您账户8888于05月11日21:22在财付通快捷支付10.00元"
    private val credit = "【银行卡通知】您账户8888于05月11日21:23收款人民币9.99"

    private fun parse(body: String, pkg: String = "cmb.pb"): ParsedPayment {
        assertTrue(pkg, PaymentNotificationListener.isBankPackage(pkg))
        assertTrue(body, NotificationParser.hasBankLedgerSignal(body))
        return requireNotNull(NotificationParser.parse(title, body, pkg)) { "$pkg $body" }
    }

    private fun assertIgnored(body: String) {
        assertFalse(body, NotificationParser.hasBankLedgerSignal(body))
        assertNull(body, parseSmsEvent("95555", body, 1L) { error("不应查汇率") })
        assertNull(body, NotificationParser.parse(title, body, "cmb.pb") { error("不应查汇率") })
    }

    @Test fun jpyPreAuthFreezeIsIgnored() {
        assertIgnored("【招商银行】您账户8888于05月10日21:14在EXAMPLE*CLOUD EXAMPLE CITY预授权冻结JPY4500.00（人民币199.50），请留意后续扣款通知。")
    }

    @Test fun usdPreAuthFreezeIsIgnored() {
        assertIgnored("【招商银行】您账户8888于05月10日21:14在EXAMPLE*AI预授权冻结USD20.00（人民币120.00），请留意后续扣款通知。")
    }

    @Test fun preAuthBlocksOtherwisePayableAmountsUnlessCompleted() {
        for (marker in listOf("预授权冻结", "预授权撤销", "请留意后续扣款通知", "已冻结该笔预授权")) {
            val body = "【招商银行】您账户8888$marker，消费JPY4500.00（人民币199.50）"
            assertTrue(NotificationParser.isPreAuthFreeze(body))
            assertIgnored(body)
            assertIgnored("【招商银行】您账户8888$marker，扣款人民币199.50")
        }
        assertFalse(NotificationParser.isPreAuthFreeze("预授权冻结后完成扣款"))
        assertFalse(NotificationParser.isPreAuthFreeze("预授权完成，原冻结金额已解除"))
    }

    private fun assertCompletion(
        body: String, expectedMerchant: String, expectedAmount: Double, isSubscription: Boolean = false,
    ) {
        val subscription = Category(1, "AI与软件订阅", "AutoAwesome", 0, "expense")
        fun checkExpense(type: String, amount: Double, merchant: String?, method: String) {
            assertEquals("expense", type)
            assertEquals(expectedAmount, amount, 0.0)
            assertEquals(expectedMerchant, merchant)
            assertEquals(title, method)
            val category = SmartCategorizer.categorize(merchant, method, null, listOf(subscription), type)
            if (isSubscription) assertEquals(subscription.id, category) else assertNull(category)
        }
        val sms = requireNotNull(parseSmsEvent("95555", body, 1L))
        checkExpense(sms.type, sms.amount, sms.merchant, sms.paymentMethod)
        val payment = parse(body)
        checkExpense(payment.type, payment.amount, payment.merchant, payment.paymentMethod)
        assertEquals(ParseConfidence.HIGH, payment.confidence)
    }

    @Test fun cloudCompletionKeepsChargeDespitePreAuthTimestamp() {
        val body = """【招商银行】您账户8888于05月11日20:16在EXAMPLE*CLOUD\EXAMPLE TOWER完成扣款人民币199.50（交易预授权时间05月10日21:14）"""
        assertCompletion(body, "EXAMPLE*CLOUD", 199.50)
    }

    @Test fun storageCompletionPreservesMerchantSpacesAndDropsAddress() {
        val line = """EXAMPLE*STORAGE\EXAMPLE TOWER完成扣款人民币120.00"""
        assertCompletion(line, "EXAMPLE*STORAGE", 120.0)
        // 虚构商户不命中内置词库，用带空格的订阅商户另测分类和地址裁剪。
        val subscription = line.replace("EXAMPLE*STORAGE", "EXAMPLE*FIGMA TEAM")
        assertCompletion(subscription, "EXAMPLE*FIGMA TEAM", 120.0, isSubscription = true)
        assertCompletion("【招商银行】您账户8888于05月11日20:16在$line", "EXAMPLE*STORAGE", 120.0)
    }

    @Test fun jpyExpenseUsesParenthesizedRmbInsteadOfEstimatedRate() {
        val body = "【招商银行】您尾号8888卡消费JPY4500.00（人民币199.50），商户EXAMPLE*CLOUD"
        val sms = requireNotNull(parseSmsEvent("95555", body, 1L) { error("不应查汇率") })
        val payment = parse(body)
        assertEquals("expense", sms.type)
        assertEquals("expense", payment.type)
        assertEquals("JPY", sms.currency)
        assertEquals("JPY", payment.currency)
        assertEquals(4500.0, sms.originalAmount!!, 0.0)
        assertEquals(4500.0, payment.originalAmount!!, 0.0)
        assertEquals(199.50, sms.amount, 0.0)
        assertEquals(199.50, payment.amount, 0.0)
        assertEquals(199.50 / 4500, sms.exchangeRate, 1e-12)
        assertEquals(sms.exchangeRate, payment.exchangeRate, 0.0)
    }

    @Test fun yenNameSupportsDefaultRateAndSpacedRmbQuote() {
        val body = "【招商银行】您尾号8888卡消费日元1000"
        val sms = requireNotNull(parseSmsEvent("95555", body, 1L))
        assertEquals("JPY", sms.currency)
        assertEquals(0.046, sms.exchangeRate, 0.0)
        assertEquals(46.0, sms.amount, 0.0)
        assertEquals(46.0, parse(body).amount, 0.0)
        assertEquals(42.1, parse("$body ( 人民币 ¥ 42.10 元 )").amount, 0.0)
    }

    @Test fun yenPaymentCannotOverridePromoOtpOrRepaymentFilters() {
        for (prefix in listOf("限时优惠", "验证码123456", "本期账单", "还款提醒，本期应还")) {
            assertIgnored("【招商银行】$prefix，您账户8888消费JPY4500.00（人民币199.50）")
        }
    }

    @Test fun quickPaymentUsesWechatAsChannelOnly() {
        for (pkg in listOf("cmb.pb", "com.cmbchina.ccd.pluto.cmbActivity", "com.bankcomm")) {
            val payment = parse(debit, pkg)
            assertEquals("expense", payment.type)
            assertEquals(10.0, payment.amount, 0.0)
            if (pkg != "com.bankcomm") assertEquals(title, payment.paymentMethod)
            assertEquals("微信", payment.channelHint)
            assertNull(payment.merchant)
            assertEquals(ParseConfidence.HIGH, payment.confidence)
        }
    }

    @Test fun receiptWithoutYuanSuffixIsClearIncome() {
        assertTrue(PaymentNotificationListener.hasAmount(credit))
        val payment = parse(credit)
        assertEquals("income", payment.type)
        assertEquals(9.99, payment.amount, 0.0)
        assertEquals(title, payment.paymentMethod)
        assertEquals(ParseConfidence.HIGH, payment.confidence)
        assertFalse(payment.amountUnclear)
    }

    @Test fun quickPaymentKeepsNamedMerchant() {
        val payment = parse("【银行卡通知】您账户8888于05月11日21:25在美团快捷支付28.50元")
        assertEquals("expense", payment.type)
        assertEquals(28.5, payment.amount, 0.0)
        assertEquals("美团", payment.merchant)
    }

    @Test fun refundWithoutYuanSuffixGoesToReconciliation() {
        val body = "【银行卡通知】您账户8888于05月11日21:25退款人民币10.00"
        val payment = parse(body)
        assertEquals("income", payment.type)
        assertEquals(10.0, payment.amount, 0.0)
        assertEquals(RefundReconciler.Route.REFUND, RefundReconciler.route(payment.type, body))
    }

    @Test fun smsAndMessagesTitleUseTransactionAmount() {
        for (sender in listOf("95555", title)) {
            val expense = requireNotNull(parseSmsEvent(sender, debit, 1L))
            assertEquals("expense", expense.type)
            assertEquals(10.0, expense.amount, 0.0)
            assertEquals(title, expense.paymentMethod)
            assertEquals("微信", expense.channelHint)
            val income = requireNotNull(parseSmsEvent(sender, credit, 2L))
            assertEquals("income", income.type)
            assertEquals(9.99, income.amount, 0.0)
            assertEquals(title, income.paymentMethod)
        }
    }

    @Test fun carrierSenderCanUseRmbWithoutYuanSuffix() {
        val income = requireNotNull(parseSmsEvent("106123", "【招商银行】$credit", 1L))
        assertEquals(9.99, income.amount, 0.0)
        assertEquals("income", income.type)
        assertEquals(title, income.paymentMethod)
    }

    @Test fun accountDigitsAreNeverUsedAsMoney() {
        assertFalse(PaymentNotificationListener.hasAmount("您账户8888于05月11日21:23收款"))
        val receiver = SmsReceiver()
        for (stars in listOf("", "*", "******", "********")) {
            val account = "账户${stars}8888"
            assertEquals("收款人民币9.99", receiver.maskSmsBalance("${account}收款人民币9.99"))
            assertNull(parseSmsEvent("95555", "${account}快捷支付，余额100元", 1L))
            assertNull(NotificationParser.parse(title, "${account}快捷支付，余额100元", "cmb.pb"))
            assertNull(NotificationParser.parse(title, "${account}退款至账户${stars}8888元", "cmb.pb"))
        }
    }

    @Test fun bankPaymentAndCreditVerbsAcceptOptionalYuan() {
        val debits = listOf("快捷支付", "网络支付", "网上支付", "移动支付", "扫码支付",
            "支出", "扣款", "消费", "转出", "转账", "付款", "支付")
        val credits = listOf("收款", "收入", "存入", "到账", "转入", "入账", "退款", "退货")
        for (suffix in listOf("", "元")) {
            for (verb in debits + credits) {
                val body = "${verb}人民币 12.34$suffix"
                val payment = parse(body)
                assertEquals(body, if (verb in debits) "expense" else "income", payment.type)
                assertEquals(body, 12.34, payment.amount, 0.0)
            }
        }
    }

    @Test fun accountAndPaymentSignalsWorkIndependently() {
        for (prefix in listOf("尾号", "账户")) {
            val receipt = parse(prefix + "******8888收款12.34元")
            assertEquals("income", receipt.type)
            assertEquals(12.34, receipt.amount, 0.0)
        }
        for (verb in listOf("快捷支付", "网络支付", "网上支付", "移动支付", "扫码支付")) {
            val payment = parse(verb + " 12.34元")
            assertEquals("expense", payment.type)
            assertEquals(12.34, payment.amount, 0.0)
        }
        assertTrue(PaymentNotificationListener.hasAmount("收款 9.99"))
    }

    @Test fun bankNoiseCannotBeRescuedByPaymentOrReceiptWording() {
        for (body in listOf("本期账单，$credit", "消费满100最高立减10元", "消费满100最高立减10元，$debit",
                "您账户8888积分到账10元", "您账户8888积分到账人民币10.00",
                "验证码123456", "验证码123456，您账户8888快捷支付¥10.00", "您账户8888将于明日扣款人民币10.00")) {
            assertFalse(body, NotificationParser.hasBankLedgerSignal(body))
            assertNull(body, NotificationParser.parse(title, body, "cmb.pb"))
            assertNull(body, parseSmsEvent("95555", body, 1L))
        }
        assertNull(NotificationParser.parse(title, "信用卡还款，转账人民币10.00", "cmb.pb"))
    }
}
