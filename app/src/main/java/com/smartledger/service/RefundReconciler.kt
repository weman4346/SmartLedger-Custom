package com.smartledger.service

import androidx.room.withTransaction
import com.smartledger.data.db.AppDatabase
import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.data.db.entity.Transaction
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.FxRates
import kotlin.math.abs

object RefundReconciler {
    const val REFUND_DEDUP_WINDOW_MS = 72L * 60 * 60 * 1000
    const val ORIGINAL_MATCH_LOOKBACK_MS = 30L * 24 * 60 * 60 * 1000
    const val ORIGINAL_MATCH_LOOKAHEAD_MS = 60L * 60 * 1000
    private const val PUSH_WINDOW_MS = 15_000L
    private const val RECENT_REFUND_MS = 120_000L
    internal const val CLOCK_SKEW_MS = 60_000L
    private const val ORIGIN_TIME = "refund_time:"

    internal val claimKeywords = listOf("运费险", "退货运费险", "保费赔付", "保险赔付", "理赔")
    private val refundWords = Regex("退款|退货|退回|冲正|撤销")
    private val cancelled = Regex("退款(?:已)?(?:取消|失败|撤销)|(?:撤销|取消)退款|(?:冲正|撤销)失败")
    private val incomplete = Regex("退货无忧|退款保障|不退换|申请退款|退款申请|退款中|退款处理中|审核中|待退款|退款失败|退款已取消|退款待处理|退款审核|退款未到账|退款未入账|预计.{0,18}(?:工作日|退回|到账)|将原路退回|将退回|冲正中|撤销中")
    private val completed = Regex("退款(?:已)?(?:成功|到账|入账)|已(?:全额|部分)?退款|已退回|退货入账|(?:消费|交易)(?:冲正|撤销)(?!中|失败)|退款.{0,20}已(?:到账|入账)|已原路退回")
    private val ordinaryIncome = Regex("红包|工资|薪资|信用卡还款")

    fun isFreightInsuranceOrClaim(text: String): Boolean = claimKeywords.any(text::contains)

    fun isRefundText(text: String): Boolean =
        !cancelled.containsMatchIn(text) && !isFreightInsuranceOrClaim(text) && refundWords.containsMatchIn(text) &&
            (!incomplete.containsMatchIn(text) || completed.containsMatchIn(text))

    enum class Route { ORDINARY, CLAIM, REFUND, SKIP }

    fun route(type: String, text: String): Route = when {
        cancelled.containsMatchIn(text) -> Route.SKIP
        type != "income" -> Route.ORDINARY
        isFreightInsuranceOrClaim(text) -> Route.CLAIM
        ordinaryIncome.containsMatchIn(text) -> Route.ORDINARY
        isRefundText(text) -> Route.REFUND
        incomplete.containsMatchIn(text) -> Route.SKIP
        else -> Route.ORDINARY
    }

    private fun wallet(hint: String?, method: String?): String? {
        val channel = hint ?: method
        if (DedupHelper.isShoppingPlatform(channel)) return channel
        return DedupHelper.inferChannelHint(channel) ?: channel?.takeIf(DedupHelper::isWalletMethod)
    }

    private fun RefundRecord.keys() = noticeKeys.orEmpty().split(',').filter { it.isNotBlank() }

    // 合并后仍要分别记住各个来源，否则一条银行短信会使下一笔同额微信退款被吞掉。
    private fun RefundRecord.origins(): Set<String> {
        val tokens = keys()
        val origins = setOf(DedupHelper.ORIGIN_WALLET, DedupHelper.ORIGIN_A11Y,
            DedupHelper.ORIGIN_BANK, DedupHelper.ORIGIN_BANK_SMS, DedupHelper.ORIGIN_PLATFORM)
            .filter { DedupHelper.originToken(it) in tokens }.toSet()
        if (origins.isNotEmpty()) return origins
        return when {
            DedupHelper.isBankMethod(paymentMethod) -> setOf(DedupHelper.ORIGIN_BANK)
            DedupHelper.isShoppingPlatform(channelHint ?: paymentMethod) -> setOf(DedupHelper.ORIGIN_PLATFORM)
            wallet(channelHint, paymentMethod) != null -> setOf(DedupHelper.ORIGIN_WALLET)
            else -> emptySet()
        }
    }

