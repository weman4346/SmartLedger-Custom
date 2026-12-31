package com.smartledger.service

data class ParsedScreenshotReceipt(
    val amount: Double,
    val type: String,
    val merchant: String?,
    val paymentMethod: String,
    val channelHint: String?,
    val rawSnippet: String,
) {
    internal val typeLabel: String
        get() = when (type) {
            "refund" -> "退款"
            "income" -> "收入"
            else -> "支出"
        }

    internal val recordingMerchant: String?
        get() = merchant ?: when {
            type != "income" -> null
            channelHint == "微信" -> "微信收款"
            channelHint == "支付宝" -> "支付宝收款"
            else -> null
        }

    internal fun toPayment(key: String): ParsedPayment {
        return ParsedPayment(
            amount, recordingMerchant, paymentMethod, key,
            // 共用入口用收入方向和退款文案触发原单冲减，不支持第三种交易类型。
            type = if (type == "refund") "income" else type,
            confidence = ParseConfidence.HIGH,
            rawSnippet = rawSnippet, channelHint = channelHint, notifyOrigin = DedupHelper.ORIGIN_SCREENSHOT,
        )
    }
}

data class ScreenshotParseOutcome(
    val receipt: ParsedScreenshotReceipt?,
    val rejectReason: String? = null,
)

/** 只接受单张回执。保留行边界，不在整页数字里猜金额。 */
object ScreenshotPaymentParser {
    private val spaces = Regex("""[\p{Z}\p{Cf}\p{Cc}\s\uFE00-\uFE0F]+""")
    private val splitDigits = Regex("""[0-9０-９] +[0-9０-９]""")
    private val decimalSeparator = Regex("""(?<=\d)[．。·｡﹒、,](?=\d{2}(?![\d.,．。·｡﹒、]))""")

    // 只规范用于匹配的副本。行边界、商户原名和诊断用原文各自保留。
    private fun compact(line: String): String = buildString {
        for (ch in line.replace(spaces, "")) {
            append(when (ch) {
                in '０'..'９' -> '0' + (ch - '０')
                '−', '－' -> '-'
                '＋' -> '+'
                '，' -> ','
                '％' -> '%'
                else -> ch
            })
        }
    }.replace(decimalSeparator, ".")
        .replace("转帐", "转账").replace("到帐", "到账").replace("入帐", "入账")
        .replace("零线", "零钱").replace("零饯", "零钱")
        .replace("己收", "已收").replace("己存", "已存").replace("存人", "存入").replace("转人", "转入")

    private fun receiptLines(lines: List<String>) = lines.flatMap { it.lines() }
        .map { it.trim() }.filterNot { it.isEmpty() || spaces.matches(it) }

    // 只修复整行金额，绝不对商户、日期或正文做 O/0、l/1 替换。
    private const val OCR_PREFIX = "[¥￥YV丫羊元*＊?？|｜lI]"
    private val amountToken = Regex("""$OCR_PREFIX?([0-9lIOo]{1,6})[.．。·｡﹒、,]([0-9lIOo]{2})""")
    private fun normalizeStandaloneAmountToken(line: String): String {
        if (line.length !in 4..10) return line
        val (whole, cents) = amountToken.matchEntire(line)?.destructured ?: return line
        return "$whole.$cents"
            .replace('O', '0').replace('o', '0').replace('l', '1').replace('I', '1')
    }

