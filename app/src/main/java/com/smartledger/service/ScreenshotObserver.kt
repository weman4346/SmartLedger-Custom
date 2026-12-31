package com.smartledger.service

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore.Images.Media
import android.widget.Toast
import com.smartledger.ConfirmPaymentActivity
import com.smartledger.SmartLedgerApp
import com.smartledger.ui.settings.ScreenshotPrefs
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.NotificationStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun isScreenshotCandidate(
    relativePath: String?, displayName: String?, bucketName: String?, dataPath: String? = null,
): Boolean {
    fun matches(value: String?) = value != null &&
        (value.contains("screenshot", ignoreCase = true) || "截图" in value || "截屏" in value)
    return matches(displayName) || matches(bucketName) || matches(relativePath?.takeIf { it.isNotBlank() } ?: dataPath)
}

private const val BATCH_SIZE = 8

internal data class ScreenshotRow(val id: Long, val candidate: Boolean, val pending: Boolean, val dateTaken: Long) {
    // DATE_ADDED 只有秒精度，不能用它判断截图是否早于应用退到后台的时刻。
    fun fromForeground(inForeground: Boolean, lastForegroundEndMs: Long) =
        inForeground || (dateTaken > 0L && dateTaken < lastForegroundEndMs - 1500L)
}

// HyperOS 可能只在插入时通知一次，待写入行此时仍不可见。补查期间不让其他照片推进游标。
internal suspend fun queryScreenshotBatch(
    query: () -> List<ScreenshotRow>?,
    changedWithin: suspend (Long) -> Boolean,
): List<ScreenshotRow>? {
    var retries = 0
    while (true) {
        val rows = query()
        if (retries == 2 || rows?.size == BATCH_SIZE || rows?.any { it.candidate } == true) return rows
        // 新通知会立即唤醒查询，并获得自己的两次补查机会。
        retries = if (changedWithin(if (retries == 0) 500L else 1200L)) 0 else retries + 1
    }
}

/** 仅由观察器的 IO 协程访问。尚未写完的行挡住后续 ID，直到写完或重试耗尽。 */
internal class ScreenshotCursor(initialId: Long) {
    enum class Action { SKIP, RETRY, RECOGNIZE }

    var lastSeenId = initialId
        private set
    private val processed = LinkedHashSet<Long>()
    private var waitingId = -1L
    private var retries = 0

    fun advance(id: Long, candidate: Boolean, foreground: Boolean, pending: Boolean): Action {
        if (id <= lastSeenId) return Action.SKIP
        val eligible = candidate && !foreground && id !in processed
        if (eligible && pending) {
            if (waitingId != id) {
                waitingId = id
                retries = 0
            }
            if (retries++ < 6) return Action.RETRY
        }
        lastSeenId = id
        if (!eligible || pending) return Action.SKIP
        processed.add(id)
        if (processed.size > 64) processed.remove(processed.first())
        return Action.RECOGNIZE
    }
}

internal class ScreenshotObserver(private val context: Context) {
    private val resolver = context.contentResolver
    private val images = Media.EXTERNAL_CONTENT_URI
    private var worker: Job? = null
    private var registered: ContentObserver? = null

    private fun allowed() = ScreenshotPrefs.isEnabled(context) && ScreenshotPrefs.hasFullImagePermission(context)

    @Synchronized
    fun start() {
        if (!allowed()) {
            stop()
            return
        }
        if (worker?.isActive == true) return
        ScreenshotPrefs.recordLastStatus(context, "正在启动截图监听")
        worker = CoroutineScope(Dispatchers.IO).launch {
            try {
                observe()
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                // 权限撤回或媒体库暂不可用。下次保活巡检重新建立基线。
                currentCoroutineContext().ensureActive()
                ScreenshotPrefs.recordLastStatus(context, "截图监听失败，请检查照片权限")
            }
        }
    }

    @Synchronized
    fun stop() {
        worker?.cancel()
        worker = null
        registered?.let { unregister(it) }
    }

