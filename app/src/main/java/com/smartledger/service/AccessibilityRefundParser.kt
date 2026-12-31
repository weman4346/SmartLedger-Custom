package com.smartledger.service

import com.smartledger.util.CurrencyUtil
import com.smartledger.util.FxRates
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** 只返回结构化字段，不把屏幕正文传给入账、分类或日志。 */
object AccessibilityRefundParser {
    data class Card(
        val amount: Double, val currency: String, val originalAmount: Double?, val exchangeRate: Double,
        val merchant: String?, val paymentMethod: String, val channelHint: String, val refundTime: Long,
        val fingerprint: String,
    ) {
        fun payment() = ParsedPayment(
            amount, merchant, paymentMethod, fingerprint, "income", channelHint = channelHint,
            notifyOrigin = DedupHelper.ORIGIN_A11Y, currency = currency,
            originalAmount = originalAmount, exchangeRate = exchangeRate
        )
    }

    internal fun wallet(packageName: String) = when (packageName) {
        "com.eg.android.AlipayGphone" -> "支付宝"
        "com.sankuai.meituan", "com.sankuai.meituan.takeoutnew", "com.xunmeng.pinduoduo",
        "com.jingdong.app.mall", "com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme.lite",
        "com.taobao.idlefish" -> NotificationParser.platformName(packageName)
        else -> null
    }

    private const val COMPLETE = "退款到账(?:通知)?|退款成功|已全额退款|已部分退款|已原路退回"
    private val header = Regex("^(?:微信支付|支付宝)?(?:$COMPLETE|退款通知|退款详情)")
    private val completeHeader = Regex("^(?:微信支付|支付宝)?(?:$COMPLETE)(?:$|[：:\\s])")
    private val detailStatus = Regex("^(?:退款状态[：:\\s]*)?(?:$COMPLETE|已退款|已完成|已到账|退款完成|已退回|成功)(?:$|[：:\\s¥])")
    private val shoppingNoise = Regex("申请退款|退款申请|提交退款|协商中|预计退款|出价|砍价|我出|待退款|退款中|审核中|" +
        "拒绝退款|退款失败|退款已取消|退款已撤销|退款处理中|退款未到账|聊天|私信|发送消息|按住说话|输入消息|^发送$|^发消息$")
    private val topMoney = Regex("^(?:¥\\s*\\d[\\d,]*(?:\\.\\d{1,2})?\\s*元?|\\d[\\d,]*(?:\\.\\d{1,2})?\\s*元)$")
    private val end = Regex("^(?:支付成功|付款成功|支付凭证|支付通知|收款到账通知|交易详情|查看详情|微信支付凭证)")
    private val merchants = listOf("退款商户", "商户全称", "商户名称", "收款方", "商家", "商品说明", "商品名称", "退款商品", "商品")
    private val destinations = listOf("退款去向", "退回方式", "退回账户", "入账账户", "退回至")
    private val times = listOf("到账时间", "退款时间", "提交时间")
    private val labels = merchants + destinations + times + listOf("退款金额", "已退款")
    private val splitFields = Regex("[,，;；\\s]+(?=(?:微信支付退款通知|$COMPLETE|退款通知|退款详情|退款状态|" +
        labels.joinToString("|") + ")(?:[：:\\s]|$))")
    private val field = Regex("^(" + labels.joinToString("|") + ")[：:\\s]*(.*)$")
    private val otherLabel = Regex("^(?:退款原因|退款单号|订单编号|订单号|原订单|支付时间|交易时间|支付方式|交易单号|退款状态|退款说明|原支付金额|到账方式|退款至|退款|详情|未识别商户|未知商户|未知|暂无|微信|微信商户|支付宝商户|商家名称|原支付方式|无|其他|未提供|[-—]+)[：:]?$")
    private val invalidMerchant = Regex("^(?:退款|退回|预计|已退|订单号|交易单号|提交时间|支付时间|查看详情)|[¥￥]|验证码|密码")
    private val amountPattern = Regex("^(?:人民币\\s*)?¥?\\s*(\\d[\\d,]*(?:\\.\\d{1,2})?)\\s*元?(?:$|\\s|已|,|。)")
    private val datePattern = Regex("^(?:(\\d{4})[-年])?(\\d{1,2})[-月](\\d{1,2})日?\\s+(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?![\\d:])")

    /** 逐节点丢弃无关内容。只保留锚点后的字段、紧邻的值和退款状态。 */
    internal class CardLines {
        val lines = mutableListOf<String>()
        var unsafeShoppingScreen = false
            private set
        private var active = false
        private var expectingValue = false
        private var topLinesLeft = 0

        fun accept(value: CharSequence) {
            for (part in value.toString().lineSequence()) {
                for (raw in part.split(splitFields)) {
                    if (raw.isBlank()) continue
                    val line = raw.trim()
                    if (shoppingNoise.containsMatchIn(line)) unsafeShoppingScreen = true
                    val anchor = header.containsMatchIn(line) || line.startsWith("退款金额")
                    if (anchor) {
                        active = true
                    } else if (!active) {
                        continue
                    } else if (end.containsMatchIn(line)) {
                        lines.add("查看详情")
                        active = false
                        expectingValue = false
                        continue
                    }
                    val match = field.matchEntire(line)
                    // 在筛掉无关节点之前计数，不能把远处的订单原价当作顶部退款金额。
                    val standalone = topLinesLeft > 0 && topMoney.matches(NotificationParser.normalizeNotificationText(line))
                    topLinesLeft = when {
                        completeHeader.containsMatchIn(line) -> 2
                        anchor || match != null || standalone || line.contains("原价") || line.contains("支付金额") -> 0
                        else -> (topLinesLeft - 1).coerceAtLeast(0)
                    }
                    if (standalone || expectingValue || match != null || anchor || detailStatus.containsMatchIn(line) ||
                        line.contains("退款") || line.contains("退回") || line.contains("预计") ||
                        line.contains("审核中") || RefundReconciler.isFreightInsuranceOrClaim(line)) {
                        lines.add(NotificationParser.normalizeNotificationText(line))
                    }
                    expectingValue = match?.groupValues?.get(2)?.isBlank() == true
                }
            }
        }
    }

