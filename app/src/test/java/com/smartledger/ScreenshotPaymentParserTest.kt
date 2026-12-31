package com.smartledger

import android.Manifest
import com.smartledger.data.db.dao.TransactionDao
import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.DedupHelper
import com.smartledger.service.DedupHelper.PaymentSignature
import com.smartledger.service.OcrLine
import com.smartledger.service.ParseConfidence
import com.smartledger.service.RefundReconciler
import com.smartledger.service.ScreenshotCursor
import com.smartledger.service.ScreenshotCursor.Action
import com.smartledger.service.ScreenshotPaymentParser
import com.smartledger.service.ScreenshotRow
import com.smartledger.service.groupScreenshotLines
import com.smartledger.service.isScreenshotCandidate
import com.smartledger.service.queryScreenshotBatch
import com.smartledger.service.screenshotSampleSize
import com.smartledger.ui.settings.ScreenshotPrefs
import com.smartledger.ui.settings.escapeOcrLine
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotPaymentParserTest {
    private fun parse(vararg lines: String) = checkNotNull(ScreenshotPaymentParser.parse(lines.toList()))

    private fun reject(vararg lines: String) = assertNull(lines.joinToString(), ScreenshotPaymentParser.parse(lines.toList()))

    private fun balanceReceipt(amount: String) = listOf(
        "10:44 VPN ll 93", "收款成功,已存入微信零钱", amount, "转账说明",
        "转账时间 2026年12月31日10:43:55", "收款时间 2026年12月31日 10:44:00",
        "零钱通七日年化1.06%", "详情", "转入零钱通，每天有收益", "查看账单",
    )

    @Test fun receivedBalanceWithNoSenderRecordsDirectly() {
        val lines = balanceReceipt("1.00")
        val outcome = ScreenshotPaymentParser.parseDetailed(lines)
        assertNull(outcome.rejectReason)
        val receipt = checkNotNull(outcome.receipt)
        assertEquals(1.0, receipt.amount, 0.0)
        assertEquals("income", receipt.type)
        assertEquals("微信零钱", receipt.paymentMethod)
        assertNull(receipt.merchant)
        val payment = receipt.toPayment("screenshot:1:100:income")
        assertEquals("微信收款", payment.merchant)
        assertEquals(ParseConfidence.HIGH, payment.confidence)
        assertNull(payment.uncertainReason)
        assertEquals(DedupHelper.ORIGIN_SCREENSHOT, payment.notifyOrigin)
        assertEquals(RefundReconciler.Route.ORDINARY,
            RefundReconciler.route(payment.type, ScreenshotPaymentParser.captureText(lines)))
    }

    @Test fun receivedBalanceWithOcrAmountVariants() {
        for (token in listOf(
            " 1.00\u200B", "\u00A01.0\u00A00", "\uFEFF1.\u300000", "\u00011\u200E.0\u20600",
            "１．００", "１。００", "1·00", "1，00", "1,00", "1｡00", "1、00", "1﹒00",
            "l.00", "I.00", "1.OO", "1.oo", "l．Oo", "￥1.OO", "¥ 1.00", "Y 1.00", "V1.00",
            "丫1.00", "羊1.00", "*1.00", "|1.00", "I1.00", "l1.00", "?1.00",
        )) {
            val receipt = checkNotNull(ScreenshotPaymentParser.parse(balanceReceipt(token))) { escapeOcrLine(token) }
            assertEquals(token, 1.0, receipt.amount, 0.0)
            assertEquals(token, "income", receipt.type)
            assertEquals(token, "微信零钱", receipt.paymentMethod)
            assertEquals(token, "微信收款", receipt.toPayment("key").merchant)
        }
    }

    @Test fun receivedStatusCanBePartOfAShortLine() {
        for (status in listOf("收款成功，已存入微信零钱", "资金已存入零钱。", "转帐已到账", "己收款！",
            "已存人微信零线", "你已收钱,已存入微信零饯", "你已收款,已存入微信零钱", "已转人零钱",
            "收款成\u200B功,已存入微信零钱", "提示：已存入微信零钱", "资金提示，收款成功")) {
            val receipt = parse(status, "1.00")
            assertEquals(status, "income", receipt.type)
            assertEquals(status, "微信收款", receipt.toPayment("key").merchant)
        }
        assertEquals("支付宝收款", parse("支付宝", "收款成功", "1.00").toPayment("key").merchant)
        assertEquals("王同学", parse("已收款", "1.00", "付款方 王同学").toPayment("key").merchant)
        assertNull(parse("退款成功", "退款金额 ￥1.00").toPayment("key").merchant)
    }

    @Test fun paidTransferWaitingForRecipientIsAnExpense() {
        for (status in listOf("✓ 支付成功", "e 支付成功", "c 支付成功", "💬 付款成功", "支付成功", "A⦿v支付成功！")) {
            for (amount in listOf("1.00", "¥ 1.00", "￥ 1.00")) {
                val receipt = parse("10:44 VPN ll 93", status, "待小熊猫🐼确认收款", amount, "完成")
                assertEquals(1.0, receipt.amount, 0.0)
                assertEquals("expense", receipt.type)
                assertEquals("小熊猫🐼", receipt.merchant)
                assertEquals("微信零钱", receipt.paymentMethod)
                val payment = receipt.toPayment("screenshot:2:100:expense")
                assertEquals("小熊猫🐼", payment.merchant)
                assertEquals(ParseConfidence.HIGH, payment.confidence)
                assertNull(payment.uncertainReason)
            }
        }
        for (line in listOf("等待小熊猫🐼确认收款", "待小熊猫🐼确认收钱", "转账给小熊猫🐼", "转帐给小熊猫🐼")) {
            assertEquals("小熊猫🐼", parse("支付成功", line, "￥", "1.OO", "完成").merchant)
        }
        reject("转账详情", "待小熊猫🐼确认收款", "1.00")
        reject("支付成功", "待小熊猫🐼确认收款", "1.00", "交易已取消")
        reject("支付成功", "待对方收款", "1.00")
    }

    @Test fun splitGlyphsPreserveCounterpartiesAndExcludedFields() {
        for (prefix in listOf("V", "丫", "羊", "|", "＊", "I")) {
            val receipt = parse("支付成功", "待小熊猫🐼确认收款", prefix, "１．００")
            assertEquals("小熊猫🐼", receipt.merchant)
            assertEquals(1.0, receipt.amount, 0.0)
            reject("支付成功", "订单号", prefix, "1.00")
        }
        assertEquals("小熊🐻‍❄️", parse("支付成功", "待小熊🐻‍❄️确认收款", "1.00").merchant)
        assertEquals("🌸🐼", parse("支付成功", "待🌸🐼确认收款", "1.00").merchant)
        assertEquals("小熊猫🐼", parse("支付成功", "待小熊猫🐼确 认收款", "1.00").merchant)
    }

    @Test fun shortStatusPunctuationAndIconPlacement() {
        for (suffix in listOf(",", "，", "。", ".", "：", ":", "！", "!", "?", "？", ";", "；", "、")) {
            assertEquals("expense", parse("当前状态：e支付成功$suffix", "1.00").type)
            assertEquals("income", parse("你已收款$suffix", "1.00").type)
        }
        assertEquals("expense", parse("支付成功\n1.00\n完成").type)
        reject("支付成\n功", "1.00")
    }

    @Test fun yieldAndMoneyFundPromotionsNeverSupplyAmountOrMethod() {
        assertNull(ScreenshotPaymentParser.parse(balanceReceipt("")))
        for (promo in listOf("1.06%", "￥1.06％", "零钱通七日年化1.06%", "转入零钱通，每天有收益",
            "零钱通收益 ¥1.06", "支付宝余额宝年化1.06%", "付款方式 转入零钱通")) {
            reject("收款成功", promo)
            val receipt = parse("收款成功", "1.00", promo)
            assertEquals(promo, "微信零钱", receipt.paymentMethod)
            assertEquals(promo, 1.0, receipt.amount, 0.0)
        }
        assertEquals("微信零钱通", parse("支付成功", "1.00", "支付方式 零线通").paymentMethod)
    }

    @Test fun splitPromotionalCardCannotOverrideTheReceipt() {
        val receipt = parse("你已收款，已存入微信零钱", "1.00", "零钱通", "七日年化", "1.06", "%")
        assertEquals("微信零钱", receipt.paymentMethod)
        assertEquals(1.0, receipt.amount, 0.0)
        assertEquals("微信零钱通", parse("付款成功", "1.00", "付款方式", "零钱通", "七日年化1.06%").paymentMethod)
        reject("付款成功", "1.06", "%")
        reject("付款成功", "￥", "1.06", "％")
        reject("退款成功", "退款金额 1.06", "%")
        reject("支付成功", "￥1.00", "付款方式：招商银行信用卡优惠")
    }

    @Test fun normalizationLeavesInvalidAmountsChatAndSlidesRejected() {
        for (token in listOf("例1.OO", "1.OO%", "I:00", "1/00", "l-00", "1.00％", "¥1，00.00",
            "¥1.23.45", "¥1.00%", "Ｙ０１月０１日", "l.000", "OOO", "O.OO", "1.0l%", "1 1.00")) {
            reject("收款成功", token)
        }
        for (field in listOf("订单号", "余额", "手续费", "交易时间", "原价")) {
            reject("支付成功", field, "￥", "１．００")
            reject("支付成功", field, "l.00")
        }
        assertEquals(1000.0, parse("账单详情", "￥１，０００．００").amount, 0.0)
        assertEquals("expense", parse("账单详情", "－１．００").type)
        assertEquals("income", parse("账单详情", "＋１．００").type)
        assertEquals("小I和OO", parse("支付成功", "小I和OO", "1.OO").merchant)
        reject("微信", "聊天记录", "刚刚支付成功了！", "1.00", "发送消息")
        reject("微信", "10:43", "刚刚收款成功了", "1.00", "按住说话")
        reject("微信", "刚才收款成功了", "1.00")
        reject("课件", "例题：收款成功的概率", "1.00")
        reject("微信", "请问已存入微信零钱吗？", "1.00")
        reject("微信", "聊天记录", "收款成功,已存入微信零钱", "1.00", "发送消息")
        reject("零钱通收益", "已转入零钱通", "1.00")
        reject("微信", "10:43", "微信转账", "１．００", "10:44", "10:45", "按住说话")
        reject("数学课件", "例题：支付成功的概率", "1.OO", "1.06%")
        reject("abcd支付成功", "1.00")
        reject("e支付成功，" + "字".repeat(20), "1.00")
    }

    @Test fun diagnosticEscapesHiddenCharactersButKeepsVisibleText() {
        assertEquals("¥ 1[U+00A0].[U+200B]00[U+FEFF][U+3000][U+0009]小熊🐼",
            escapeOcrLine("¥ 1\u00A0.\u200B00\uFEFF\u3000\t小熊🐼"))
    }

    @Test fun wechatBalancePayment() {
        val result = parse("微信支付", "支付成功", "校园便利店", "¥38.50", "支付方式 零钱", "完成")
        assertEquals(38.50, result.amount, 0.0)
        assertEquals("expense", result.type)
        assertEquals("校园便利店", result.merchant)
        assertEquals("微信零钱", result.paymentMethod)
        assertEquals("微信", result.channelHint)
    }

    @Test fun wechatMoneyFund() {
        val result = parse("付款成功", "西门面馆", "￥ 12.00", "付款方式：零钱通")
        assertEquals("微信零钱通", result.paymentMethod)
        assertEquals(12.0, result.amount, 0.0)
    }

    @Test fun implicitBalanceAndMerchantAboveAmount() {
        val result = parse("支付成功", "二食堂", "¥8.50", "完成")
        assertEquals("微信零钱", result.paymentMethod)
        assertEquals("二食堂", result.merchant)
    }

    @Test fun detailWithSignedDecimal() {
        val result = parse("账单详情", "便利店", "-38.50", "当前状态 支付成功", "支付方式 零钱", "交易单号 20261230213245")
        assertEquals("expense", result.type)
        assertEquals(38.5, result.amount, 0.0)
        assertEquals("便利店", result.merchant)
    }

    @Test fun detailWithMoneyFundAndMerchantField() {
        val result = parse("账单详情", "微信支付", "-￥15.00", "商户全称 青禾超市", "商品 日用品", "支付方式 零钱通")
        assertEquals("微信零钱通", result.paymentMethod)
        assertEquals("青禾超市", result.merchant)
        assertEquals("expense", result.type)
    }

    @Test fun merchantCanBeOnNextLine() {
        val result = parse("支付成功", "￥18.90", "收款方：", "南门早餐铺", "支付方式", "零钱")
        assertEquals("南门早餐铺", result.merchant)
    }

    @Test fun methodLabelsAreNotCounterparties() {
        assertEquals("小北书店", parse("付款成功", "小北书店", "¥8.00", "付款方式 零钱").merchant)
        assertNull(parse("已收款", "¥8.00", "收款方式 微信零钱").merchant)
        assertEquals("海棠小店", parse("支付成功", "¥8.00", "付款方式 零钱", "商品说明 海棠小店").merchant)
    }

    @Test fun explicitMethodBeatsUnrelatedWalletPromotion() {
        val result = parse("微信支付成功", "茶铺", "￥18.90", "支付方式", "零钱", "开通零钱通享收益")
        assertEquals("微信零钱", result.paymentMethod)
    }

    @Test fun balanceReceiptWithStatusClockAndPaymentTime() {
        for (status in listOf("支付成功", "已支付", "付款成功", "已付款", "支付完成")) {
            val result = parse("10:48", "微信支付", status, "校园便利店", "￥12.50", "支付时间 10:00", "完成")
            assertEquals(status, "expense", result.type)
            assertEquals(12.5, result.amount, 0.0)
        }
    }

    @Test fun bankBannersDoNotOverrideAnExplicitWallet() {
        for (label in listOf("支付方式", "付款方式", "收款方式", "退款方式", "退款去向", "退回方式", "退回至", "退款至", "到账方式")) {
            val result = parse("支付成功", "小吃店", "¥12.50", label, "零钱", "绑定银行卡立减5元", "信用卡优惠", "招商银行")
            assertEquals(label, "微信零钱", result.paymentMethod)
        }
        val lines = listOf("支付成功", "¥12.50", "支付方式：储蓄卡", "招商银行信用卡优惠")
        assertNull(ScreenshotPaymentParser.parse(lines))
        assertEquals("银行卡", ScreenshotPaymentParser.parse(lines, walletOnly = false)?.paymentMethod)
    }

    @Test fun bankFallbackFiltersPromotionsAndUnrelatedTails() {
        for (line in listOf("绑定银行卡立减5元", "信用卡优惠", "申请招商银行信用卡", "银行卡活动", "手机尾号1234")) {
            assertEquals(line, "微信零钱", parse("支付成功", "¥12.50", line).paymentMethod)
        }
        reject("支付成功", "¥12.50", "招商银行储蓄卡(7788)", "信用卡优惠")
        reject("支付成功", "¥12.50", "银行卡尾号7788")
    }

    @Test fun splitCreditCardFieldAndMissingFieldValue() {
        reject("付款成功", "￥25.00", "支付方式", "招商银行信用卡分期")
        reject("付款成功", "￥25.00", "支付方式", "支付时间 10:28", "借记卡")
        assertEquals("微信零钱", parse("付款成功", "￥25.00", "支付方式", "绑定银行卡立减5元").paymentMethod)
    }

    @Test fun checkIconsAndOcrLettersAreAllowedOnlyBeforeReceiptTitles() {
        for (title in listOf("✓ 支付成功", "√支付成功", "✔付款成功", "v支付成功", "O支付成功", "○支付成功", "【✓】 微信支付成功")) {
            assertEquals(title, "expense", parse(title, "￥18.50").type)
        }
        reject("要是支付成功", "¥18.50")
    }

    @Test fun missingMerchantDoesNotForceConfirmation() {
        val result = parse("微信支付", "支付成功", "¥12.00", "完成")
        assertNull(result.merchant)
        val payment = result.toPayment("screenshot:15:1200:expense")
        assertEquals(ParseConfidence.HIGH, payment.confidence)
        assertNull(payment.merchant)
        assertNull(payment.uncertainReason)
        assertEquals("screenshot", payment.notifyOrigin)
        assertEquals("screenshot:15:1200:expense", payment.notificationKey)
        assertEquals(ParseConfidence.HIGH, parse("支付成功", "奶茶店", "￥18.00").toPayment("key").confidence)
    }

    @Test fun debitAndCreditCardsRequireOptIn() {
        for ((method, name) in listOf(
            "招商银行储蓄卡(1234)" to "招商银行", "中国工商银行信用卡（8910）" to "工商银行",
            "建设银行(7810)" to "建设银行", "中国农业银行借记卡" to "农业银行"
        )) {
            val lines = listOf("账单详情", "水果店", "-12.30", "支付方式 $method")
            assertNull(ScreenshotPaymentParser.parse(lines))
            val result = checkNotNull(ScreenshotPaymentParser.parse(lines, walletOnly = false))
            assertEquals(name, result.paymentMethod)
            assertEquals("微信", result.channelHint)
            assertEquals(12.30, result.amount, 0.0)
        }
    }

    @Test fun bankMarkerOutsideMethodRowAlsoBlocks() {
        for (marker in listOf("储蓄卡", "信用卡", "银行卡", "借记卡", "尾号 1234", "卡（8888）")) {
            reject("支付成功", "便利店", "¥19.00", "付款方式", marker)
        }
    }

    @Test fun partialRefundIgnoresOriginalTotal() {
        val lines = listOf("账单详情", "青禾超市", "-88.00", "当前状态 退款已到账", "退款金额 ￥12.00", "退款去向 零钱")
        val receipt = checkNotNull(ScreenshotPaymentParser.parse(lines))
        assertEquals("refund", receipt.type)
        assertEquals(12.0, receipt.amount, 0.0)
        assertEquals(RefundReconciler.Route.REFUND, RefundReconciler.route(receipt.toPayment("k").type, lines.joinToString("\n")))
    }

    @Test fun refundSuccessAndSignedOrBareAmount() {
        for (status in listOf("退款成功", "已退款", "退款到账", "已部分退款", "已全额退款")) {
            val result = parse("账单详情", "¥90.00", status, "退款金额：", "8.20元", "支付方式 零钱通")
            assertEquals("refund", result.type)
            assertEquals(8.2, result.amount, 0.0)
        }
        assertEquals("refund", parse("退款成功", "+￥9.99", "退回至 零钱").type)
    }

    @Test fun refundReviewCannotOffsetUntilConfirmed() {
        val result = parse("退款成功", "退款金额 ￥9.99", "商户全称 雨林咖啡")
        val income = result.toPayment("k")
        val refund = RefundRecord(amount = income.amount, merchant = income.merchant, paymentMethod = income.paymentMethod,
            channelHint = income.channelHint, refundTime = 100_000L)
        val original = Transaction(id = 42, amount = 19.99, merchant = "雨林咖啡", paymentMethod = "微信零钱",
            source = "auto", type = "expense", notificationKey = "ch:微信", transactionTime = 10_000L)
        assertEquals(42L, RefundReconciler.assignOriginal(listOf(original), refund).originalTransactionId)
        assertNull(RefundReconciler.assignOriginal(listOf(original), refund, holdForReview = true).originalTransactionId)
    }

    @Test fun refundButtonIsNotARefund() {
        for (menu in listOf("申请退款", "退款", "退款规则", "查看退款记录", "查看退款到账进度", "退款到账时间",
            "退款说明", "退款记录", "查看退款详情", "查看退款进度", "申请退款 >", "退款保障")) {
            val expense = listOf("账单详情", "支付成功", "-15.00", "支付方式 零钱", menu)
            assertEquals(menu, "expense", ScreenshotPaymentParser.parse(expense)?.type)
            assertFalse(menu, "退款" in ScreenshotPaymentParser.captureText(expense))
            val lines = listOf("账单详情", "+15.00", menu)
            val payment = checkNotNull(ScreenshotPaymentParser.parse(lines)).toPayment("k")
            assertEquals("income", payment.type)
            assertEquals(RefundReconciler.Route.ORDINARY,
                RefundReconciler.route(payment.type, ScreenshotPaymentParser.captureText(lines)))
        }
    }

    @Test fun spacedRefundStatusStillRoutesToRefund() {
        val lines = listOf("账单详情", "当前状态 退 款 成 功", "退款金额 +¥12.00")
        val receipt = checkNotNull(ScreenshotPaymentParser.parse(lines))
        assertEquals("refund", receipt.type)
        assertEquals(RefundReconciler.Route.REFUND,
            RefundReconciler.route(receipt.toPayment("k").type, ScreenshotPaymentParser.captureText(lines)))
    }

    @Test fun footerButtonsOnOneOcrLineCannotChangeTheRoute() {
        for (amount in listOf("-12.50", "+12.50")) {
            val lines = listOf("账单详情", amount, "支付方式 零钱", "微信支付中心", "申请退款 | 查看退款记录 >")
            val receipt = checkNotNull(ScreenshotPaymentParser.parse(lines))
            assertEquals(if (amount.first() == '-') "expense" else "income", receipt.type)
            assertEquals(RefundReconciler.Route.ORDINARY,
                RefundReconciler.route(receipt.toPayment("key").type, ScreenshotPaymentParser.captureText(lines)))
        }
        reject("退款详情", "退款已取消", "退款金额 ¥12.50")
        reject("退款处理中", "预计明天到账", "退款金额 ¥12.50")
    }

    @Test fun refundPageMustNotBeBookedAsAnExpenseOrOrdinaryIncome() {
        for (header in listOf("退款详情", "微信支付退款通知")) {
            reject(header, "¥36.00")
            val lines = listOf(header, "+36.00", "当前状态 已到账", "退款去向 微信零钱")
            val receipt = checkNotNull(ScreenshotPaymentParser.parse(lines))
            assertEquals("refund", receipt.type)
            assertEquals(RefundReconciler.Route.REFUND,
                RefundReconciler.route(receipt.toPayment("k").type, ScreenshotPaymentParser.captureText(lines)))
        }
    }

    @Test fun brokenRefundAmountCannotFallBackToOriginal() {
        reject("账单详情", "-98.00", "退款成功", "退款金额 ￥1…")
        reject("账单详情", "¥98.00", "退款成功", "退款金额")
        reject("账单详情", "¥98.00", "退款已到账", "退款金额 0.00元")
        reject("账单详情", "-98.00", "已部分退款")
        reject("账单详情", "退款成功", "退款金额", "¥5 50.00")
    }

    @Test fun unfinishedAndFailedReceiptsAreIgnored() {
        for (status in listOf("退款处理中", "待退款", "退款未到账", "退款失败", "交易关闭", "待支付", "交易失败", "支付中")) {
            reject("账单详情", "¥18.00", "当前状态 $status")
        }
    }

    @Test fun incomeByReceiptContext() {
        for (status in listOf("二维码收款", "已收款", "收款成功", "收款到账通知", "收到转账", "转账收款", "转账已收款", "已到账")) {
            val result = parse("微信支付", status, "￥25.60", "付款方 王同学")
            assertEquals(status, "income", result.type)
            assertEquals("王同学", result.merchant)
        }
    }

    @Test fun wechatIncomingTransferAndWalletCreditedWording() {
        for (status in listOf("已收钱", "已收款", "已存入零钱", "已转入零钱", "已转入微信零钱", "钱已存入零钱",
            "已收到转账", "转账已到账", "收款已到账", "收款成功", "已入账")) {
            val receipt = parse("微信转账", status, "18.50", "付款方 张同学")
            assertEquals(status, "income", receipt.type)
            assertEquals("微信零钱", receipt.paymentMethod)
            assertEquals("张同学", receipt.merchant)
        }
        assertEquals("income", parse("微信转账", "￥18.50", "已存入零钱").type)
    }

    @Test fun signedIncomeOnBillDetail() {
        for (amount in listOf("+100.00", "+ ￥ 100.00", "¥+100.00", "＋100.00")) {
            val result = parse("账单详情", "微信转账", amount, "收款方式 零钱")
            assertEquals("income", result.type)
            assertEquals(100.0, result.amount, 0.0)
        }
    }

    @Test fun outgoingTransferDoesNotBecomeIncome() {
        assertEquals("expense", parse("账单详情", "微信转账", "-100.00", "对方已收款").type)
    }

    @Test fun alipayMoneyFundAndBalance() {
        for (method in listOf("余额宝", "余额", "花呗")) {
            val result = parse("支付宝", "交易成功", "小北书店", "¥46.30", "付款方式 $method")
            assertEquals("支付宝$method", result.paymentMethod)
            assertEquals("支付宝", result.channelHint)
        }
    }

    @Test fun currencyCodesAndPriority() {
        for (amount in listOf("RMB 1,239.50", "CNY1239.50", "￥ 1239.50", "-¥1,239.50")) {
            val result = parse("支付成功", "-1.00", "账户余额 333.00", amount, "订单号 999999999999")
            assertEquals(1239.5, result.amount, 0.0)
        }
    }

    @Test fun splitCurrencyAndSignKeepMerchantAndDirection() {
        for (symbol in listOf("¥", "￥", "Y", "-¥", "+￥", "-Y", "-", "+")) {
            val receipt = parse("支付成功", "二食堂", symbol, "18.50", "支付方式 零钱")
            assertEquals(symbol, 18.5, receipt.amount, 0.0)
            assertEquals("二食堂", receipt.merchant)
            assertEquals(if (symbol.startsWith("+")) "income" else "expense", receipt.type)
        }
        assertEquals(18.5, parse("退款成功", "退款金额", "￥", "18.50").amount, 0.0)
        reject("支付成功", "￥", "1 8.50")
    }

    @Test fun currencyInsideOcrLineWithTrailingDecoration() {
        for (line in listOf("Y18.50", "Y 18.50", "-Y18.50", "实付 ¥18.50✓", "共计￥18.50元 >", "本次扣款 RMB18.50")) {
            assertEquals(line, 18.5, parse("支付成功", line).amount, 0.0)
        }
        assertEquals("income", parse("账单详情", "+Y9.99").type)
        for (line in listOf("Y18", "Y18.5", "Y18.500", "PAY18.50", "¥12:34", "¥2026-12-30", "¥19.9…", "¥1.23.4")) {
            reject("支付成功", line)
        }
    }

    @Test fun bareDecimalsNeedStrongReceiptAndCannotComeFromOtherFields() {
        assertEquals(12.0, parse("账单详情", "12.00").amount, 0.0)
        assertEquals(18.5, parse("支付成功", "二食堂", "18.50", "21.50", "完成").amount, 0.0)
        assertEquals(19.5, parse("支付成功", "18.50", "¥19.50").amount, 0.0)
        assertEquals(19.5, parse("支付成功", "18.50", "-19.50").amount, 0.0)
        for (label in listOf("余额", "剩余", "尾号", "卡号", "订单号", "交易时间", "优惠", "原价", "手续费", "原支付金额")) {
            reject("支付成功", label, "18.50")
            reject("支付成功", label, "￥", "18.50")
        }
        reject("支付成功", "2026-12-31", "10:00", "1234567.89", "尾号1234")
        reject("微信转账", "18.50")
        reject("数学课件", "例题三", "18.50", "¥18.50")
    }

    @Test fun strictAmountBoundsAndPrecision() {
        for (amount in listOf("￥0", "¥0.00", "¥1000000.01", "¥12345678.00", "-0.00", "-5", "+5.2", "¥1.223", "¥10,22.00", "¥19.9…", "12.0")) {
            reject("账单详情", amount)
        }
        assertEquals(1_000_000.0, parse("账单详情", "-1000000.00").amount, 0.0)
    }

    @Test fun orderTimeBalanceAndCardTailNeverBecomeAmount() {
        for (line in listOf("余额 ¥600.00", "剩余 ￥33.00", "商户单号 ¥111.11", "订单号 20261230123456",
            "支付时间 12:34", "交易时间 2026-12-30 20:19:51", "尾号 ¥1234", "优惠 ¥2.50", "手续费 ¥9.90")) {
            assertNull(line, ScreenshotPaymentParser.parse(listOf("支付成功", line), walletOnly = false))
        }
        reject("账单详情", "账户余额", "¥328.00")
        reject("账单详情", "订单号", "-1234.56")
    }

    @Test fun chatAndMoneyMentionsAreRejected() {
        for (chrome in listOf("按住说话", "发送消息", "聊天记录", "以下为新消息", "撤回了一条消息")) {
            reject("微信", "李同学", "微信转账", "¥60.00", chrome)
        }
        reject("微信", "12:34", "微信转账", "¥60.00", "12:35", "12:36", "发送")
        reject("微信", "我刚才支付成功了", "￥50.00")
        assertEquals("expense", parse("微信转账", "-56.00", "9:30", "09：30", "09:31").type)
        assertEquals("expense", parse("微信支付", "支付成功", "¥60.00", "按住说话", "12:34", "12:35", "12:36").type)
    }

    @Test fun rejectionReasonsDistinguishOcrChatStatusWalletAndAmount() {
        fun reason(expected: String, vararg lines: String) {
            val outcome = ScreenshotPaymentParser.parseDetailed(lines.toList())
            assertNull(outcome.receipt)
            assertEquals(expected, outcome.rejectReason)
        }
        reason("未识别到文字", " ")
        reason("截图文字过多", "长".repeat(1401))
        reason("聊天页/非回执页", "微信", "按住说话", "¥18.50")
        reason("未匹配到支付回执", "例题", "18.50")
        reason("交易未完成或失败", "支付失败", "¥18.50")
        reason("已跳过银行卡支付", "支付成功", "¥18.50", "付款方式 信用卡")
        reason("未识别到有效金额", "支付成功", "订单号 1234567")
        reason("金额异常或超出范围", "支付成功", "¥1000000.01")
        reason("退款状态不明确", "退款成功", "¥18.50", "运费险")
        val ok = ScreenshotPaymentParser.parseDetailed(listOf("支付成功", "¥18.50"))
        assertNull(ok.rejectReason)
        assertEquals("expense", ok.receipt?.type)
    }

    @Test fun structuredBillCanHaveMultipleTimes() {
        val result = parse("微信支付", "账单详情", "同心便利", "-45.30", "付款时间 12:34", "交易时间 12:35", "支付方式 零钱")
        assertEquals(45.3, result.amount, 0.0)
    }

    @Test fun ordinaryPhotosAndLectureSlidesAreIgnored() {
        reject("例题 3", "月末余额", "¥500.00", "所得税率 10%")
        reject("应付金额", "¥15.00", "确认支付")
        reject("微信支付", "¥15.00", "红包封面")
        reject("微信", "零钱", "-38.50")
    }

    @Test fun emptyAndOversizedInput() {
        reject()
        reject("", "   ")
        reject("支付成功", "¥4.25", "长".repeat(1400))
    }

    @Test fun screenshotMetadata() {
        assertTrue(isScreenshotCandidate("Pictures/Screenshots/", "IMG_01.png", null))
        assertTrue(isScreenshotCandidate("DCIM/screenshots", null, null))
        assertTrue(isScreenshotCandidate(null, null, "ScReEnShOtS"))
        assertTrue(isScreenshotCandidate(null, "Screenshot_20261230.png", null))
        assertTrue(isScreenshotCandidate(null, "截图_2026.jpg", null))
        assertTrue(isScreenshotCandidate(null, "截屏_2026.png", null))
        assertFalse(isScreenshotCandidate("DCIM/Camera", "IMG_001.jpg", "Camera"))
        assertFalse(isScreenshotCandidate("Pictures/WeiXin", "wx_26.png", "WeiXin"))
        assertFalse(isScreenshotCandidate("Download", "receipt.jpg", "Download"))
        assertFalse(isScreenshotCandidate(null, null, null))
    }

    @Test fun chineseFoldersAndLegacyDataPaths() {
        for (name in listOf("截图", "截屏", "Screenshots")) {
            val path = "/storage/emulated/0/DCIM/$name/IMG_01.png"
            assertTrue(isScreenshotCandidate(null, "IMG_01.png", name))
            assertTrue(isScreenshotCandidate("图片/$name/", null, null))
            assertTrue(isScreenshotCandidate(null, null, null, path))
            assertTrue(isScreenshotCandidate("  ", null, null, path))
            assertFalse(isScreenshotCandidate("DCIM/Camera/", null, null, path))
        }
        assertFalse(isScreenshotCandidate("", "", "", ""))
    }

    @Test fun foregroundTimeUsesOnlyValidDateTakenWithGracePeriod() {
        val row = ScreenshotRow(5, candidate = true, pending = false, dateTaken = 0L)
        assertTrue(row.fromForeground(true, 10_999L))
        assertFalse(row.fromForeground(false, 10_999L))
        assertFalse(row.copy(dateTaken = 10_999L).fromForeground(false, 10_999L))
        assertFalse(row.copy(dateTaken = 9_499L).fromForeground(false, 10_999L))
        assertTrue(row.copy(dateTaken = 9_498L).fromForeground(false, 10_999L))
    }

    @Test fun hiddenInsertWithoutSecondNotificationIsRetriedTwice() = runBlocking {
        val screenshot = ScreenshotRow(10, true, false, 0L)
        val other = ScreenshotRow(11, false, false, 0L)
        val delays = mutableListOf<Long>()
        var queries = 0
        val rows = queryScreenshotBatch(
            query = {
                when (++queries) {
                    1 -> emptyList()
                    2 -> listOf(other)
                    else -> listOf(screenshot, other)
                }
            },
            changedWithin = { delays.add(it); false },
        )
        assertEquals(listOf(500L, 1200L), delays)
        assertEquals(listOf(screenshot, other), rows)
        assertEquals(3, queries)
    }

    @Test fun emptyMediaStoreStopsAfterTwoRescansAndReadyRowsDoNotWait() = runBlocking {
        var queries = 0
        val empty = queryScreenshotBatch(query = { queries++; emptyList() }, changedWithin = { false })
        assertTrue(empty.orEmpty().isEmpty())
        assertEquals(3, queries)
        val ready = listOf(ScreenshotRow(12, true, false, 0L))
        assertEquals(ready, queryScreenshotBatch({ ready }, { error("ready row should not wait") }))
    }

    @Test fun changesDuringBackoffWakeImmediatelyAndResetTheRetryBudget() = runBlocking {
        val delays = mutableListOf<Long>()
        queryScreenshotBatch(query = { emptyList() }, changedWithin = {
            delays.add(it)
            delays.size == 2
        })
        assertEquals(listOf(500L, 1200L, 500L, 1200L), delays)
    }

    @Test fun permissionChangesAtApi33() {
        assertEquals(Manifest.permission.READ_EXTERNAL_STORAGE, ScreenshotPrefs.requiredImagePermission(32))
        assertEquals(Manifest.permission.READ_MEDIA_IMAGES, ScreenshotPrefs.requiredImagePermission(33))
        assertEquals(Manifest.permission.READ_MEDIA_IMAGES, ScreenshotPrefs.requiredImagePermission(34))
    }

    @Test fun screenshotOriginSurvivesStorage() {
        assertEquals("screenshot", DedupHelper.ORIGIN_SCREENSHOT)
        val stored = DedupHelper.appendNoticeKeys(null,
            DedupHelper.withChannelHint(listOf("screenshot:7:900:expense"), "微信", DedupHelper.ORIGIN_SCREENSHOT))
        assertEquals("screenshot", DedupHelper.originFromStoredKey(stored))
        assertTrue(DedupHelper.hasBothSides(DedupHelper.appendNoticeKeys(stored,
            listOfNotNull(DedupHelper.originToken(DedupHelper.ORIGIN_BANK_SMS)))))
    }

    @Test fun bankAndScreenshotDeduplicateInEitherOrder() {
        val screenshot = PaymentSignature(900L, "expense", "餐厅", "微信零钱", 1_000L, "微信", DedupHelper.ORIGIN_SCREENSHOT)
        for (origin in listOf(DedupHelper.ORIGIN_BANK, DedupHelper.ORIGIN_BANK_SMS)) {
            val bank = PaymentSignature(900L, "expense", null, "工商银行", 177_000L, "微信", origin)
            assertTrue(DedupHelper.paymentsAreDuplicate(screenshot, bank))
            assertTrue(DedupHelper.paymentsAreDuplicate(bank, screenshot))
            assertTrue(DedupHelper.paymentsAreDuplicate(bank, screenshot.copy(paymentMethod = "工商银行")))
            assertFalse(DedupHelper.paymentsAreDuplicate(bank, screenshot.copy(amountCents = 899L)))
            assertFalse(DedupHelper.paymentsAreDuplicate(bank, screenshot.copy(type = "income")))
            assertFalse(DedupHelper.paymentsAreDuplicate(bank, screenshot.copy(channelHint = "支付宝")))
            assertFalse(DedupHelper.paymentsAreDuplicate(screenshot, bank.copy(transactionTime = 181_000L)))
        }
    }

    @Test fun findDuplicateReadsBankOriginsAndIgnoresSimulations() = runBlocking {
        val bank = Transaction(id = 8, amount = 9.0, type = "expense", paymentMethod = "工商银行",
            source = "sms", notificationKey = "ch:微信,os:1", transactionTime = 10_000L)
        val simulated = bank.copy(id = 9, notificationKey = "sim:test,os:1", transactionTime = 170_000L)
        val dao = Proxy.newProxyInstance(TransactionDao::class.java.classLoader, arrayOf(TransactionDao::class.java)) {
                _, method, _ ->
            check(method.name == "getByTimeRangeOnce")
            listOf(bank, simulated)
        } as TransactionDao
        val duplicate = DedupHelper.findDuplicate(dao, 900L, "expense", "餐厅", "微信零钱", 175_000L, "微信",
            DedupHelper.ORIGIN_SCREENSHOT)
        assertEquals(bank.id, duplicate?.id)
    }

    @Test fun pendingRowsWaitThenRecognizeOnce() {
        val cursor = ScreenshotCursor(100)
        assertEquals(Action.SKIP, cursor.advance(99, true, false, false))
        repeat(3) {
            assertEquals(Action.RETRY, cursor.advance(101, true, false, true))
            assertEquals(100L, cursor.lastSeenId)
        }
        assertEquals(Action.RECOGNIZE, cursor.advance(101, true, false, false))
        assertEquals(Action.SKIP, cursor.advance(101, true, false, false))
        assertEquals(101L, cursor.lastSeenId)
    }

    @Test fun stuckRowsCannotBlockForever() {
        val cursor = ScreenshotCursor(8)
        repeat(6) { assertEquals(Action.RETRY, cursor.advance(9, true, false, true)) }
        assertEquals(Action.SKIP, cursor.advance(9, true, false, true))
        assertEquals(Action.RECOGNIZE, cursor.advance(10, true, false, false))
    }

    @Test fun foregroundAndNonScreenshotsAdvanceSilently() {
        val cursor = ScreenshotCursor(5)
        assertEquals(Action.SKIP, cursor.advance(6, true, true, true))
        assertEquals(Action.SKIP, cursor.advance(6, true, false, false))
        assertEquals(Action.SKIP, cursor.advance(7, false, false, true))
        assertEquals(7L, cursor.lastSeenId)
    }

    @Test fun sampleSizePowersOfTwo() {
        assertEquals(1, screenshotSampleSize(1600, 900))
        assertEquals(2, screenshotSampleSize(1080, 2400))
        assertEquals(4, screenshotSampleSize(3201, 1600))
        assertEquals(8, screenshotSampleSize(1440, 10000))
    }

    @Test fun smallCurrencySymbolCanShareTheLargeAmountBand() {
        for (symbolY in listOf(80f, 100f, 120f)) {
            val lines = listOf(
                OcrLine("1.00", 130, 100f, 60), OcrLine("￥", 100, symbolY, 14),
                OcrLine("支付成功", 130, 42f, 26), OcrLine("完成", 135, 157f, 20)
            )
            val grouped = groupScreenshotLines(lines)
            assertEquals(listOf("支付成功", "￥ 1.00", "完成"), grouped)
            assertEquals(1.0, checkNotNull(ScreenshotPaymentParser.parse(grouped)).amount, 0.0)
        }
    }

    @Test fun spatialBandsPreserveLeftToRightLabels() {
        val lines = listOf(
            OcrLine("零钱", 380, 200f, 20), OcrLine("付款方式", 10, 211f, 22),
            OcrLine("支付成功", 360, 101f, 30), OcrLine("当前状态", 8, 95f, 24),
            OcrLine("完成", 200, 224f, 20)
        )
        assertEquals(listOf("当前状态 支付成功", "付款方式 零钱", "完成"), groupScreenshotLines(lines))
    }
}
