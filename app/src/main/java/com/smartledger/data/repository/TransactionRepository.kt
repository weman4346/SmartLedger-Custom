package com.smartledger.data.repository

import androidx.room.withTransaction
import com.smartledger.data.db.AppDatabase
import com.smartledger.service.AutoCapture
import com.smartledger.service.DedupHelper
import com.smartledger.service.RefundReconciler
import com.smartledger.data.db.dao.CategoryTotal
import com.smartledger.data.db.dao.LedgerTotals
import com.smartledger.data.db.entity.Transaction
import kotlinx.coroutines.flow.Flow

class TransactionRepository(private val db: AppDatabase) {
    private val dao = db.transactionDao()
    val refundDao = db.refundDao()

    val allTransactions: Flow<List<Transaction>> = dao.getAll()

    suspend fun insert(transaction: Transaction): Long = dao.insert(transaction)

    suspend fun update(transaction: Transaction) = DedupHelper.exclusive {
        AutoCapture.cancelClassification(transaction.id)
        db.withTransaction {
            if (transaction.type != "expense") refundDao.detachOriginal(transaction.id)
            // 编辑期间可能收到新的退款，重新从关联记录计算，不能覆盖成旧快照。
            dao.update(RefundReconciler.withRefunds(transaction, refundDao.getByOriginalIdOnce(transaction.id)))
        }
    }

    suspend fun delete(transaction: Transaction) = DedupHelper.exclusive {
        db.withTransaction {
            AutoCapture.cancelClassification(transaction.id)
            if (DedupHelper.simulationKey(transaction.notificationKey) != null) {
                refundDao.deleteByOriginalId(transaction.id)
            } else {
                refundDao.detachOriginal(transaction.id)
            }
            dao.delete(transaction)
        }
    }

    suspend fun getById(id: Long): Transaction? = dao.getById(id)

    suspend fun getByNotificationKey(key: String): Transaction? = dao.getByNotificationKey(key)

    fun getByTimeRange(startTime: Long, endTime: Long): Flow<List<Transaction>> =
        dao.getByTimeRange(startTime, endTime)

    fun getExpenseSum(startTime: Long, endTime: Long): Flow<Double> =
        dao.getExpenseSum(startTime, endTime)

    fun getIncomeSum(startTime: Long, endTime: Long): Flow<Double> =
        dao.getIncomeSum(startTime, endTime)

    fun totals(): Flow<LedgerTotals> = dao.totals()

    fun totals(startTime: Long, endTime: Long): Flow<LedgerTotals> = dao.totals(startTime, endTime)

    fun getExpenseByCategory(categoryId: Long, startTime: Long, endTime: Long): Flow<Double> =
        dao.getExpenseByCategory(categoryId, startTime, endTime)

    fun getExpenseGroupByCategory(startTime: Long, endTime: Long): Flow<List<CategoryTotal>> =
        dao.getExpenseGroupByCategory(startTime, endTime)

    fun search(keyword: String): Flow<List<Transaction>> =
        dao.search(searchPattern(keyword), searchAmountCents(keyword))
}

internal fun searchPattern(keyword: String): String =
    "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"

private val searchAmount = Regex("""[¥￥]?\s*(?:\d+|\d{1,3}(?:,\d{3})+)(?:\.\d{1,2})?元?""")

internal fun searchAmountCents(keyword: String): Long? {
    val text = keyword.trim()
    if (!searchAmount.matches(text)) return null
    val amount = text.trimStart('¥', '￥').trim().removeSuffix("元").replace(",", "")
    return try {
        amount.toBigDecimal().movePointRight(2).longValueExact()
    } catch (_: ArithmeticException) {
        null
    }
}
