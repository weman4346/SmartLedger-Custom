package com.smartledger.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import com.smartledger.util.FxRates
import com.smartledger.util.RawCaptureLogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

data class SmsPart(val sender: String, val body: String, val timestamp: Long)

fun concatenateSmsParts(parts: List<SmsPart>): List<SmsPart> =
    parts.groupBy { it.sender }.map { (sender, chunks) ->
        SmsPart(sender, chunks.joinToString("") { it.body }, chunks.minOf { it.timestamp })
    }

data class ParsedSmsResult(
    val amount: Double,
    val type: String,
    val merchant: String?,
    val paymentMethod: String,
    val timestamp: Long,
    val channelHint: String?,
    val currency: String,
    val originalAmount: Double?,
    val exchangeRate: Double,
)

private const val LEDGER_VERBS =
    "支出|收入|消费|扣款|存入|转入|转出|付款|扣费|到账|退款成功|退款|退回|退货入账|退货|冲正|撤销|入账|收款|理赔|保险赔付|保费赔付|" +
        "网络支付|网上支付|快捷支付|移动支付|扫码支付|支付了|支付|转账入账|收到转账|转账|汇出|汇入|银联代付|网联付款"
private const val SMS_AMOUNT = "(\\d[\\d,]*(?:\\.\\d{1,2})?)(?!\\d|[.,]\\d)"
private const val CNY_AMOUNT = "\\s*(?:人民币|RMB)?\\s*[¥￥]?$SMS_AMOUNT"
private val TIGHT_LEDGER = Regex(
    "退款(?:金额|成功|到账|入账)?[：:\\s]*$CNY_AMOUNT|" +
        "(?:$LEDGER_VERBS)(?:\\s*(?:转出|支出|扣款|汇出|入账))?$CNY_AMOUNT|" +
        "向[^,。;；]{1,24}(?:支付|转账|付款)$CNY_AMOUNT|" +
        "(?:支出|收入|消费|转入|入账|退款|退回|退货)\\([^)]{0,80}\\)\\s*$SMS_AMOUNT|" +
        "(?:$LEDGER_VERBS)[，,:：\\s]{0,4}金额$CNY_AMOUNT"
)
// 黑名单必须先于紧凑规则。「本期消费2341.50元」本身命中紧凑规则，只有黑名单拦得住。
// 「本期」不能单独列入：真实消费短信常在末尾写「本期可用额度」。
private val SMS_BILL_OR_PROMO = listOf(
    "账单已出", "本期账单", "本期应还", "应还", "账单日", "还款日", "消费积分", "消费满", "退货无忧", "退款保障", "领券", "限时优惠",
    "最高立减", "随机立减", "可分期", "免息", "邀您", "积分到账"
)

private val bankIdentifiers = mapOf(
    "工商银行" to "工商银行",
    "工行" to "工商银行",
    "工商" to "工商银行",
    "建设银行" to "建设银行",
    "建行" to "建设银行",
    "中国银行" to "中国银行",
    "中行" to "中国银行",
    "农业银行" to "农业银行",
    "农行" to "农业银行",
    "招商银行" to "招商银行",
    "招行" to "招商银行",
    "邮政" to "邮政储蓄",
    "邮储" to "邮政储蓄",
    "浦发" to "浦发银行",
    "民生" to "民生银行",
    "光大" to "光大银行",
    "兴业" to "兴业银行",
    "平安" to "平安银行",
    "中信" to "中信银行",
    "交通银行" to "交通银行",
    "交行" to "交通银行",
    "建设" to "建设银行",
    "农业" to "农业银行",
    "招商" to "招商银行",
    "交通" to "交通银行",
)

private val expenseKeywords = listOf(
    "扣款", "支出", "消费", "付款", "转出", "扣费", "交易支出",
    "网络支付", "网上支付", "快捷支付", "移动支付", "扫码支付", "支付了", "支付", "转账", "汇出", "银联代付", "网联付款"
)

private val incomingTransfers = listOf("转账入账", "转入", "收到转账", "汇入")
private val incomeKeywords = listOf(
    "到账", "收入", "存入", "退款", "退回", "退货", "冲正", "撤销", "入账", "收款", "理赔", "赔付"
) + incomingTransfers