    // 保持原退款时间不变。延迟到达的银行侧有自己的 15 秒重复推送窗口。
    private fun RefundRecord.originTime(origin: String): Long {
        val prefix = "$ORIGIN_TIME$origin:"
        return keys().firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.toLongOrNull()
            ?: refundTime
    }

    fun findDuplicateRefund(recent: List<RefundRecord>, incoming: RefundRecord): RefundRecord? {
        val channel = wallet(incoming.channelHint, incoming.paymentMethod)
        val origins = incoming.origins()
        val fingerprints = incoming.keys().filterNot {
            DedupHelper.isStickyToken(it) || it.startsWith(ORIGIN_TIME)
        }.toSet()
        var nearest: RefundRecord? = null
        var shortest = Long.MAX_VALUE
        val simulation = DedupHelper.simulationKey(incoming.noticeKeys)
        for (old in recent) {
            // 用户点选的不同原单即使同价也不能互相吞并。
            if (incoming.originalTransactionId != null && old.originalTransactionId != null &&
                old.originalTransactionId != incoming.originalTransactionId) continue
            if (DedupHelper.simulationKey(old.noticeKeys) != simulation) continue
            val diff = abs(old.refundTime - incoming.refundTime)
            if (diff > REFUND_DEDUP_WINDOW_MS) continue
            if (!FxRates.compatibleCurrencies(old.currency, incoming.currency)) continue
            if (CurrencyUtil.toCents(old.amount) != CurrencyUtil.toCents(incoming.amount) &&
                !FxRates.matchesSettlement(old.amount, old.currency, incoming.amount, incoming.currency)
            ) continue
            val previous = wallet(old.channelHint, old.paymentMethod)
            if (DedupHelper.isPaymentWallet(channel) && DedupHelper.isPaymentWallet(previous) &&
                previous != channel) continue
            if (old.keys().any { it in fingerprints }) return old
            val prior = old.origins()
            val sharedOrigin = origins.firstOrNull { it in prior }
            val distance = if (sharedOrigin != null) {
                abs(old.originTime(sharedOrigin) - incoming.refundTime)
            } else diff
            val crossOrigin = origins.isNotEmpty() && prior.isNotEmpty() && sharedOrigin == null
            if (!crossOrigin && distance > PUSH_WINDOW_MS) continue
            if (distance < shortest) {
                nearest = old
                shortest = distance
            }
        }
        return nearest
    }

    fun mergeRefund(
        existing: RefundRecord, incoming: RefundRecord, transactions: List<Transaction> = emptyList(),
    ): RefundRecord {
        val prior = existing.origins()
        val origins = incoming.origins()
        val times = (origins - prior).map { "$ORIGIN_TIME$it:${incoming.refundTime}" }
        val keys = incoming.keys() + (prior + origins).mapNotNull(DedupHelper::originToken) + times
        // 银行先报部分退款时可能没有原单线索。电商补齐后复用同一套评分和歧义保护。
        val originalId = when {
            existing.status != "pending" -> existing.originalTransactionId
            incoming.originalTransactionId != null -> incoming.originalTransactionId
            transactions.isNotEmpty() && canRetryPlatformMatch(existing, incoming) ->
                rankOriginalCandidates(transactions, incoming.copy(amount = existing.amount,
                    currency = existing.currency)).originalId
            else -> null
        }
        return existing.copy(
            originalTransactionId = originalId,
            status = if (existing.status == "pending" && originalId != null) "linked" else existing.status,
            merchant = DedupHelper.chooseMerchant(existing.merchant, incoming.merchant),
            paymentMethod = DedupHelper.chooseMethod(existing.paymentMethod, incoming.paymentMethod),
            channelHint = listOf(existing, incoming).firstNotNullOfOrNull {
                wallet(it.channelHint, it.paymentMethod)?.takeIf(DedupHelper::isPaymentWallet)
            } ?: existing.channelHint ?: incoming.channelHint,
            noticeKeys = DedupHelper.appendNoticeKeys(existing.noticeKeys, keys),
            currency = if (existing.currency == "CNY") incoming.currency else existing.currency,
            originalAmount = existing.originalAmount ?: incoming.originalAmount,
        )
    }

