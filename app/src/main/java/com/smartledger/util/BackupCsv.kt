package com.smartledger.util

import com.smartledger.data.db.entity.Transaction
import java.io.BufferedReader
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** The original seven through nine column backup format, with a UTF-8 BOM on export. */
internal object BackupCsv {
    private val timestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.CHINA)
        .withResolverStyle(ResolverStyle.STRICT)

    // Distinguish our spreadsheet guard from a real leading apostrophe in an older backup.
    private const val GUARD = "'\u200B"

    private val amountToken = Regex("""\d+(?:\.\d+)?(?:[Ee][+-]?\d+)?""")

    fun escape(value: String): String {
        val first = value.firstOrNull { !it.isWhitespace() && it != '\uFEFF' && it != '\u200B' }
        val protect = value.startsWith(GUARD) || first != null && first in "=+-@＝＋－＠" ||
            value.firstOrNull()?.let { it in "\t\r\n" } == true
        val safe = if (protect) GUARD + value else value
        return if (safe.any { it in ",\"\r\n" } || safe != safe.trim()) {
            "\"" + safe.replace("\"", "\"\"") + "\""
        } else safe
    }

    fun unescape(value: String) = value.removePrefix(GUARD)

    // Physical lines are not records. Preserve CR, LF and doubled quotes inside a quoted cell.
    private fun records(reader: BufferedReader): Sequence<List<String>> = sequence {
        val cells = ArrayList<String>(9)
        val field = StringBuilder()
        var quoted = false
        var closed = false
        var malformed = false
        fun finishCell() {
            if (cells.size < 9) cells.add(if (closed) field.toString() else field.toString().trim())
            else malformed = true
            field.clear()
            closed = false
        }
        var c = reader.read()
        if (c == 0xFEFF) c = reader.read()
        while (true) {
            val ch = c.toChar()
            when {
                c == -1 || (!quoted && (ch == '\n' || ch == '\r')) -> {
                    finishCell()
                    if (!quoted && !malformed && cells.size >= 7) yield(cells.toList())
                    if (c == -1) break
                    cells.clear()
                    malformed = false
                }
                malformed -> Unit
                quoted -> if (ch == '"') {
                    quoted = false
                    closed = true
                } else field.append(ch)
                ch == ',' -> finishCell()
                ch == '"' && closed -> {
                    field.append('"')
                    quoted = true
                    closed = false
                }
                ch == '"' && field.isEmpty() -> quoted = true
                closed && ch.isWhitespace() -> Unit
                closed || ch == '"' -> malformed = true
                else -> field.append(ch)
            }
            c = reader.read()
        }
    }

    fun rows(reader: BufferedReader, categoryIds: Map<String, Long> = emptyMap()): Sequence<Transaction> {
        val zone = ZoneId.systemDefault()
        return records(reader).mapNotNull { cells ->
            val type = when (cells[2]) {
                "收入" -> "income"
                "支出" -> "expense"
                else -> return@mapNotNull null
            }
            if (!amountToken.matches(cells[3])) return@mapNotNull null
            val amount = cells[3].toDoubleOrNull() ?: return@mapNotNull null
            if (!amount.isFinite() || amount <= 0.0 || amount * 100 >= Long.MAX_VALUE ||
                CurrencyUtil.toCents(amount) / 100.0 != amount) return@mapNotNull null
            val time = try {
                LocalDateTime.parse(cells[0] + " " + cells[1], timestamp).atZone(zone).toInstant().toEpochMilli()
            } catch (_: DateTimeException) {
                return@mapNotNull null
            }
            val category = unescape(cells[4])
            Transaction(
                amount = amount, type = type, transactionTime = time,
                categoryId = categoryIds["$type:$category"] ?: categoryIds["$type:其他"],
                merchant = unescape(cells[5]).ifBlank { null },
                paymentMethod = unescape(cells[6]).ifBlank { null },
                note = cells.getOrNull(7)?.let(::unescape)?.ifBlank { null },
                source = if (cells.getOrNull(8) == "自动") "auto" else "manual"
            )
        }
    }
}