    private val time = Regex("""(?<!\d)(?:[01]?\d|2[0-3])[:：][0-5]\d(?!\d)""")
    private val chatChrome = Regex("按住说话|发送消息|聊天记录|以下为新消息|撤回了一条消息")
    // 使用完整标题或状态字段，避免把“查看退款到账进度”等入口当成到账通知。
    private const val ICON = """[\p{P}\p{S}a-zA-Z0-9口〇]{0,3}"""
    private const val HEADER = """(?:返回)?(?:当前状态|交易状态|支付状态|退款状态|交易类型)?[:：]?(?:微信支付|微信|支付宝)?"""
    private fun marker(words: String) = Regex(
        """^(?:$HEADER|(?=.{1,24}$)(?:$ICON$HEADER|$HEADER$ICON))""" +
            """(?:$words)(?:$|[¥￥+\-:：，,。.!！?？;；、\s]|Y(?=\d)|CNY|RMB|(?:至|到)?(?:微信)?零钱|(?:至|到)?(?:支付宝)?余额)"""
    )
    private val paid = marker(
        "支付成功|付款成功|交易成功|付款码付款成功|已支付|已付款|支付完成|付款完成|交易完成|" +
            "转账成功|已转账|转账已完成|转账已收取|对方已收款|对方已收钱"
    )
    private val detail = marker("账单详情|交易详情|支付详情|支付凭证|付款凭证|转账详情|付款码支付")
    private val transfer = marker("微信转账")
    private val refunded = marker(
        "退款到账通知|退款(?:已)?(?:成功|到账|入账|退回|完成)|已(?:全额|部分)?退款|已(?:原路)?退回|退货入账"
    )
    private val incoming = marker(
        "已收钱|已收款|你已收[款钱]|已收款成功|(?:钱|资金|款项)?已(?:存入|转入|汇入)(?:微信)?零钱|" +
            "已收款(?:并|已)存入零钱|二维码收款|微信收款|收款成功|收钱成功|收款到账通知|收款已?到账|收款通知|" +
            "收款凭证|转账收款|已?收到转账|转账已?到账|转账已收款|转账收入|已到账|已入账|到账成功"
    )
    private val walletCredit = Regex("已(?:存入|转入|汇入)(?:微信)?零钱|存入零钱|收款成功")
    private val discussion = Regex("刚才|刚刚|要是|如果|假设|是否|请问|例题|课件|[了吗呢][。.!！?？]?$")
    private fun isIncoming(row: String) = !promotion.containsMatchIn(row) &&
        (incoming.containsMatchIn(row) ||
            (row.length <= 24 && walletCredit.containsMatchIn(row) && !discussion.containsMatchIn(row)))

    private val awaitingCollection = Regex("""^(?:待|等待)(.+?)确认收[款钱]$""")
    private val transferRecipient = Regex("""^(?:转[账帐]给|已转给)(.+)$""")
    private val nicknameSymbol = Regex("""\p{So}""")
    private val refundPage = marker("退款详情|退款通知")
    private val credited = marker("已到账|已入账")
    private val refundMenu = Regex(
        "^$ICON(?:(?:申请退款|发起退款|退款规则|退款说明|退款记录|退款服务|退款保障|退款须知|退款到账时间|" +
            "查看退款(?:记录|详情|进度|到账进度)?|查询退款进度|申请售后|退货退款|退货无忧|申请退货退款|退款)[>〉›»→|｜]?)+$"
    )
    private val unfinished = Regex(
        "支付失败|付款失败|交易失败|交易已?关闭|待付款|待支付|等待付款|支付中(?!心)|付款中|转账中|转账失败|" +
            "待收款|待对方收款|等待对方收款|交易已?取消|退款(?:中|处理中|审核|失败|未到账|未入账|已?取消|已?撤销|待处理|申请已提交)|" +
            "(?:取消|撤销)退款|待退款|预计.{0,18}(?:退回|到账)|将原路退回"
    )
    private val promotion = Regex(
        "优惠|活动|推荐|开通|绑定|绑卡|办卡|申请|领取|立减|满减|随机减|折扣|返现|红包|广告|最高|低至|立省|" +
            "分期|营销|权益|抽奖|福利|升级|邀请|券|赠|送|享|" +
            "年化|收益|理财|转入零钱通|存入零钱通|赚利息|立即转入|了解更多|%"
    )
    private val card = Regex("""银行|储蓄卡|信用卡|借记卡|贷记卡|卡号|卡[(（]\d{4}|卡尾号\d{4}|工行|建行|农行|中行|招行|交行|邮储""")
    private val cardTail = Regex("""尾号\d{4}(?!\d)""")
    private val methodLabel = Regex("^(?:支付方式|付款方式|收款方式|退款方式|退款去向|退回方式|退回至|退款至|到账方式)[:：]?")
    private val ignoredAmount = Regex("余额|剩余|尾号|订单|单号|编号|流水|时间|日期|卡号|优惠|折扣|手续费|积分|原价|原支付|原交易|原金额|找零|立减|减免|红包|返现|券")
    private val refundLabel = Regex("^(?:实际)?退款金额[:：]?")
    private val moneyLabel = Regex("^(?:实付金额|实际支付|实付|付款金额|支付金额|交易金额|收款金额|转账金额|金额|支付成功|付款成功|收款成功|已支付|已付款|已收款|退款到账|退款成功)[:：]?")
    private const val NUMBER = """(?:\d{1,7}|\d{1,3}(?:,\d{3}){1,2})(?:\.\d{1,2})?"""
    private val currency = Regex(
        """(?<![+\-])([+-]?)(?:[¥￥]|(?<![A-Z])(?:CNY|RMB|Y(?=\d{1,7}\.\d{2})))([+-]?)($NUMBER)(?![\d.,．。·｡﹒、…:：/%年月日OlI-])""",
        RegexOption.IGNORE_CASE
    )
    private val splitPrefix = Regex("""[+-]?[¥￥Y]|[+-]""")
    private val splitGlyph = Regex(OCR_PREFIX)
    private val signed = Regex("""([+-])(\d{1,7}\.\d{2})""")
    private val bare = Regex("""\d{1,6}\.\d{2}""")
    private val explicitRefund = Regex("""[+-]?($NUMBER)元?""")
    private val merchantLabels = listOf(
        "商户全称", "商户名称", "商家名称", "交易对方", "收款方", "付款方", "商户", "商家",
        "收款人", "付款人", "商品名称", "商品名", "商品说明", "商品"
    )
    private val notMerchant = Regex(
        """支付成功|付款成功|交易成功|当前状态|已付款|已支付|收款成功|退款|账单详情|交易详情|""" +
            """支付方式|付款方式|支付凭证|交易时间|单号|编号|商户号|订单号|^\d+$|[￥¥]|^[-+]\d|^(?:微信|微信支付|支付宝|完成|返回|关闭|详情|查看账单|零钱|零钱通|余额|余额宝)$"""
    )