    private fun canRetryPlatformMatch(existing: RefundRecord, incoming: RefundRecord) =
        existing.status == "pending" && DedupHelper.isShoppingPlatform(incoming.channelHint) &&
            DedupHelper.REFUND_REVIEW_TOKEN !in existing.keys() &&
            DedupHelper.REFUND_REVIEW_TOKEN !in incoming.keys()

    enum class Decision { AUTO_LINK, AMBIGUOUS_PENDING, UNMATCHED_PENDING }
    data class Candidate(val transaction: Transaction, val score: Int)
    data class Match(val decision: Decision, val candidates: List<Candidate>) {
        val originalId: Long?
            get() = if (decision == Decision.AUTO_LINK) candidates.first().transaction.id else null
    }

    private fun normalizeMerchant(name: String?): String? =
        name?.takeUnless { it == "退款" || DedupHelper.isGenericMerchant(it) }
            ?.lowercase()?.filter(Char::isLetterOrDigit)?.ifEmpty { null }

    private fun channelCompatible(tx: Transaction, refund: RefundRecord): Boolean {
        val a = wallet(DedupHelper.channelHintFromStoredKey(tx.notificationKey), tx.paymentMethod)
        val b = wallet(refund.channelHint, refund.paymentMethod)
        if (DedupHelper.isShoppingPlatform(b) &&
            (DedupHelper.isPaymentWallet(a) || DedupHelper.isBankMethod(tx.paymentMethod))) return true
        if (a != null && b != null) return a == b
        return tx.paymentMethod != "银行卡" && DedupHelper.isBankMethod(tx.paymentMethod) &&
            tx.paymentMethod == refund.paymentMethod
    }

    private fun fits(tx: Transaction, refund: RefundRecord): Boolean {
        val remaining = CurrencyUtil.toCents(tx.netAmount)
        val requested = CurrencyUtil.toCents(refund.amount)
        return tx.type == "expense" && remaining > 0 && requested > 0 &&
            FxRates.compatibleCurrencies(tx.currency, refund.currency) &&
            DedupHelper.simulationKey(tx.notificationKey) == DedupHelper.simulationKey(refund.noticeKeys) &&
            (remaining >= requested ||
                FxRates.matchesSettlement(remaining.toDouble(), tx.currency, requested.toDouble(), refund.currency))
    }

    fun rankOriginalCandidates(transactions: List<Transaction>, refund: RefundRecord): Match {
        val start = refund.refundTime - ORIGINAL_MATCH_LOOKBACK_MS
        val end = refund.refundTime + ORIGINAL_MATCH_LOOKAHEAD_MS
        val merchant = normalizeMerchant(refund.merchant)
        val platform = wallet(refund.channelHint, refund.paymentMethod)?.takeIf(DedupHelper::isShoppingPlatform)
        val ranked = transactions.filter { it.transactionTime in start..end && fits(it, refund) }
            .map { tx ->
                val remaining = CurrencyUtil.toCents(tx.netAmount)
                val requested = CurrencyUtil.toCents(refund.amount)
                var score = when {
                    remaining == requested -> 50
                    requested < remaining -> 10
                    else -> 0
                }
                val platformMatch = platform != null &&
                    (tx.merchant.orEmpty().contains(platform) || tx.note.orEmpty().contains(platform))
                if (platformMatch || DedupHelper.merchantMatch(merchant, normalizeMerchant(tx.merchant))) score += 60
                if (channelCompatible(tx, refund)) score += 40
                Candidate(tx, score)
            }.sortedWith(compareByDescending<Candidate> { it.score }.thenByDescending { it.transaction.transactionTime })
        val decision = when {
            ranked.isEmpty() || ranked.first().score < 40 -> Decision.UNMATCHED_PENDING
            ranked.size == 1 || ranked[0].score != ranked[1].score -> Decision.AUTO_LINK
            else -> {
                val newest = ranked[0].transaction
                val second = ranked[1].transaction
                val exact = listOf(newest, second).all {
                    CurrencyUtil.toCents(it.netAmount) == CurrencyUtil.toCents(refund.amount)
                }
                if (exact && refund.refundTime - newest.transactionTime in 0L..7_200_000L &&
                    newest.transactionTime - second.transactionTime >= 86_400_000L
                ) Decision.AUTO_LINK else Decision.AMBIGUOUS_PENDING
            }
        }
        return Match(decision, ranked)
    }

