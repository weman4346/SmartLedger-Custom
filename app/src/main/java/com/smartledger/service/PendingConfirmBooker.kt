package com.smartledger.service

import android.content.Context
import com.smartledger.data.db.AppDatabase
import com.smartledger.data.db.entity.Transaction
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.NotificationStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 单笔确认和列表里的「全部计入」走同一条入账。
 * 已有相同账单时并进去，不再新增一笔。
 */
object PendingConfirmBooker {

    // A confirmation activity and the batch screen can hold the same item with different edits.
    internal suspend fun bookOnce(
        isPending: () -> Boolean,
        consume: () -> Unit,
        save: suspend () -> Unit,
    ): Boolean = DedupHelper.exclusive {
        if (!isPending()) return@exclusive false
        save()
        consume()
        true
    }

    suspend fun book(
        context: Context,
        pending: PendingConfirmStore.Pending,
        amount: Double,
        type: String,
        merchant: String?,
    ): Boolean {
        if (!amount.isFinite() || amount <= 0.0) return false
        return withContext(Dispatchers.IO) {
            try {
                val app = context.applicationContext
                val db = AppDatabase.getInstance(app)
                val amountCents = CurrencyUtil.toCents(amount)
                bookOnce(
                    isPending = { PendingConfirmStore.get(app, pending.id) == pending },
                    consume = {
                        PendingConfirmStore.remove(app, pending.id)
                        PendingConfirmStore.noticeTokens(pending.notificationKey).forEach { token ->
                            ProcessedNoticeStore.mark(app, token)
                        }
                        NotificationStyle.cancelConfirm(app, pending.id)
                    }
                ) {
                    val duplicate = DedupHelper.findDuplicate(
                        db.transactionDao(),
                        amountCents,
                        type,
                        merchant,
                        pending.paymentMethod,
                        pending.transactionTime,
                        pending.channelHint,
                        pending.notifyOrigin,
                        pending.currency,
                    )
                    if (duplicate != null) {
                        val categories = db.categoryDao().getAllOnce()
                        DedupHelper.absorbDuplicate(
                            db.transactionDao(),
                            duplicate,
                            pending.paymentMethod,
                            merchant,
                            pending.transactionTime,
                            listOfNotNull(pending.notificationKey),
                            categories,
                            pending.channelHint,
                            pending.notifyOrigin,
                            pending.currency,
                            pending.originalAmount,
                        )
                        return@bookOnce
                    }

                    val categoryId = try {
                        val categories = db.categoryDao().getAllOnce()
                        SmartCategorizer.categorize(
                            merchant = merchant,
                            paymentMethod = pending.paymentMethod,
                            note = null,
                            categories = categories,
                            type = type,
                            channelHint = pending.channelHint,
                            extraText = pending.rawSnippet,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }

                    val id = db.transactionDao().insert(
                        Transaction(
                            amount = amount,
                            type = type,
                            categoryId = categoryId,
                            merchant = merchant,
                            paymentMethod = pending.paymentMethod,
                            note = pending.reason?.let { "确认入账：$it" },
                            source = "auto",
                            notificationKey = DedupHelper.appendNoticeKeys(
                                pending.notificationKey,
                                listOfNotNull(
                                    DedupHelper.hintToken(pending.channelHint),
                                    DedupHelper.originToken(pending.notifyOrigin),
                                ),
                            ),
                            transactionTime = pending.transactionTime,
                            currency = pending.currency,
                            originalAmount = pending.originalAmount,
                            exchangeRate = if (amount != pending.amount && pending.originalAmount != null) {
                                amount / pending.originalAmount
                            } else pending.exchangeRate,
                        )
                    )
                    NotificationStyle.notifyPaymentDetected(
                        app,
                        amount,
                        merchant,
                        pending.paymentMethod,
                        type,
                        id,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
    }
}
