package com.smartledger.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "transactions",
    foreignKeys = [
        ForeignKey(
            entity = Category::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index("categoryId"), Index("transactionTime"), Index("notificationKey")]
)
data class Transaction(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val amount: Double,
    val type: String,
    val categoryId: Long? = null,
    val merchant: String? = null,
    val paymentMethod: String? = null,
    val note: String? = null,
    val source: String,
    val notificationKey: String? = null,
    val transactionTime: Long,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0.0")
    val refundedAmount: Double = 0.0,
    @ColumnInfo(defaultValue = "'none'")
    val refundStatus: String = "none",
    val originalAmount: Double? = null,
    @ColumnInfo(defaultValue = "'CNY'")
    val currency: String = "CNY",
    @ColumnInfo(defaultValue = "1.0")
    val exchangeRate: Double = 1.0,
) {
    @get:Ignore
    val netAmount: Double
        get() = if (type == "expense") (amount - refundedAmount).coerceAtLeast(0.0) else amount
}