    fun assignOriginal(
        transactions: List<Transaction>,
        incoming: RefundRecord,
        holdForReview: Boolean = false,
    ): RefundRecord {
        val originalId = if (holdForReview) null else rankOriginalCandidates(transactions, incoming).originalId
        return incoming.copy(
            id = 0, originalTransactionId = originalId,
            status = if (originalId == null) "pending" else "linked",
            noticeKeys = if (holdForReview) DedupHelper.appendNoticeKeys(incoming.noticeKeys,
                listOf(DedupHelper.REFUND_REVIEW_TOKEN)) else incoming.noticeKeys,
        )
    }

    fun withRefunds(original: Transaction, records: List<RefundRecord>): Transaction {
        val total = records.sumOf {
            if (it.status == "linked" && it.originalTransactionId == original.id) CurrencyUtil.toCents(it.amount) else 0L
        }
        val limit = CurrencyUtil.toCents(original.amount).coerceAtLeast(0L)
        val refunded = total.coerceIn(0L, limit)
        val status = when {
            refunded == 0L -> "none"
            refunded == limit -> "full"
            else -> "partial"
        }
        return original.copy(refundedAmount = refunded / 100.0, refundStatus = status)
    }

    private suspend fun <T> atomic(db: AppDatabase, block: suspend () -> T): T =
        DedupHelper.exclusive { db.withTransaction(block) }

    /** 调用方已在同一个 Room 事务中，不能再次获取去重锁。 */
    internal suspend fun recomputeOriginalRefund(db: AppDatabase, originalId: Long) {
        val original = db.transactionDao().getById(originalId) ?: return
        val updated = withRefunds(original, db.refundDao().getByOriginalIdOnce(originalId))
        if (updated != original) db.transactionDao().update(updated)
    }

    enum class AmountlessAction { SUPPRESS_RECENT_REFUND, AUTO_OFFSET_SINGLE, SHOW_PICKER }

    fun decideAmountlessRefund(
        now: Long, recentRefunds: List<RefundRecord>, candidateExpenses: List<Transaction>,
        autoOffsetEnabled: Boolean, windowStart: Long,
    ): Pair<AmountlessAction, Transaction?> {
        val end = now + CLOCK_SKEW_MS
        if (recentRefunds.any {
                it.refundTime in (now - RECENT_REFUND_MS)..end &&
                    it.status != "ignored" && it.status != "income_converted" &&
                    DedupHelper.simulationKey(it.noticeKeys) == null
            }) return AmountlessAction.SUPPRESS_RECENT_REFUND to null
        if (autoOffsetEnabled) {
            val single = candidateExpenses.singleOrNull {
                it.type == "expense" && CurrencyUtil.toCents(it.netAmount) > 1 &&
                    it.transactionTime in windowStart..end && DedupHelper.simulationKey(it.notificationKey) == null
            }
            if (single != null) return AmountlessAction.AUTO_OFFSET_SINGLE to single
        }
        return AmountlessAction.SHOW_PICKER to null
    }

    internal data class AmountlessResult(
        val action: AmountlessAction, val refund: RefundRecord? = null, val original: Transaction? = null,
    )

    // 与正常退款共用去重锁和 Room 事务，唯一性判断与写入之间不能插入另一笔消费或退款。
    internal suspend fun processAmountlessRefund(
        db: AppDatabase, walletName: String, now: Long, autoOffsetEnabled: Boolean, windowStart: Long,
    ): AmountlessResult = atomic(db) {
        val end = now + CLOCK_SKEW_MS
        val recent = db.refundDao().getRecentRefunds(now - RECENT_REFUND_MS, end)
        val rows = if (autoOffsetEnabled) db.transactionDao().getByTimeRangeOnce(windowStart, end) else emptyList()
        val (action, tx) = decideAmountlessRefund(now, recent, rows, autoOffsetEnabled, windowStart)
        if (tx == null) return@atomic AmountlessResult(action)
        val refund = recordQuickFullRefund(db, tx.id, walletName, now)
            ?: return@atomic AmountlessResult(AmountlessAction.SHOW_PICKER)
        AmountlessResult(action, refund, db.transactionDao().getById(tx.id))
    }