    // 共用退款入口也要看到完整的状态词，并排除只用于导航的“退款”按钮。
    internal fun captureText(lines: List<String>): String =
        receiptText(receiptLines(lines).map(::compact))

    private fun receiptText(compact: List<String>) = compact.filterNot(refundMenu::matches).joinToString("\n")

    fun parse(lines: List<String>, walletOnly: Boolean = true): ParsedScreenshotReceipt? =
        parseDetailed(lines, walletOnly).receipt

    fun parseDetailed(lines: List<String>, walletOnly: Boolean = true): ScreenshotParseOutcome {
        fun reject(reason: String) = ScreenshotParseOutcome(null, reason)
        if (lines.size > 1401) return reject("截图文字过多")
        val raw = lines.joinToString("\n")
        if (raw.length > 1400) return reject("截图文字过多")
        val rows = receiptLines(lines)
        if (rows.isEmpty()) return reject("未识别到文字")
        val compact = rows.map(::compact)
        val text = receiptText(compact)
        val structured = ("支付方式" in text || "付款方式" in text) &&
            ("交易时间" in text || "付款时间" in text || "支付时间" in text || "当前状态" in text ||
                "账单详情" in text || "交易单号" in text)
        val completedPayment = compact.any(paid::containsMatchIn)
        val completedRefund = compact.any(refunded::containsMatchIn)
        val received = compact.any(::isIncoming)
        val isRefundPage = compact.any(refundPage::containsMatchIn)
        val hasStrongReceipt = completedPayment || completedRefund || received || isRefundPage ||
            compact.any(detail::containsMatchIn) || (structured && ("微信支付" in compact || "支付宝" in compact))
        // 聊天里引用的回执文字不能单独触发记账，仍接受带支付页标题和明确币种的完整回执。
        if (chatChrome.containsMatchIn(text) &&
            !(completedPayment && ("微信支付" in compact || "支付宝" in compact) && compact.any(currency::containsMatchIn))
        ) return reject("聊天页/非回执页")
        if (!hasStrongReceipt) {
            // 状态栏和付款时间常常相差一分钟。聊天时间必须是三个不同的时刻。
            val conversation = "微信" in text && time.findAll(text)
                .map { it.value.replace('：', ':').padStart(5, '0') }.distinct().take(3).count() == 3
            if (conversation) return reject("聊天页/非回执页")
        }
        // 已支付后，“待某某确认收款”描述收款人操作，付款方已扣款。
        val waiting = compact.firstOrNull(awaitingCollection::matches)
        if ((waiting != null && !completedPayment) || compact.any { it != waiting && unfinished.containsMatchIn(it) }) {
            return reject("交易未完成或失败")
        }
        if (!hasStrongReceipt && compact.none(transfer::containsMatchIn)) return reject("未匹配到支付回执")

        val method = paymentTool(compact)
        // 只有方式字段缺失时，才在非广告行查找卡信息。方式字段本身就是卡尾号的上下文。
        val nonPromoText = compact.filterIndexed { index, row ->
            // 收益卡片的“零钱通”标题也可能单独占一行。明确标注的支付方式优先。
            !promotion.containsMatchIn(row) &&
                !(row == "零钱通" && compact.getOrNull(index + 1)?.let(promotion::containsMatchIn) == true)
        }.joinToString("\n")
        val tool = method.ifEmpty { nonPromoText }
        val bank = card.containsMatchIn(tool) || (method.isNotEmpty() && cardTail.containsMatchIn(method))
        if (walletOnly && bank) return reject("已跳过银行卡支付")
        val alipay = "零钱" !in tool && ("支付宝" in nonPromoText || "余额宝" in tool || "花呗" in tool ||
            ("余额" in method && "微信" !in nonPromoText))
        val channel = if (alipay) "支付宝" else "微信"
        val paymentMethod = when {
            bank -> NotificationParser.bankNameFromTool(tool) ?: "银行卡"
            "零钱通" in tool -> "微信零钱通"
            "余额宝" in tool -> "支付宝余额宝"
            "花呗" in tool -> "支付宝花呗"
            alipay -> "支付宝余额"
            else -> "微信零钱"
        }

        val refundIndex = compact.indexOfFirst { refundLabel.containsMatchIn(it) }
        val refund = completedRefund ||
            (isRefundPage && compact.any(credited::containsMatchIn)) ||
            (refundIndex >= 0 && "退款详情" in compact && "申请退款" !in text)
        if (!refund && (isRefundPage || refundIndex >= 0)) return reject("退款状态不明确")
        if (refund && refundIndex < 0 && "部分退款" in text) return reject("未识别部分退款金额")
        val hit = extractAmount(compact, refundIndex, allowBare = hasStrongReceipt)
            ?: return reject("未识别到有效金额")
        if (hit.value <= 0.0 || hit.value > 1_000_000.0 || splitDigits.containsMatchIn(rows[hit.line])) {
            return reject("金额异常或超出范围")
        }
        val type = when {
            refund -> "refund"
            hit.sign == "-" || waiting != null -> "expense"
            hit.sign == "+" || received || "交易类型收入" in text || "收支类型收入" in text -> "income"
            else -> "expense"
        }
        // 自动监听和手动测试使用相同的入账条件。退款在 AutoCapture 中以收入方向冲减原单。
        if (type != "expense") {
            val route = RefundReconciler.route("income", text)
            if (refund && route != RefundReconciler.Route.REFUND) return reject("退款状态不明确")
            if (route == RefundReconciler.Route.SKIP) return reject("退款未完成或已取消")
        }
        val merchant = findMerchant(rows, hit.line)
        return ScreenshotParseOutcome(
            ParsedScreenshotReceipt(hit.value, type, merchant, paymentMethod, channel, raw.take(120))
        )
    }

