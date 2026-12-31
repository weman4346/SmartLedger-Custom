package com.smartledger.data.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "refund_records",
    indices = [Index("originalTransactionId"), Index("refundTime"), Index("status")]
)
data class RefundRecord(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val originalTransactionId: Long? = null,
    val amount: Double,
    val originalAmount: Double? = null,
    val currency: String = "CNY",
    val merchant: String? = null,
    val paymentMethod: String? = null,
    val channelHint: String? = null,
    val note: String? = null,
    val refundTime: Long,
    val status: String = "pending",
    val noticeKeys: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)
