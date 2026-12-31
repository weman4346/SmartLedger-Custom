package com.smartledger.service

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Bundle
import android.provider.Telephony.Sms
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** 只观察本次注册之后新增的收件箱记录。所有游标及进度均由同一个 IO 协程管理。 */
internal class SmsInboxObserver(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val resolver = context.contentResolver
    private val uri = Sms.Inbox.CONTENT_URI
    private var lastSeenId = 0L
    private var registered = false
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            changes.trySend(Unit)
        }
    }

    private fun canRead() = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
        PackageManager.PERMISSION_GRANTED

    init {
        scope.launch {
            try {
                for (change in changes) {
                    try {
                        if (!canRead()) {
                            unregister()
                            continue
                        }
                        if (!registered) {
                            // 查询失败不能当成空收件箱，否则会导入历史短信。
                            lastSeenId = latestId() ?: continue
                            ensureActive()
                            if (!canRead()) continue
                            resolver.registerContentObserver(uri, true, observer)
                            registered = true
                        }
                        // 注册后马上补查一次，覆盖读取最大 ID 与注册之间的插入。
                        drainBatch()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: SecurityException) {
                        unregister()
                    } catch (_: RuntimeException) {
                        // 部分 ROM 的短信提供程序可能暂时不可用，下一次变更或保活巡检再试。
                    }
                }
            } finally {
                unregister()
            }
        }
    }

    fun start() {
        changes.trySend(Unit)
    }

    fun stop() {
        changes.close()
        scope.cancel()
    }

    private fun unregister() {
        if (!registered) return
        registered = false
        try {
            resolver.unregisterContentObserver(observer)
        } catch (_: RuntimeException) {
            // 进程或权限变化时系统可能已移除观察者。
        }
    }

    private fun latestId(): Long? {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${Sms._ID} DESC")
            putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
        }
        return resolver.query(uri, arrayOf(Sms._ID), args, null)?.use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }

    private suspend fun drainBatch() {
        if (!canRead()) return
        val previousId = lastSeenId
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${Sms._ID} > ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(lastSeenId.toString()))
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${Sms._ID} ASC")
            putInt(ContentResolver.QUERY_ARG_LIMIT, BATCH_SIZE)
        }
        // 第一遍不请求正文，个人短信只推进游标。部分提供程序忽略 QUERY_ARG_LIMIT。
        val columns = arrayOf(Sms._ID, Sms.ADDRESS, Sms.DATE)
        val rows: List<Row> = resolver.query(uri, columns, args, null)?.use { cursor ->
            buildList<Row> {
                while (size < BATCH_SIZE && cursor.moveToNext()) {
                    add(Row(cursor.getLong(0), cursor.getString(1).orEmpty(), cursor.getLong(2)))
                }
            }
        } ?: return
        for (row in rows) {
            scope.ensureActive()
            if (row.id <= lastSeenId) continue
            val body = if (isBankSmsCandidate(row.address)) bankBody(row) else null
            lastSeenId = row.id
            if (body != null) {
                scope.ensureActive()
                captureBankSms(context, "短信箱", SmsPart(row.address, body, row.date))
            }
        }
        if (rows.size == BATCH_SIZE && lastSeenId > previousId) changes.trySend(Unit)
    }

    private fun bankBody(row: Row): String? {
        if (!canRead()) return null
        // 在提供程序一侧排除验证码，captureBankSms 仍会再次检查来源和正文。
        val args = arrayOf(row.id.toString(), row.address, *secretPatterns)
        return resolver.query(uri, arrayOf(Sms.BODY), bodySelection, args, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }

    private data class Row(val id: Long, val address: String, val date: Long)

    private companion object {
        const val BATCH_SIZE = 10
        val secretPatterns = smsSecrets.map { "%$it%" }.toTypedArray()
        val bodySelection = "${Sms._ID} = ? AND ${Sms.ADDRESS} = ?" +
            smsSecrets.joinToString("") { " AND ${Sms.BODY} NOT LIKE ?" }
    }
}