    private fun paymentTool(rows: List<String>): String {
        for ((index, row) in rows.withIndex()) {
            val label = methodLabel.find(row) ?: continue
            val inline = row.drop(label.value.length)
            if (inline.isNotEmpty()) {
                if (!card.containsMatchIn(inline) && promotion.containsMatchIn(inline.removeSuffix("分期"))) continue
                return inline
            }
            val next = rows.getOrNull(index + 1) ?: continue
            // OCR 可能把标签和值分到相邻两行，也可能漏掉值，直接跟着下一字段或广告。
            if (methodLabel.containsMatchIn(next) || next == "完成" || promotion.containsMatchIn(next.removeSuffix("分期"))) continue
            if (ignoredAmount.containsMatchIn(next) && "余额" !in next && "尾号" !in next && "卡号" !in next) continue
            return next
        }
        return ""
    }

    private data class Amount(val value: Double, val sign: String, val line: Int)

    private fun excludedAmount(value: String, rows: List<String>, index: Int): Boolean =
        ignoredAmount.containsMatchIn(value) || promotion.containsMatchIn(value) ||
            rows.getOrNull(index + 1)?.startsWith('%') == true

    private fun extractAmount(rows: List<String>, refundIndex: Int, allowBare: Boolean): Amount? {
        // 部分退款页也有原消费大字金额。退款金额不完整时绝不回退到原价。
        if (refundIndex >= 0) {
            val field = rows[refundIndex].replaceFirst(refundLabel, "")
            val line = if (field.isEmpty()) refundIndex + 1 else refundIndex
            val value = field.ifEmpty { rows.getOrNull(line) ?: return null }
            if (excludedAmount(value, rows, line)) return null
            return splitAmount(value, rows, line) ?: currencyAmount(value, line)
                ?: explicitRefund.matchEntire(value)?.let { Amount(number(it.groupValues[1]), "", line) }
        }
        var signedHit: Amount? = null
        var bareHit: Amount? = null
        for ((index, row) in rows.withIndex()) {
            if (excludedAmount(row, rows, index)) continue
            val previous = rows.getOrNull(index - 1).orEmpty()
            if (splitPrefix.matches(previous) || previous.trimEnd(':', '：') in excludedFields) continue
            if (splitGlyph.matches(previous) && rows.getOrNull(index - 2).orEmpty().trimEnd(':', '：') in excludedFields) continue
            val value = row.replaceFirst(moneyLabel, "")
            splitAmount(value, rows, index)?.let { return it }
            currencyAmount(value, index)?.let { return it }
            if (signedHit == null) signedHit = signedAmount(row, index)
            if (allowBare && bareHit == null) {
                val token = normalizeStandaloneAmountToken(value)
                if (bare.matches(token)) bareHit = Amount(number(token), "", index)
            }
        }
        return signedHit ?: bareHit
    }