    fun parse(
        packageName: String, lines: List<String>, nowMillis: Long,
        fxRateLookup: (String) -> Double = FxRates::defaultRate,
    ): List<Card> {
        val wallet = wallet(packageName) ?: return emptyList()
        val selected = CardLines()
        lines.forEach(selected::accept)
        return parseSelected(wallet, selected, nowMillis, fxRateLookup)
    }

    internal fun parseSelected(
        wallet: String, selected: CardLines, nowMillis: Long, fxRateLookup: (String) -> Double,
    ): List<Card> {
        val shopping = DedupHelper.isShoppingPlatform(wallet)
        if (shopping && selected.unsafeShoppingScreen) return emptyList()
        val cards = mutableListOf<Card>()
        val block = mutableListOf<String>()
        var amountLabel = false
        fun flush() {
            if (block.isNotEmpty()) parseBlock(wallet, block, nowMillis, fxRateLookup)?.let(cards::add)
            block.clear()
            amountLabel = false
        }
        for (line in selected.lines) {
            val isAmount = line.startsWith("退款金额")
            val isHeader = header.containsMatchIn(line)
            val detailCompletion = shopping &&
                block.firstOrNull()?.startsWith("退款详情") == true && completeHeader.containsMatchIn(line)
            if ((isHeader && !detailCompletion) || end.containsMatchIn(line) || (isAmount && amountLabel)) flush()
            if (isHeader || isAmount || block.isNotEmpty()) {
                block.add(line)
                // 电商详情里的「已退款」也可能是独立的状态值，后面才有金额标签。
                if (isAmount || (line.startsWith("已退款") && (!shopping || line != "已退款"))) amountLabel = true
            }
        }
        flush()
        return cards.distinctBy { it.fingerprint }
    }

    private fun parseBlock(wallet: String, lines: List<String>, now: Long, lookup: (String) -> Double): Card? {
        if (DedupHelper.isShoppingPlatform(wallet) &&
            !completeHeader.containsMatchIn(lines.first()) &&
            !(lines.first().startsWith("退款详情") && lines.any { detailStatus.containsMatchIn(it) })) return null
        if (RefundReconciler.route("income", lines.joinToString(" ")) != RefundReconciler.Route.REFUND) return null
        val fields = mutableMapOf<String, String>()
        for ((i, line) in lines.withIndex()) {
            val match = field.matchEntire(line) ?: continue
            val label = match.groupValues[1]
            val value = match.groupValues[2].trim().ifEmpty { lines.getOrNull(i + 1).orEmpty() }
            if (value.isEmpty() || field.matches(value) || otherLabel.matches(value) || header.containsMatchIn(value)) continue
            fields.putIfAbsent(label, value)
        }
        val money = fields["退款金额"] ?: fields["已退款"]?.takeUnless { detailStatus.containsMatchIn(it) }
            ?: lines.withIndex().firstOrNull { (i, line) ->
                topMoney.matches(line) && i > 0 && !field.matches(lines[i - 1])
            }?.value ?: return null
        val fx = NotificationParser.foreignAmount("退款$money", lookup)
        val amount = fx?.amount ?: amountPattern.find(money)?.groupValues?.get(1)
            ?.let(NotificationParser::parseAmountToken) ?: return null
        val merchant = merchants.firstNotNullOfOrNull { label ->
            fields[label]?.takeIf {
                it.length <= 60 && !DedupHelper.isGenericMerchant(it) && it.any(Char::isLetter) &&
                    !invalidMerchant.containsMatchIn(it) &&
                    !amountPattern.containsMatchIn(it) && !datePattern.containsMatchIn(it) &&
                    !it.endsWith("：") && !it.endsWith(":")
            }
        }
        val destination = destinations.firstNotNullOfOrNull(fields::get).orEmpty()
        if (NotificationParser.isCreditProductPayment("退款退回$destination")) return null
        val bank = NotificationParser.bankNameFromTool(destination)
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val stamp = times.firstNotNullOfOrNull(fields::get)
        val time = if (stamp == null) now else {
            val parts = datePattern.find(stamp)?.groupValues ?: return null
            try {
                val year = parts[1].toIntOrNull()
                var date = LocalDateTime.of(year ?: today.year, parts[2].toInt(), parts[3].toInt(),
                    parts[4].toInt(), parts[5].toInt(), parts[6].toIntOrNull() ?: 0)
                if (year == null && date.toLocalDate() > today) date = date.minusYears(1)
                date.atZone(zone).toInstant().toEpochMilli()
            } catch (_: DateTimeException) {
                return null
            }
        }
        if (time !in (now - RefundReconciler.ORIGINAL_MATCH_LOOKBACK_MS)..(now + RefundReconciler.CLOCK_SKEW_MS)) return null
        val timeBucket = if (stamp == null) today.toString() else time.toString()
        val amountCents = CurrencyUtil.toCents(amount)
        val fingerprint = ProcessedNoticeStore.fingerprint("a11y_refund", "$wallet|$amountCents|${merchant.orEmpty()}|$timeBucket")
        return Card(amount, fx?.currency ?: "CNY", fx?.originalAmount, fx?.exchangeRate ?: 1.0,
            merchant, bank ?: wallet, wallet, time, fingerprint)
    }
}