    internal fun quickCandidates(rows: List<Transaction>, walletName: String, now: Long): List<Transaction> =
        rows.filter {
            it.type == "expense" && CurrencyUtil.toCents(it.netAmount) > 1 &&
                it.transactionTime in (now - ORIGINAL_MATCH_LOOKBACK_MS)..now &&
                DedupHelper.simulationKey(it.notificationKey) == null
        }.sortedWith(compareBy<Transaction> {
            val channel = wallet(DedupHelper.channelHintFromStoredKey(it.notificationKey), it.paymentMethod)
            when {
                channel == walletName -> 0
                channel == null && DedupHelper.isBankMethod(it.paymentMethod) -> 1
                else -> 2
            }
        }.thenByDescending { it.transactionTime }).take(3)

    internal fun quickRefund(tx: Transaction, walletName: String, now: Long): RefundRecord? {
        val remaining = (tx.amount - tx.refundedAmount).coerceAtLeast(0.0)
        if (tx.type != "expense" || CurrencyUtil.toCents(remaining) <= 1 ||
            DedupHelper.simulationKey(tx.notificationKey) != null) return null
        val key = "quick_refund:${tx.id}:${now / 60_000}"
        return RefundRecord(
            originalTransactionId = tx.id, amount = CurrencyUtil.toCents(remaining) / 100.0,
            currency = tx.currency, originalAmount = tx.originalAmount, merchant = tx.merchant,
            paymentMethod = tx.paymentMethod ?: walletName, channelHint = walletName,
            refundTime = now, status = "linked",
            noticeKeys = DedupHelper.appendNoticeKeys(null,
                DedupHelper.withChannelHint(listOf(key), walletName, DedupHelper.ORIGIN_WALLET))
        )
    }

    suspend fun recordQuickFullRefund(db: AppDatabase, txId: Long, walletName: String): RefundRecord? =
        atomic(db) { recordQuickFullRefund(db, txId, walletName, System.currentTimeMillis()) }

    private suspend fun recordQuickFullRefund(
        db: AppDatabase, txId: Long, walletName: String, now: Long,
    ): RefundRecord? {
        val tx = db.transactionDao().getById(txId) ?: return null
        val incoming = quickRefund(tx, walletName, now) ?: return null
        val dao = db.refundDao()
        val recent = dao.getRecentRefunds(now - REFUND_DEDUP_WINDOW_MS, now + REFUND_DEDUP_WINDOW_MS)
        val duplicate = findDuplicateRefund(recent, incoming)
        val saved = if (duplicate != null) {
            mergeRefund(duplicate, incoming).also { dao.update(it) }
        } else incoming.copy(id = dao.insert(incoming))
        recomputeOriginalRefund(db, tx.id)
        return saved.takeIf { it.status == "linked" }
    }

    suspend fun reconcileIncomingRefund(
        db: AppDatabase,
        incoming: RefundRecord,
        rawText: String,
        holdForReview: Boolean = false,
        onDuplicate: () -> Unit = {},
    ): RefundRecord? = atomic(db) {
        require(incoming.amount.isFinite() && incoming.amount > 0)
        when (route("income", rawText)) {
            Route.CLAIM -> {
                recordClaim(db, incoming)
                return@atomic null
            }
            Route.REFUND -> Unit
            else -> return@atomic null
        }
        val dao = db.refundDao()
        val time = incoming.refundTime
        val recent = dao.getRecentRefunds(time - REFUND_DEDUP_WINDOW_MS, time + REFUND_DEDUP_WINDOW_MS)
        val duplicate = findDuplicateRefund(recent, incoming)
        suspend fun candidates() = db.transactionDao().getByTimeRangeOnce(
            time - ORIGINAL_MATCH_LOOKBACK_MS, time + ORIGINAL_MATCH_LOOKAHEAD_MS
        )
        if (duplicate != null) {
            val retry = !holdForReview && canRetryPlatformMatch(duplicate, incoming)
            val merged = mergeRefund(duplicate, incoming, if (retry) candidates() else emptyList())
            if (merged != duplicate) dao.update(merged)
            if (duplicate.originalTransactionId == null && merged.originalTransactionId != null) {
                recomputeOriginalRefund(db, merged.originalTransactionId)
            }
            onDuplicate()
            return@atomic merged
        }
        val transactions = candidates()
        val record = assignOriginal(transactions, incoming, holdForReview)
        // 撤销发生在模拟订单和模拟退款之间时，不遗留无主测试退款。
        val simulation = DedupHelper.simulationKey(incoming.noticeKeys)
        if (simulation != null && transactions.none { DedupHelper.simulationKey(it.notificationKey) == simulation }) {
            return@atomic null
        }
        val id = dao.insert(record)
        record.originalTransactionId?.let { recomputeOriginalRefund(db, it) }
        record.copy(id = id)
    }