    private val excludedFields = setOf(
        "余额", "账户余额", "剩余", "剩余余额", "零钱余额", "尾号", "卡号", "订单", "订单号", "交易单号", "商户单号",
        "编号", "流水号", "时间", "日期", "支付时间", "交易时间", "优惠", "优惠金额", "折扣", "手续费", "积分", "原价",
        "原支付金额", "原交易金额", "原金额", "立减", "红包", "返现", "减免", "商户号", "付款时间", "找零"
    )

    private fun splitAmount(prefix: String, rows: List<String>, index: Int): Amount? {
        if (!splitPrefix.matches(prefix)) return null
        val next = rows.getOrNull(index + 1) ?: return null
        if (excludedAmount(next, rows, index + 1)) return null
        val joined = prefix + normalizeStandaloneAmountToken(next)
        return currencyAmount(joined, index + 1) ?: signedAmount(joined, index + 1)
    }

    private fun signedAmount(value: String, index: Int): Amount? =
        signed.matchEntire(value)?.let { Amount(number(it.groupValues[2]), it.groupValues[1], index) }

    private fun currencyAmount(value: String, index: Int): Amount? {
        val match = currency.find(value) ?: return null
        val (before, after, digits) = match.destructured
        if (before.isNotEmpty() && after.isNotEmpty()) return null
        return Amount(number(digits), before + after, index)
    }

    private fun number(digits: String) = digits.replace(",", "").toDouble()

    private fun findMerchant(rows: List<String>, amountIndex: Int): String? {
        fun clean(value: String?, nickname: Boolean = false): String? = value?.trim()?.takeIf {
            val row = compact(it)
            val hasName = it.any(Char::isLetter) || (nickname && nicknameSymbol.containsMatchIn(it))
            it.length in 1..32 && hasName && row !in merchantLabels &&
                !notMerchant.containsMatchIn(row) && !time.containsMatchIn(row) &&
                !paid.containsMatchIn(row) && !detail.containsMatchIn(row) && !transfer.containsMatchIn(row) &&
                !isIncoming(row) && !methodLabel.containsMatchIn(row) && !splitPrefix.matches(row)
        }
        for (label in merchantLabels) {
            val index = rows.indexOfFirst {
                it.startsWith(label) && !methodLabel.containsMatchIn(it) &&
                    !it.startsWith("商户号") && !it.startsWith("商户单号")
            }
            if (index < 0) continue
            val value = rows[index].removePrefix(label).trimStart(' ', ':', '：')
            clean(if (value.isEmpty()) rows.getOrNull(index + 1) else value)?.let { return it }
        }
        val previous = rows.getOrNull(amountIndex - 1) ?: return null
        val prefix = compact(previous)
        val candidate = if (splitPrefix.matches(prefix) || splitGlyph.matches(prefix)) {
            rows.getOrNull(amountIndex - 2) ?: return null
        } else previous
        fun recipient(line: String) = awaitingCollection.matchEntire(line) ?: transferRecipient.matchEntire(line)
        val name = (recipient(candidate) ?: recipient(compact(candidate)))?.groupValues?.get(1)
        return clean(name ?: candidate, nickname = name != null)
    }
}
