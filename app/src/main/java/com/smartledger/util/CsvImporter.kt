package com.smartledger.util

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.smartledger.data.db.AppDatabase
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.DedupHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

object CsvImporter {

    /**
     * 按文件名恢复（扫描 MediaStore + 各备份目录）
     */
    suspend fun restore(context: Context, fileName: String): Int = withContext(Dispatchers.IO) {
        val entry = BackupStorage.listBackups(context).firstOrNull { it.fileName == fileName }
            ?: return@withContext -1
        restoreFromEntry(context, entry)
    }

    suspend fun restoreFromEntry(context: Context, entry: BackupStorage.Entry): Int =
        withContext(Dispatchers.IO) {
            val reader = BackupStorage.openReader(context, entry) ?: return@withContext -1
            reader.use { restoreFromReader(context, it) }
        }

    /** 从用户选择的文件 Uri 恢复（SAF） */
    suspend fun restoreFromUri(context: Context, uri: Uri): Int = withContext(Dispatchers.IO) {
        try {
            val input = context.contentResolver.openInputStream(uri) ?: return@withContext -1
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                restoreFromReader(context, reader)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            -1
        }
    }

    private suspend fun restoreFromReader(context: Context, reader: BufferedReader): Int {
        return try {
            val db = AppDatabase.getInstance(context)
            val categories = db.categoryDao().getAllOnce().associate { "${it.type}:${it.name}" to it.id }
            val dao = db.transactionDao()
            var count = 0
            // Read the document outside the write lock. Check and insert each batch atomically with capture.
            for (batch in BackupCsv.rows(reader, categories).chunked(256)) {
                count += DedupHelper.exclusive {
                    db.withTransaction {
                        val existing = dao.getByTimeRangeOnce(
                            batch.minOf { it.transactionTime } - 1000,
                            batch.maxOf { it.transactionTime } + 1000
                        )
                        val missing = missingRows(batch, existing)
                        if (missing.isNotEmpty()) dao.insertAll(missing)
                        missing.size
                    }
                }
            }
            count
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            -1
        }
    }

    internal fun missingRows(batch: List<Transaction>, existing: List<Transaction>): List<Transaction> {
        // Exports have second precision. Preserve the previous inclusive one-second tolerance.
        fun key(t: Transaction) = Triple(t.type, CurrencyUtil.toCents(t.amount), t.merchant.orEmpty())
        val times = existing.groupByTo(mutableMapOf(), ::key) { it.transactionTime }
        return batch.filter { row ->
            val seen = times.getOrPut(key(row)) { mutableListOf() }
            val time = row.transactionTime
            val missing = seen.none { it in (time - 1000)..(time + 1000) }
            if (missing) seen.add(time)
            missing
        }
    }
}