    private fun RefundRecord.asIncome(categoryId: Long?, source: String) = Transaction(
        amount = amount, type = "income", categoryId = categoryId, merchant = merchant,
        paymentMethod = paymentMethod, note = note, source = source, transactionTime = refundTime,
        notificationKey = noticeKeys, currency = currency, originalAmount = originalAmount,
        exchangeRate = originalAmount?.takeIf { it > 0 }?.let { amount / it } ?: 1.0,
    )

    private suspend fun recordClaim(db: AppDatabase, claim: RefundRecord) {
        val dao = db.transactionDao()
        val categories = db.categoryDao().getAllOnce()
        val category = categories.firstOrNull { it.type == "income" && it.name == "赔付/运费险" }
        val origin = DedupHelper.originFromStoredKey(claim.noticeKeys)
        val duplicate = DedupHelper.findDuplicate(
            dao, CurrencyUtil.toCents(claim.amount), "income", claim.merchant, claim.paymentMethod,
            claim.refundTime, claim.channelHint, origin, claim.currency
        )
        if (duplicate != null) {
            DedupHelper.absorbDuplicate(
                dao, duplicate, claim.paymentMethod, claim.merchant, claim.refundTime, claim.keys(),
                categories, claim.channelHint, origin, claim.currency, claim.originalAmount, category?.id
            )
        } else {
            val source = if (origin == DedupHelper.ORIGIN_BANK_SMS) "sms" else "auto"
            dao.insert(claim.asIncome(category?.id, source))
        }
    }

    suspend fun linkPendingRefund(db: AppDatabase, refundId: Long, originalTxId: Long): Boolean = atomic(db) {
        val refund = db.refundDao().getById(refundId) ?: return@atomic false
        val tx = db.transactionDao().getById(originalTxId) ?: return@atomic false
        if (refund.status != "pending" || !fits(tx, refund)) return@atomic false
        db.refundDao().update(refund.copy(status = "linked", originalTransactionId = originalTxId))
        recomputeOriginalRefund(db, originalTxId)
        true
    }

    suspend fun convertPendingRefundToIncome(db: AppDatabase, refundId: Long, categoryId: Long): Boolean = atomic(db) {
        val refund = db.refundDao().getById(refundId) ?: return@atomic false
        if (refund.status != "pending" || db.categoryDao().getById(categoryId)?.type != "income") return@atomic false
        db.refundDao().update(refund.copy(status = "income_converted"))
        db.transactionDao().insert(refund.asIncome(categoryId, "manual"))
        true
    }

    suspend fun ignorePendingRefund(db: AppDatabase, refundId: Long): Boolean = atomic(db) {
        val refund = db.refundDao().getById(refundId) ?: return@atomic false
        if (refund.status != "pending") return@atomic false
        // 保留来源指纹，迟到的银行退款短信仍然能去重。
        db.refundDao().update(refund.copy(status = "ignored"))
        true
    }

    suspend fun deleteRefundAndRecompute(db: AppDatabase, refundId: Long): Boolean = atomic(db) {
        val refund = db.refundDao().getById(refundId) ?: return@atomic false
        db.refundDao().delete(refund)
        refund.originalTransactionId?.let { recomputeOriginalRefund(db, it) }
        true
    }
}
