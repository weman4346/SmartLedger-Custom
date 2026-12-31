package com.smartledger.data.db.dao

import androidx.room.*
import com.smartledger.data.db.entity.RefundRecord
import kotlinx.coroutines.flow.Flow

@Dao
interface RefundDao {
    @Insert
    suspend fun insert(refund: RefundRecord): Long

    @Update
    suspend fun update(refund: RefundRecord)

    @Delete
    suspend fun delete(refund: RefundRecord)

    @Query("SELECT * FROM refund_records WHERE id = :id")
    suspend fun getById(id: Long): RefundRecord?

    @Query("SELECT * FROM refund_records ORDER BY refundTime DESC")
    fun getAll(): Flow<List<RefundRecord>>

    @Query("SELECT * FROM refund_records WHERE status = 'pending' ORDER BY refundTime DESC")
    fun getPending(): Flow<List<RefundRecord>>

    @Query("SELECT * FROM refund_records WHERE status = 'pending' ORDER BY refundTime DESC")
    suspend fun getPendingOnce(): List<RefundRecord>

    @Query("SELECT COUNT(*) FROM refund_records WHERE status = 'pending'")
    fun getPendingCount(): Flow<Int>

    @Query("SELECT * FROM refund_records WHERE originalTransactionId = :txId ORDER BY refundTime DESC")
    fun getByOriginalId(txId: Long): Flow<List<RefundRecord>>

    @Query("SELECT * FROM refund_records WHERE originalTransactionId = :txId ORDER BY refundTime DESC")
    suspend fun getByOriginalIdOnce(txId: Long): List<RefundRecord>

    @Query("SELECT * FROM refund_records WHERE refundTime BETWEEN :startTime AND :endTime ORDER BY refundTime DESC")
    suspend fun getRecentRefunds(startTime: Long, endTime: Long): List<RefundRecord>

    @Query("DELETE FROM refund_records WHERE originalTransactionId = :txId")
    suspend fun deleteByOriginalId(txId: Long)

    @Query("UPDATE refund_records SET originalTransactionId = NULL, status = 'pending' WHERE originalTransactionId = :txId")
    suspend fun detachOriginal(txId: Long)
}
