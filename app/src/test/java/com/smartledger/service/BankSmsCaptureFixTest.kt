package com.smartledger.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BankSmsCaptureFixTest {
    private val now = 119_000L
    private val bocom = "您尾号*1234的卡于12月28日21:03网络支付10.00元，交易后余额为1234.56元。【交通银行】"
    private val cmbSenders = listOf("95555", "106980095555", "招商银行", "+86 955-5501", "招行交易提醒")

    private fun checkTen(sender: String, body: String, bank: String, type: String): ParsedSmsResult {
        assertTrue(sender, isBankDiagnosticSms(sender, body))
        val parsed = requireNotNull(parseSmsEvent(sender, body, now)) { "$sender $body" }
        assertEquals(body, type, parsed.type)
        assertEquals(body, 10.0, parsed.amount, 0.0)
        assertEquals(body, bank, parsed.paymentMethod)
        return parsed
    }

    @Test fun bocomExpenseFormatsAcrossBroadcastInboxAndTitle() {
        val examples = listOf(
            bocom,
            "您尾号*1234的卡于12月28日21:03网络支付转出10.00元，余额1234.56元。【交通银行】",
            "您尾号*1234的卡于12月28日21:03快捷支付人民币10.00元，余额1234.56元。【交通银行】",
            "【交通银行】您尾号*1234的储蓄卡12月28日21:03向财付通支付10.00元，余额1234.56元。",
            "【交通银行】您尾号*1234的储蓄卡12月28日21:03转账10.00元，余额1234.56元。",
            "您尾号****1234的储蓄卡向财付通支付RMB￥10.00元"
        )
        for (sender in listOf("95559", "106980095559", "交通银行", "9555901", "+86 955-59", "交行通知")) {
            for (body in examples) checkTen(sender, body, "交通银行", "expense")
        }
    }

    @Test fun cmbWechatTransferAndIncomingTransferHaveOppositeDirections() {
        for (sender in cmbSenders) {
            val debit = checkTen(sender, "尾号****5678的卡向财付通转账10.00元，余额120元", "招商银行", "expense")
            assertEquals("微信", debit.channelHint)
            for (verb in listOf("转账入账", "转入", "收到转账", "汇入")) {
                checkTen(sender, "微信支付${verb}10.00元，当前余额是130元", "招商银行", "income")
            }
        }
    }

    @Test fun cmbForeignCardPaymentKeepsUsdAndConvertsOnlyTransaction() {
        for (sender in cmbSenders) {
            val sms = parseSmsEvent(sender, "尾号*5678的万事达卡消费$20.00，交易后余额为人民币2000元", now) { 7.15 }!!
            assertEquals("招商银行", sms.paymentMethod)
            assertEquals("expense", sms.type)
            assertEquals("USD", sms.currency)
            assertEquals(20.0, sms.originalAmount!!, 0.0)
            assertEquals(143.0, sms.amount, 0.0)
        }
    }

    @Test fun newExpenseVerbsAndShortConnectors() {
        for (verb in listOf("网络支付", "网上支付", "快捷支付", "移动支付", "扫码支付", "支付了", "支付",
                "转账", "汇出", "银联代付", "网联付款", "移动支付扣款", "网上支付支出", "转账汇出")) {
            checkTen("95559", "$verb RMB ¥10.00元", "交通银行", "expense")
        }
    }

    @Test fun balanceAndMaskedCardDigitsAreNeverAmounts() {
        val receiver = SmsReceiver()
        for (suffix in listOf("交易后余额为1234.56元", "账户余额是：人民币 ￥1,234.56", "可用余额:RMB¥1234.56", "当前余额1234")) {
            assertEquals("支出10元，", receiver.maskSmsBalance("尾号****9876支出10元，$suffix"))
            assertNull(parseSmsEvent("95559", "尾号*9876支付，$suffix", now))
        }
    }

    @Test fun diagnosticGateRecognizesBankNumbersAndRequiresEvidenceForOtherCarriers() {
        for (id in listOf("95555", "95559", "95588", "95533", "95566", "95599", "95580", "95558",
                "95561", "95568", "95528", "95595", "95511", "10612395588", "955331234", "中国银行通知")) {
            assertTrue(id, isBankDiagnosticSms(id, "消费10元"))
        }
        assertFalse(isBankDiagnosticSms("106123", "转账10元"))
        checkTen("106123", "【建设银行】转账10元", "建设银行", "expense")
        checkTen("106123", "【交行】转账10元", "交通银行", "expense")
    }

    @Test fun personalSendersCannotForwardEvenAnOfficialLookingLedgerSms() {
        for (sender in listOf("13800138000", "+86 138-0013-8000", "交通银行 (13800138000)", "联系人", "短信")) {
            assertFalse(isBankSmsCandidate(sender))
            for (body in listOf("转账10元", bocom)) {
                assertFalse(isBankDiagnosticSms(sender, body))
                assertNull(parseSmsEvent(sender, body, now))
            }
        }
    }

    @Test fun secretsAreExcludedBeforeParsingEvenWhenSplitBetweenSmsParts() {
        for (marker in listOf("验证码", "动态码", "校验码", "密码", "口令")) {
            val parts = listOf(SmsPart("95559", "支付10元，" + marker.first(), now),
                SmsPart("95559", marker.drop(1) + "123456", now))
            val body = concatenateSmsParts(parts).single().body
            for (sender in listOf("95559", "交通银行", "106980095555")) {
                assertFalse(isBankDiagnosticSms(sender, body))
                assertNull(parseSmsEvent(sender, body, now))
            }
            assertFalse(isBankDiagnosticSms("招商银行$marker", "支付10元"))
        }
    }

    @Test fun promotionsCannotCreateTransactions() {
        assertNull(parseSmsEvent("95559", "消费满100最高立减10元", now))
        for (promo in listOf("最高立减", "随机立减", "可分期", "免息", "邀您")) {
            assertNull(parseSmsEvent("95559", "网络支付10元，${promo}5元", now))
        }
    }

    private fun key(sender: String, body: String, time: Long, simulation: String? = null) =
        smsFingerprint(body, parseSmsEvent(sender, body, time)!!, time, simulation)

    @Test fun detailedSmsDeduplicatesAcrossSendersAndBucketBoundary() {
        val first = key("95559", bocom, now)
        assertEquals(first, key("交通银行", bocom, now + 3_000))
        assertEquals(first, key("106980095559", bocom.replace("10.00", " １０.００ "), now + 5_000))
        assertNotEquals(first, key("交通银行", bocom.replace("21:03", "21:04").replace("1234.56", "1224.56"), now + 60_000))
        for (detail in listOf("余额200元", "12月28日", "21:03")) {
            val body = "支付10元，$detail"
            assertEquals(key("95559", body, now), key("交通银行", body, now + 3_000))
        }
    }

    @Test fun terseSmsUsesTwoMinuteBucketsAndSimulationsAreIsolated() {
        val body = "转账10元"
        assertEquals(key("95559", body, 1), key("交通银行", body, 119_999))
        assertNotEquals(key("95559", body, 1), key("95559", body, 120_000))
        assertNotEquals(key("95559", bocom, now), key("95559", bocom, now, "sim:1"))
        assertNotEquals(key("95559", bocom, now, "sim:1"), key("95559", bocom, now, "sim:2"))
    }

    @Test fun messagingAppsStaySeparateAndWechatIsBlocked() {
        for (pkg in listOf("com.android.mms", "com.miui.mms", "com.google.android.apps.messaging", "com.android.messaging")) {
            assertTrue(PaymentNotificationListener.isSmsAppPackage(pkg))
            assertFalse(PaymentNotificationListener.isMonitoredPackage(pkg))
        }
        for (pkg in listOf("com.tencent.mm", "com.tencent.mm.bankcomm")) {
            assertTrue(PaymentNotificationListener.shouldIgnorePackage(pkg))
            assertFalse(PaymentNotificationListener.isSmsAppPackage(pkg))
            assertFalse(PaymentNotificationListener.isMonitoredPackage(pkg))
            assertNull(AccessibilityRefundParser.wallet(pkg))
        }
    }
}
