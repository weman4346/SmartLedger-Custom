package com.smartledger.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.smartledger.data.db.AppDatabase
import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.Transaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

object CsvExporter {

    suspend fun export(context: Context, yearMonth: String? = null): Uri? = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getInstance(context)
            val categories = db.categoryDao().getAllOnce()
            val categoryMap = categories.associateBy { it.id }

            val transactions = if (yearMonth != null) {
                val start = DateUtil.getMonthStartTime(yearMonth)
                val end = DateUtil.getMonthEndTime(yearMonth)
                db.transactionDao().getByTimeRangeOnce(start, end)
            } else {
                db.transactionDao().getAllOnce()
            }

            if (transactions.isEmpty()) return@withContext null

            val fileName = if (yearMonth != null) {
                "SmartLedger_${yearMonth}.csv"
            } else {
                val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA)
                "SmartLedger_${dateFormat.format(Date())}.csv"
            }

            exportToStorage(context, transactions, categoryMap, fileName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun export(context: Context, startTime: Long, endTime: Long): Uri? = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getInstance(context)
            val categories = db.categoryDao().getAllOnce()
            val categoryMap = categories.associateBy { it.id }

            val transactions = db.transactionDao().getByTimeRangeOnce(startTime, endTime)
            if (transactions.isEmpty()) return@withContext null

            val dateFormat = SimpleDateFormat("yyyyMMdd", Locale.CHINA)
            val fileName =
                "SmartLedger_${dateFormat.format(Date(startTime))}_${dateFormat.format(Date(endTime))}.csv"

            exportToStorage(context, transactions, categoryMap, fileName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun exportToStorage(
        context: Context,
        transactions: List<Transaction>,
        categoryMap: Map<Long, Category>,
        fileName: String
    ): Uri? = BackupStorage.writeCsv(context, fileName, encode(transactions, categoryMap))

    internal fun encode(transactions: List<Transaction>, categoryMap: Map<Long, Category>): String {
        val sb = StringBuilder()
        sb.append('\uFEFF')
        sb.append("日期,时间,类型,金额,分类,商户,支付方式,备注,来源\n")

        val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.CHINA)

        for (t in transactions) {
            val date = dateFormat.format(Date(t.transactionTime))
            val time = timeFormat.format(Date(t.transactionTime))
            val type = if (t.type == "expense") "支出" else "收入"
            val category = BackupCsv.escape(t.categoryId?.let { categoryMap[it]?.name } ?: "未分类")
            val merchant = BackupCsv.escape(t.merchant ?: "")
            val method = BackupCsv.escape(t.paymentMethod ?: "")
            val note = BackupCsv.escape(t.note ?: "")
            val source = if (t.source == "auto") "自动" else "手动"
            sb.append("$date,$time,$type,${t.amount},$category,$merchant,$method,$note,$source\n")
        }

        return sb.toString()
    }

    fun shareFile(context: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "导出记账数据"))
    }
}