    @Synchronized
    private fun unregister(observer: ContentObserver) {
        if (registered !== observer) return
        registered = null
        try {
            resolver.unregisterContentObserver(observer)
        } catch (_: RuntimeException) {
            // 系统可能已经移除了观察者。
        }
    }

    private suspend fun observe() {
        // 查询失败与空相册不同。失败时绝不能用 0 开始扫描。
        val progress = ScreenshotCursor(latestImageId() ?: run {
            ScreenshotPrefs.recordLastStatus(context, "无法读取相册，监听未启动")
            return
        })
        val registeredAtSec = System.currentTimeMillis() / 1000L
        val changes = Channel<Unit>(Channel.CONFLATED)
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                changes.trySend(Unit)
            }
        }
        val engine = ScreenshotOcrEngine(resolver)
        val session = currentCoroutineContext()
        try {
            synchronized(this) {
                session.ensureActive()
                if (!allowed()) return
                resolver.registerContentObserver(images, true, observer)
                registered = observer
                ScreenshotPrefs.recordLastStatus(context, "监听已启动，等待新截图")
            }
            // 补查基线和注册之间发生的插入。之后仅由变更、满批或待写入行触发。
            changes.trySend(Unit)
            for (change in changes) {
                session.ensureActive()
                if (!allowed()) return
                val rows = queryScreenshotBatch(
                    query = { queryRows(progress.lastSeenId, registeredAtSec) },
                    changedWithin = { timeout -> withTimeoutOrNull(timeout) { changes.receive() } != null },
                )
                if (rows == null) {
                    ScreenshotPrefs.recordLastStatus(context, "读取新截图失败")
                    continue
                }
                val previousId = progress.lastSeenId
                for (row in rows) {
                    session.ensureActive()
                    if (!allowed()) return
                    val foreground = row.fromForeground(SmartLedgerApp.isAppInForeground, SmartLedgerApp.lastForegroundEndMs)
                    when (progress.advance(row.id, row.candidate, foreground, row.pending)) {
                        ScreenshotCursor.Action.SKIP -> {
                            if (row.candidate) {
                                ScreenshotPrefs.recordLastStatus(context, if (foreground) "已跳过应用内截图" else "截图写入超时")
                            }
                        }
                        ScreenshotCursor.Action.RETRY -> {
                            delay(350)
                            changes.trySend(Unit)
                            break
                        }
                        ScreenshotCursor.Action.RECOGNIZE -> {
                            try {
                                capture(row, engine)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                report("截图处理失败")
                            }
                            if (!allowed()) return
                        }
                    }
                }
                if (rows.size == BATCH_SIZE && progress.lastSeenId > previousId) changes.trySend(Unit)
            }
        } finally {
            unregister(observer)
            changes.close()
            engine.close()
        }
    }

    private fun queryArgs(order: String, limit: Int) = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${Media._ID} $order")
        putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
    }

    private fun latestImageId(): Long? =
        resolver.query(images, arrayOf(Media._ID), queryArgs("DESC", 1), null)?.use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }

    private fun queryRows(lastSeenId: Long, registeredAtSec: Long): List<ScreenshotRow>? {
        val args = queryArgs("ASC", BATCH_SIZE).apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${Media._ID} > ? AND ${Media.DATE_ADDED} >= ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(lastSeenId.toString(), (registeredAtSec - 5).toString()))
        }
        val modern = Build.VERSION.SDK_INT >= 29
        val columns = arrayOf(Media._ID, Media.DISPLAY_NAME, Media.BUCKET_DISPLAY_NAME, Media.DATE_TAKEN)
        val projection = if (modern) columns + arrayOf(Media.RELATIVE_PATH, Media.IS_PENDING, Media.SIZE) else columns
        @Suppress("DEPRECATION") // 仅在相对路径缺失时判断目录名，图片始终通过 content URI 读取。
        val dataColumn = Media.DATA
        val result = try {
            resolver.query(images, projection + dataColumn, args, null)
        } catch (_: IllegalArgumentException) {
            // 部分系统媒体库拒绝返回旧版 DATA 列，其余字段仍可用。
            resolver.query(images, projection, args, null)
        }
        return result?.use { cursor ->
            val dataIndex = cursor.getColumnIndex(dataColumn)
            buildList {
                // 某些 ROM 会忽略 QUERY_ARG_LIMIT。
                while (size < BATCH_SIZE && cursor.moveToNext()) {
                    val path = if (modern) cursor.getString(4) else null
                    val dataPath = if (path.isNullOrBlank() && dataIndex >= 0) cursor.getString(dataIndex) else null
                    val candidate = isScreenshotCandidate(path, cursor.getString(1), cursor.getString(2), dataPath)
                    val pending = modern && (cursor.getInt(5) == 1 || cursor.getLong(6) <= 0L)
                    add(ScreenshotRow(cursor.getLong(0), candidate, pending, cursor.getLong(3)))
                }
            }
        }
    }

    private suspend fun capture(row: ScreenshotRow, engine: ScreenshotOcrEngine) {
        val lines = engine.recognize(ContentUris.withAppendedId(images, row.id))
        currentCoroutineContext().ensureActive()
        if (!allowed()) return
        val result = ScreenshotPaymentParser.parseDetailed(lines, ScreenshotPrefs.isWalletOnly(context))
        val receipt = result.receipt
        if (receipt == null) {
            report("已跳过 " + (result.rejectReason ?: "未匹配到支付回执"))
            return
        }
        val cents = CurrencyUtil.toCents(receipt.amount)
        val key = "screenshot:${row.id}:$cents:${receipt.type}"
        val time = row.dateTaken.takeIf { it > 0L } ?: System.currentTimeMillis()
        val joinedText = ScreenshotPaymentParser.captureText(lines)
        val payment = receipt.toPayment(key)
        val prefs = context.getSharedPreferences("smart_ledger", Context.MODE_PRIVATE)
        val confirm = prefs.getBoolean("confirm_all_auto", false) ||
            (prefs.getBoolean("confirm_uncertain", true) && payment.confidence == ParseConfidence.UNCERTAIN)
        currentCoroutineContext().ensureActive()
        if (!allowed()) return
        var pendingId: Long? = null
        val outcome = AutoCapture.record(context, payment, joinedText, time, listOf(key), holdForReview = confirm) {
            val similar = PendingConfirmStore.findSimilar(context, cents, payment.type, payment.merchant,
                payment.paymentMethod, time, payment.channelHint)
            if (confirm) {
                if (similar == null) {
                    pendingId = PendingConfirmStore.put(
                        context, payment.amount, payment.type, payment.merchant, payment.paymentMethod,
                        DedupHelper.appendNoticeKeys(null,
                            DedupHelper.withChannelHint(listOf(key), payment.channelHint, payment.notifyOrigin)),
                        time, payment.uncertainReason ?: "请确认截图账单", payment.rawSnippet,
                        payment.channelHint, payment.notifyOrigin
                    )
                }
            } else if (similar != null) {
                PendingConfirmStore.remove(context, similar.id)
                NotificationStyle.cancelConfirm(context, similar.id)
            }
            confirm
        }
        val status = if (outcome.detail == "等待用户确认") "待确认" else outcome.status
        report("$status ${receipt.paymentMethod} ¥${CurrencyUtil.fixed(receipt.amount)}")
        pendingId?.let { id ->
            withContext(Dispatchers.Main) {
                NotificationStyle.notifyNeedsConfirm(context, id, payment.amount, payment.paymentMethod, payment.uncertainReason)
                try {
                    context.startActivity(Intent(context, ConfirmPaymentActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(ConfirmPaymentActivity.EXTRA_PENDING_ID, id)
                    })
                } catch (_: RuntimeException) {
                    // 系统限制后台弹窗时，仍可从待确认通知或列表打开。
                }
            }
        }
    }

    private suspend fun report(message: String) {
        ScreenshotPrefs.recordLastStatus(context, message)
        if (!context.getSharedPreferences("smart_ledger", Context.MODE_PRIVATE).getBoolean("debug_toasts", false)) return
        withContext(Dispatchers.Main) { Toast.makeText(context, "截图记账：$message", Toast.LENGTH_SHORT).show() }
    }
}
