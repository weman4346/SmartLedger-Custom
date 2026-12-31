package com.smartledger.data.db.dao

import androidx.room.*
import com.smartledger.data.db.entity.Transaction
import kotlinx.coroutines.flow.Flow

data class LedgerTotals(val expense: Double = 0.0, val income: Double = 0.0, val refunded: Double = 0.0)

private const val LEDGER_TOTALS = """
    SELECT COALESCE(SUM(CASE WHEN type = 'expense' AND amount > refundedAmount
                             THEN amount - refundedAmount ELSE 0.0 END), 0.0) AS expense,
           COALESCE(SUM(CASE WHEN type = 'income' THEN amount ELSE 0.0 END), 0.0) AS income,
           COALESCE(SUM(CASE WHEN type = 'expense' THEN refundedAmount ELSE 0.0 END), 0.0) AS refunded
    FROM transactions
"""

@Dao
interface TransactionDao {

    @Insert
    suspend fun insert(transaction: Transaction): Long

    @Insert
    suspend fun insertAll(transactions: List<Transaction>)

    @Update
    suspend fun update(transaction: Transaction)

    @Query("SELECT * FROM transactions WHERE id = :id")
    fun observeById(id: Long): Flow<Transaction?>

    @Query("UPDATE transactions SET categoryId = :categoryId WHERE id = :id " +
        "AND EXISTS (SELECT 1 FROM categories WHERE id = :categoryId AND type = transactions.type)")
    suspend fun setCategory(id: Long, categoryId: Long): Int

    @Delete
    suspend fun delete(transaction: Transaction)

    @Query("SELECT * FROM transactions ORDER BY transactionTime DESC")
    fun getAll(): Flow<List<Transaction>>

    @Query("SELECT * FROM transactions ORDER BY transactionTime DESC")
    suspend fun getAllOnce(): List<Transaction>

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun getById(id: Long): Transaction?

    @Query("SELECT * FROM transactions WHERE notificationKey = :key LIMIT 1")
    suspend fun getByNotificationKey(key: String): Transaction?

    /**
     * 一条交易可能挂了多个通知指纹（收银台 + 银行卡），用逗号拼在 notificationKey 里。
     * 指纹是十六进制，不含 LIKE 通配符。
     */
    @Query(
        "SELECT * FROM transactions WHERE notificationKey = :key " +
            "OR notificationKey LIKE :prefix ESCAPE '\\' " +
            "OR notificationKey LIKE :suffix ESCAPE '\\' " +
            "OR notificationKey LIKE :middle ESCAPE '\\' LIMIT 1"
    )
    suspend fun findByNoticeKeyEscaped(
        key: String,
        prefix: String,
        suffix: String,
        middle: String,
    ): Transaction?

    /**
     * 一条交易可能挂了多个通知指纹（收银台 + 银行卡），用逗号拼在 notificationKey 里。
     * 账单指纹可能带商户名，% 和 _ 要转义，避免 LIKE 误命中。
     */
    suspend fun findByNoticeKey(key: String): Transaction? {
        val escaped = key
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
        return findByNoticeKeyEscaped(key, "$escaped,%", "%,$escaped", "%,$escaped,%")
    }

    @Query("SELECT * FROM transactions WHERE transactionTime BETWEEN :startTime AND :endTime ORDER BY transactionTime DESC")
    fun getByTimeRange(startTime: Long, endTime: Long): Flow<List<Transaction>>

    @Query("SELECT * FROM transactions WHERE transactionTime BETWEEN :startTime AND :endTime ORDER BY transactionTime DESC")
    suspend fun getByTimeRangeOnce(startTime: Long, endTime: Long): List<Transaction>

    @Query("SELECT COALESCE(SUM(CASE WHEN amount > refundedAmount THEN amount - refundedAmount ELSE 0.0 END), 0) FROM transactions WHERE type = 'expense' AND transactionTime BETWEEN :startTime AND :endTime")
    fun getExpenseSum(startTime: Long, endTime: Long): Flow<Double>

    @Query("SELECT COALESCE(SUM(amount), 0) FROM transactions WHERE type = 'income' AND transactionTime BETWEEN :startTime AND :endTime")
    fun getIncomeSum(startTime: Long, endTime: Long): Flow<Double>

    @Query(LEDGER_TOTALS)
    fun totals(): Flow<LedgerTotals>

    @Query(LEDGER_TOTALS + " WHERE transactionTime BETWEEN :startTime AND :endTime")
    fun totals(startTime: Long, endTime: Long): Flow<LedgerTotals>

    @Query("SELECT COALESCE(SUM(CASE WHEN amount > refundedAmount THEN amount - refundedAmount ELSE 0.0 END), 0) FROM transactions WHERE type = 'expense' AND categoryId = :categoryId AND transactionTime BETWEEN :startTime AND :endTime")
    fun getExpenseByCategory(categoryId: Long, startTime: Long, endTime: Long): Flow<Double>

    @Query("SELECT categoryId, SUM(CASE WHEN amount > refundedAmount THEN amount - refundedAmount ELSE 0.0 END) as total FROM transactions WHERE type = 'expense' AND transactionTime BETWEEN :startTime AND :endTime GROUP BY categoryId ORDER BY total DESC")
    fun getExpenseGroupByCategory(startTime: Long, endTime: Long): Flow<List<CategoryTotal>>

    @Query("""
        SELECT * FROM transactions WHERE merchant LIKE :pattern ESCAPE '!' OR note LIKE :pattern ESCAPE '!'
        OR (:amountCents IS NOT NULL AND ROUND(amount * 100) = :amountCents) ORDER BY transactionTime DESC
    """)
    fun search(pattern: String, amountCents: Long?): Flow<List<Transaction>>

    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun getCount(): Int

    @Query("SELECT MIN(transactionTime) FROM transactions")
    suspend fun getFirstTransactionTime(): Long?
}

data class CategoryTotal(
    val categoryId: Long?,
    val total: Double
)
