package com.smartledger.util

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备份持久化：优先写入公共「下载/SmartLedger」，卸载后仍可扫描恢复。
 */
object BackupStorage {

    private const val TAG = "BackupStorage"
    private const val RELATIVE_DIR = "SmartLedger"
    /** MediaStore RELATIVE_PATH，须为编译期常量拼接形式 */
    private const val DOWNLOADS_REL = "Download/SmartLedger"
    private const val THIRTY_DAYS_MS = 30L * 24 * 60 * 60 * 1000

    data class Entry(
        val fileName: String,
        val dateMs: Long,
        val sizeBytes: Long,
        /** MediaStore Uri；文件路径备份则为 null */
        val contentUri: Uri?,
        val file: File?
    ) {
        // A backup with the same display name in another directory is a separate file.
        internal fun deleteSelected(deleteMedia: (Uri) -> Unit) {
            if (contentUri != null) deleteMedia(contentUri) else file?.delete()
        }
    }

    internal fun isBackupDirectory(relativePath: String?): Boolean = when (relativePath?.trimEnd('/')) {
        DOWNLOADS_REL, "Downloads/$RELATIVE_DIR", "Documents/$RELATIVE_DIR" -> true
        else -> false
    }

    fun appFileDirs(context: Context): List<File> = listOf(
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            RELATIVE_DIR
        ),
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            RELATIVE_DIR
        ),
        File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), RELATIVE_DIR),
        File(context.filesDir, RELATIVE_DIR)
    )

    /**
     * 写入 CSV 文本，返回可分享 Uri（优先 MediaStore Downloads）。
     */
    fun writeCsv(context: Context, fileName: String, csvContent: String): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                // 由 Downloads 处理同名冲突，写入失败时保留上一次备份。
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, DOWNLOADS_REL)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    writePending(csvContent, { resolver.openOutputStream(uri) }, {
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    }, { resolver.delete(uri, null, null) })
                    Log.d(TAG, "Wrote MediaStore backup: $fileName")
                    pruneOlderThan(context)
                    return uri
                }
            } catch (e: Exception) {
                Log.w(TAG, "MediaStore write failed, fallback to file", e)
            }
        }

        val file = writeFile(appFileDirs(context), fileName, csvContent) ?: return null
        pruneOlderThan(context)
        return androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    internal fun writePending(
        csv: String, open: () -> OutputStream?, publish: () -> Int, discard: () -> Unit
    ) {
        try {
            val stream = open() ?: throw IOException("Missing backup stream")
            stream.bufferedWriter(Charsets.UTF_8).use { it.write(csv) }
            if (publish() != 1) throw IOException("Backup could not be published")
        } catch (e: Exception) {
            runCatching { discard() }
            throw e
        }
    }

    fun listBackups(context: Context): List<Entry> {
        val map = linkedMapOf<String, Entry>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val projection = arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.RELATIVE_PATH
                )
                val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
                val args = arrayOf("SmartLedger%.csv")
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    args,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )?.use { c ->
                    val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val modIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val dirIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                    while (c.moveToNext()) {
                        if (!isBackupDirectory(c.getString(dirIdx))) continue
                        val name = c.getString(nameIdx) ?: continue
                        if (!name.endsWith(".csv")) continue
                        val id = c.getLong(idIdx)
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, id
                        )
                        val entry = Entry(
                            fileName = name,
                            dateMs = c.getLong(modIdx) * 1000L,
                            sizeBytes = c.getLong(sizeIdx),
                            contentUri = uri,
                            file = null
                        )
                        val old = map[name]
                        if (old == null || entry.dateMs > old.dateMs) map[name] = entry
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "MediaStore list failed", e)
            }
        }

        for (dir in appFileDirs(context)) {
            if (!dir.exists()) continue
            dir.listFiles()?.filter {
                it.isFile && it.name.endsWith(".csv") && it.name.startsWith("SmartLedger")
            }?.forEach { f ->
                val entry = Entry(
                    fileName = f.name,
                    dateMs = f.lastModified(),
                    sizeBytes = f.length(),
                    contentUri = null,
                    file = f
                )
                val old = map[f.name]
                if (old == null || entry.dateMs > old.dateMs) map[f.name] = entry
            }
        }

        return map.values.sortedByDescending { it.dateMs }
    }

    fun openReader(context: Context, entry: Entry): BufferedReader? {
        return try {
            when {
                entry.contentUri != null ->
                    BufferedReader(
                        InputStreamReader(
                            context.contentResolver.openInputStream(entry.contentUri),
                            Charsets.UTF_8
                        )
                    )
                entry.file != null && entry.file.exists() ->
                    BufferedReader(InputStreamReader(entry.file.inputStream(), Charsets.UTF_8))
                else -> null
            }
        } catch (e: Exception) {
            Log.e(TAG, "openReader failed", e)
            null
        }
    }

    fun findLatest(context: Context): Entry? = listBackups(context).firstOrNull()

    /** 备份写入成功后调用：删除早于 30 天的备份，手机上只留近一个月。 */
    fun pruneOlderThan(context: Context, maxAgeMs: Long = THIRTY_DAYS_MS) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        val stale = listBackups(context).filter { it.dateMs in 1 until cutoff }
        for (entry in stale) {
            deleteEntry(context, entry)
        }
        if (stale.isNotEmpty()) {
            Log.d(TAG, "Pruned ${stale.size} backups older than 30 days")
        }
    }

    fun deleteEntry(context: Context, entry: Entry) {
        try {
            entry.deleteSelected { context.contentResolver.delete(it, null, null) }
        } catch (e: Exception) {
            Log.w(TAG, "Could not delete backup", e)
        }
    }

    fun formatDate(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(ms))

    fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format(Locale.CHINA, "%.1f MB", bytes / 1024.0 / 1024.0)
    }

    fun countCsvRecords(context: Context, entry: Entry): Int {
        return try {
            openReader(context, entry)?.use { reader ->
                BackupCsv.rows(reader).count()
            } ?: 0
        } catch (_: Exception) {
            0
        }
    }

    internal fun writeFile(dirs: List<File>, fileName: String, csv: String): File? {
        for (dir in dirs) {
            try {
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                val pending = File.createTempFile("ledger-", ".tmp", dir)
                try {
                    pending.bufferedWriter(Charsets.UTF_8).use { it.write(csv) }
                    Files.move(pending.toPath(), file.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    return file
                } finally {
                    pending.delete()
                }
            } catch (_: Exception) {
                // Try the next public or app-private directory.
            }
        }
        return null
    }
}