private val merchantPatterns = listOf(
    NotificationParser.bankMerchant,
    NotificationParser.shortCompletionMerchant,
    Regex("商户(?:名称|名)?[：:]?\\s*([^,。;；]+)"),
    Regex("\\d\\s*\\(([A-Za-z][^)]{1,60})\\)")
)

/**
 * 「将于某日自动扣款2000元」是还款提醒。已经写成支出(或消费(的动账照记。
 * 「支付了 / 免密支付」不走这条。
 */
private fun isScheduledDebitReminder(body: String): Boolean {
    if (body.contains("支付了") || body.contains("免密支付")) return false
    if (body.contains("支出(") || body.contains("消费(")) return false
    if (!body.contains("将于")) return false
    return body.contains("扣款")
}

/** 只去掉「余额12.00元」「余额：1234.56元」，不能把后面的交易金额一起删掉。 */
private fun maskedSms(body: String): String {
    return body
        .replace(Regex("(?:尾号|账户)\\*{0,8}\\d{4}"), "")
        .replace(Regex("(?:交易后|当前|可用|账户)?余额(?:为|是)?\\s*[:：]?\\s*(?:人民币|RMB)?\\s*[¥￥]?\\s*[\\d,]+(?:\\.\\d{1,2})?\\s*元?"), "")
}

private val senderSeparators = Regex("[\\s-]+")
private val mobileNumber = Regex("(?<!\\d)(?:\\+86)?1[3-9]\\d{9}(?!\\d)")
private val bankShortcode = Regex("(?:106\\d*95\\d{3}|95\\d{3}\\d{0,4})")
private val carrierNumber = Regex("106\\d+")
private val bocomNumber = Regex("(?:106\\d*95559|95559\\d*)")
private val cmbNumber = Regex("(?:106\\d*95555|95555\\d*)")
internal val smsSecrets = listOf("验证码", "动态码", "校验码", "密码", "口令")

private fun normalizedSender(sender: String) = sender.replace(senderSeparators, "").removePrefix("+86")

private fun senderBank(sender: String): String? = when {
    bocomNumber.matches(sender) || "交通银行" in sender || "交行" in sender -> "交通银行"
    cmbNumber.matches(sender) || "招商银行" in sender || "招行" in sender -> "招商银行"
    else -> bankIdentifiers.values.firstOrNull(sender::contains)
}

/** 先看发件人，个人号码、普通联系人和验证码标题均不读取正文。 */
internal fun isBankSmsCandidate(sender: String): Boolean {
    val id = normalizedSender(sender)
    if (mobileNumber.containsMatchIn(id) || smsSecrets.any(id::contains)) return false
    return bankShortcode.matches(id) || carrierNumber.matches(id) || senderBank(id) != null
}

internal fun isBankDiagnosticSms(sender: String, body: String): Boolean {
    if (!isBankSmsCandidate(sender) || smsSecrets.any(body::contains)) return false
    val id = normalizedSender(sender)
    return !carrierNumber.matches(id) || bankShortcode.matches(id) ||
        "银行" in body || bankIdentifiers.keys.any(body::contains)
}

/**
 * 入账金额必须来自闸门命中的那一组数字。
 * 不能再全文搜索第一个「数字+元」，否则商户名里的「9.9元专区」会盖过真正的 30 元。
 */
