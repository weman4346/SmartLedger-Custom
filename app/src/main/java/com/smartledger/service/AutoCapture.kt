package com.smartledger.service

import android.content.Context
import com.smartledger.data.db.AppDatabase
import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.data.db.entity.Transaction
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.FxRates
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val smsTimeOrBalance = Regex("""\d{1,2}月\d{1,2}日|\d{1,2}:\d{2}|余额""")

/** 同一条短信可能经广播、系统通知和收件箱到达，发件人显示名和到达时间会不同。 */
internal fun smsFingerprint(
    body: String, parsed: ParsedSmsResult, time: Long, simulation: String? = null,
): String {
    val normalizedBody = NotificationParser.normalizeNotificationText(body).replace(Regex("\\s+"), "")
    val namespace = when {
        simulation != null -> "$simulation:sms:${parsed.paymentMethod}:$time"
        smsTimeOrBalance.containsMatchIn(normalizedBody) -> "sms_body"
        else -> "sms_body:${time / 120_000L}"
    }
    return ProcessedNoticeStore.fingerprint(namespace, normalizedBody)
}

/** 通知、短信和退款卡片共用同一个去重、退款、入账和展示入口。 */
internal object AutoCapture {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val classifications = ConcurrentHashMap<Long, Job>()

    fun cancelClassification(id: Long) {
        classifications.remove(id)?.cancel()
    }

    data class Outcome(
        val txId: Long? = null, val refund: RefundRecord? = null,
        val status: String = "已忽略", val detail: String = "",
    )

    private fun duplicate(txId: Long? = null) = Outcome(txId, status = "已去重合并", detail = "已处理过相同流水")

    // 本地解析可使用商户号去重；即便解析器仅留下字母 ID，也不能把它当作店名发送。
    private val idField = Regex("商户号|账号|帐号|微信号|用户号|用户ID|收款方ID|账户名", RegexOption.IGNORE_CASE)

    internal fun classificationMerchant(merchant: String?, text: String): String? =
        merchant?.takeUnless { idField.containsMatchIn(text) || it.trim() == text.trim() }

    suspend fun sms(context: Context, message: SmsPart, simulation: String? = null): Outcome {
        val (sender, body, time) = message
        val sms = parseSmsEvent(sender, body, time) { FxRates.getRate(context, it) }
            ?: return Outcome(status = "解析失败", detail = "未识别有效动账金额或命中过滤规则")
        val key = smsFingerprint(body, sms, time, simulation)
        val payment = ParsedPayment(
            sms.amount, sms.merchant, sms.paymentMethod, key, sms.type,
            rawSnippet = body.take(120), channelHint = sms.channelHint,
            notifyOrigin = DedupHelper.ORIGIN_BANK_SMS, currency = sms.currency,
            originalAmount = sms.originalAmount, exchangeRate = sms.exchangeRate,
        )
        return record(context, payment, body, time, listOf(key), simulation = simulation)
    }

