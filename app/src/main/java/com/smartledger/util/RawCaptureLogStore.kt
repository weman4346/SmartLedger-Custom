package com.smartledger.util

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 只在应用私有目录写入。诊断失败不能中断入账。 */
object RawCaptureLogStore {
    private const val LIMIT = 100
    data class Entry(
        val time: Long, val source: String, val appOrSender: String,
        val summary: String, val status: String, val detail: String,
    )

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "capture_logs.json"))

    @Synchronized
    fun record(context: Context, source: String, appOrSender: String, summary: String,
               status: String, detail: String = "", time: Long = System.currentTimeMillis()) {
        runCatching {
            val entry = Entry(time, source, appOrSender, summary.take(160), status, detail)
            val json = JSONArray()
            for (row in listOf(entry) + getAll(context).take(LIMIT - 1)) {
                json.put(JSONObject().put("time", row.time).put("source", row.source)
                    .put("appOrSender", row.appOrSender).put("summary", row.summary)
                    .put("status", row.status).put("detail", row.detail))
            }
            val file = file(context)
            val stream = file.startWrite()
            try {
                stream.write(json.toString().toByteArray())
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
            }
        }
    }

    @Synchronized
    fun getAll(context: Context): List<Entry> = runCatching {
        val rows = JSONArray(file(context).readFully().toString(Charsets.UTF_8))
        List(minOf(LIMIT, rows.length())) { index ->
            val row = rows.getJSONObject(index)
            Entry(row.getLong("time"), row.getString("source"), row.getString("appOrSender"),
                row.getString("summary").take(160), row.getString("status"), row.optString("detail"))
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun clear(context: Context) = file(context).delete()

    fun formatForCopy(entries: List<Entry>): String {
        val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
        return entries.joinToString("\n\n") {
            "${format.format(Instant.ofEpochMilli(it.time))} ${it.source} ${it.appOrSender} · ${it.status}\n" +
                listOf(it.summary, it.detail).filter(String::isNotBlank).joinToString("\n")
        }
    }
}