fun parseSmsEvent(
    sender: String,
    body: String,
    timestamp: Long,
    fxRateLookup: (String) -> Double = FxRates::defaultRate,
): ParsedSmsResult? {
    // 空发件人仅用于离线正文解析。实际接收入口必须提供可识别的银行来源。
    if (sender.isBlank()) {
        if (smsSecrets.any(body::contains)) return null
    } else if (!isBankDiagnosticSms(sender, body)) return null
    val text = NotificationParser.normalizeNotificationText(body)
    if (NotificationParser.isPreAuthFreeze(text)) return null
    val senderBank = senderBank(normalizedSender(sender))
    val bank = senderBank ?: bankIdentifiers.entries.firstOrNull { it.key in text }?.value
        ?: if ("银行" in text) "银行卡" else return null
    if (NotificationParser.isCreditCardRepayment(text)) return null
    if (NotificationParser.isCreditProductPayment(text)) return null
    if (SMS_BILL_OR_PROMO.any { text.contains(it) } &&
        !NotificationParser.isCompletedCreditRepayment(text)
    ) {
        return null
    }
    if (isScheduledDebitReminder(text)) return null
    if (isCouponComeOn(text)) return null
    val ledger = maskedSms(text)
    val type = smsType(text)
    val masked = if (type == "income") NotificationParser.refundMoneyText(ledger) ?: ledger else ledger
    val fx = NotificationParser.foreignAmount(masked, fxRateLookup)
    val amount = fx?.amount ?: run {
        if (senderBank == null && listOf("元", "¥", "人民币", "金额").none(text::contains)) return null
        val match = TIGHT_LEDGER.find(masked) ?: return null
        val tail = masked.substring(match.range.last + 1).trimStart()
        if (tail.startsWith("积分") || tail.startsWith("次")) return null
        val raw = match.groupValues.lastOrNull { it.firstOrNull()?.isDigit() == true } ?: return null
        NotificationParser.parseAmountToken(raw) ?: return null
    }
    val merchant = merchantPatterns.firstNotNullOfOrNull { it.find(text)?.groupValues?.get(1) }
        ?.let(NotificationParser::cleanMerchant)
        ?.takeUnless(DedupHelper::isGenericMerchant)
    if (RefundReconciler.route(type, text) == RefundReconciler.Route.SKIP) return null
    if (amount <= 0.0 || !amount.isFinite()) return null
    return ParsedSmsResult(
        amount, type, merchant, bank, timestamp, DedupHelper.inferChannelHint(text),
        fx?.currency ?: "CNY", fx?.originalAmount, fx?.exchangeRate ?: 1.0
    )
}

/** 「消费30元得50元代金券」是营销，不是一笔 30 元的消费。 */
private fun isCouponComeOn(body: String): Boolean {
    val text = body.replace('，', ',')
    if (!text.contains("券") && !text.contains("礼")) return false
    return Regex("(?:$LEDGER_VERBS)$CNY_AMOUNT\\s*元\\s*[得送返赠]")
        .containsMatchIn(text)
}

/**
 * 支出( 比后文的「退款处理中」更说明方向。没有括号时，退款和到账仍记收入。
 */
private fun smsType(body: String): String {
    val text = body.replace('，', ',')
    val isExpense = expenseKeywords.any { text.contains(it) }
    val isIncome = incomeKeywords.any { text.contains(it) }
    return when {
        NotificationParser.hasExpenseEntry(text) -> "expense"
        text.contains("收入(") || incomingTransfers.any(text::contains) -> "income"
        RefundReconciler.isFreightInsuranceOrClaim(text) && !isExpense -> "income"
        isIncome && !isExpense -> "income"
        isExpense && !isIncome -> "expense"
        RefundReconciler.isRefundText(text) || text.contains("到账") -> "income"
        else -> "expense"
    }
}

/** 三个实时短信入口共用隐私筛选、入账和诊断。多段短信必须先拼接再检查验证码。 */
internal suspend fun captureBankSms(context: Context, source: String, message: SmsPart) {
    val (sender, body, timestamp) = message
    if (!isBankDiagnosticSms(sender, body)) return
    val time = timestamp.takeIf { it > 0 } ?: System.currentTimeMillis()
    val outcome = try {
        AutoCapture.sms(context, message.copy(timestamp = time))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        AutoCapture.Outcome(status = "解析失败", detail = "短信保存失败")
    }
    RawCaptureLogStore.record(context, source, sender, body, outcome.status, outcome.detail)
}

/** 短信兜底通道。解析只依赖拼接后的正文、发件人和汇率。 */
class SmsReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "SmsReceiver"
    }

    internal fun shouldAcceptBankSms(body: String) = extractLedgerAmount(body) != null
    internal fun extractLedgerAmount(body: String) = parseSmsEvent("", body, 0)?.amount
    internal fun ledgerType(body: String) = smsType(body)
    internal fun maskSmsBalance(body: String) = maskedSms(body)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
                val parts = messages.mapNotNull { sms ->
                    val sender = sms.displayOriginatingAddress.orEmpty()
                    if (!isBankSmsCandidate(sender)) return@mapNotNull null
                    SmsPart(sender, sms.messageBody.orEmpty(), sms.timestampMillis)
                }
                for (message in concatenateSmsParts(parts)) {
                    captureBankSms(appContext, "短信", message)
                }
            } catch (_: Exception) {
                Log.e(TAG, "SMS handle failed")
            } finally {
                pendingResult.finish()
            }
        }
    }
}