    suspend fun record(
        context: Context, parsed: ParsedPayment, text: String, time: Long, fingerprints: List<String>,
        holdForReview: Boolean = false, simulation: String? = null,
        deferForConfirmation: suspend () -> Boolean = { false },
    ): Outcome {
        if (fingerprints.any { ProcessedNoticeStore.isProcessed(context, it) }) return duplicate()
        val db = AppDatabase.getInstance(context)
        val dao = db.transactionDao()
        val keys = fingerprints + listOfNotNull(simulation)
        val sms = parsed.notifyOrigin == DedupHelper.ORIGIN_BANK_SMS
        val route = RefundReconciler.route(parsed.type, text)
        fun mark() = fingerprints.forEach { ProcessedNoticeStore.mark(context, it) }
        fun storedKeys(tokens: List<String>) = DedupHelper.appendNoticeKeys(
            null, DedupHelper.withChannelHint(tokens, parsed.channelHint, parsed.notifyOrigin)
        )
        if (parsed.notifyOrigin == DedupHelper.ORIGIN_A11Y && route != RefundReconciler.Route.REFUND) return Outcome()
        if (route == RefundReconciler.Route.SKIP) return Outcome(detail = "非完成退款")
        if (route != RefundReconciler.Route.ORDINARY) {
            var merged = false
            val refund = RefundReconciler.reconcileIncomingRefund(
                db, RefundRecord(
                    amount = parsed.amount, currency = parsed.currency, originalAmount = parsed.originalAmount,
                    merchant = parsed.merchant?.takeUnless { it == "退款" },
                    paymentMethod = parsed.paymentMethod, channelHint = parsed.channelHint,
                    refundTime = time, noticeKeys = storedKeys(keys),
                ), text, holdForReview = holdForReview || parsed.amountUnclear,
                onDuplicate = { merged = true }
            )
            mark()
            if (route == RefundReconciler.Route.CLAIM) return Outcome(status = "已入账", detail = "赔付收入")
            if (refund == null) return Outcome()
            if (merged) return Outcome(refund = refund, status = "已去重合并", detail = "已合并到退款单 #${refund.id}")
            val original = refund.originalTransactionId?.let { dao.getById(it) }
            FloatingWindowService.showRefundResult(context.applicationContext, refund, original)
            return if (original != null) Outcome(refund = refund, status = "已冲减退款", detail = "原单 #${original.id}")
            else Outcome(refund = refund, status = "已入账", detail = "退款待关联原单")
        }

        val cents = CurrencyUtil.toCents(parsed.amount)
        return DedupHelper.exclusive {
            if (fingerprints.any { ProcessedNoticeStore.isProcessed(context, it) }) return@exclusive duplicate()
            if (fingerprints.any { dao.findByNoticeKey(it) != null }) {
                mark()
                return@exclusive duplicate()
            }
            if (!sms && simulation == null) {
                if (DedupHelper.skipCoveredCombinedSummary(dao, text, parsed.type, cents, time)) {
                    mark()
                    return@exclusive duplicate()
                }
                DedupHelper.removeSummariesNowCovered(
                    dao, text, parsed.type, parsed.paymentMethod, parsed.channelHint, cents, time
                )
            }
            val duplicate = DedupHelper.findDuplicate(
                dao, cents, parsed.type, parsed.merchant, parsed.paymentMethod, time,
                parsed.channelHint, parsed.notifyOrigin, parsed.currency, simulation
            )
            val categories = db.categoryDao().getAllOnce()
            if (duplicate != null) {
                DedupHelper.absorbDuplicate(
                    dao, duplicate, parsed.paymentMethod, parsed.merchant, time, keys, categories,
                    parsed.channelHint, parsed.notifyOrigin, parsed.currency, parsed.originalAmount
                )
                mark()
                return@exclusive Outcome(txId = duplicate.id, status = "已去重合并", detail = "原单 #${duplicate.id}")
            }
            if (deferForConfirmation()) {
                mark()
                return@exclusive Outcome(detail = "等待用户确认")
            }
            val categoryId = runCatching {
                SmartCategorizer.categorize(
                    parsed.merchant, parsed.paymentMethod, null, categories, parsed.type,
                    parsed.channelHint, parsed.rawSnippet
                )
            }.getOrNull()
            val tokens = if (!sms && DedupHelper.isCombinedSummaryText(text)) keys + DedupHelper.AGG_TOKEN else keys
            val tx = Transaction(
                amount = parsed.amount, type = parsed.type, categoryId = categoryId,
                merchant = parsed.merchant, paymentMethod = parsed.paymentMethod,
                source = if (sms) "sms" else "auto", notificationKey = storedKeys(tokens),
                currency = parsed.currency, originalAmount = parsed.originalAmount,
                exchangeRate = parsed.exchangeRate, transactionTime = time,
                note = if (simulation != null) "真机模拟测试" else null,
            )
            val id = dao.insert(tx)
            mark()
            val app = context.applicationContext
            FloatingWindowService.show(app, tx.copy(id = id))
            // 截图识别只使用本机分类，即使用户另行启用了联网 AI。
            if (parsed.notifyOrigin != DedupHelper.ORIGIN_SCREENSHOT &&
                categories.any { it.id == categoryId && it.name == "其他" }
            ) {
                val merchant = classificationMerchant(tx.merchant, text)
                val job = background.launch {
                    AiCategoryClassifier.classifyIfEnabled(
                        app, id, merchant, tx.paymentMethod, tx.originalAmount ?: tx.amount,
                        tx.currency, tx.type
                    )
                }
                classifications[id] = job
                job.invokeOnCompletion { classifications.remove(id, job) }
            }
            Outcome(txId = id, status = "已入账", detail = "账单 #$id")
        }
    }
}
