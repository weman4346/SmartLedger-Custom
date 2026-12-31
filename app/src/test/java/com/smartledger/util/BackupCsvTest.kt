package com.smartledger.util

import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.BillImport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files

class BackupCsvTest {
    private val row = Transaction(amount = 19.99, type = "expense", categoryId = 1L,
        merchant = "书,\"店\"", paymentMethod = "卡\r尾号",
        note = "  第一行\r\n第二行, \"第三行\"\n  ", source = "auto", transactionTime = 1_800_000_000_000L)
    private val category = Category(1L, "书,报\"刊\"", "MenuBook", 0L, "expense")
    private fun encode(tx: Transaction) = CsvExporter.encode(listOf(tx), mapOf(1L to category))
    private fun decode(text: String) = text.reader().buffered().use {
        BackupCsv.rows(it, mapOf("expense:${category.name}" to 1L)).toList()
    }

    @Test fun csvRoundTripPreservesAllTextAndCountsLogicalRecords() {
        val csv = encode(row)
        assertTrue(csv.startsWith("\uFEFF日期,时间,类型,金额,分类,商户,支付方式,备注,来源\n"))
        val restored = decode(csv).single()
        assertEquals(row, restored.copy(createdAt = row.createdAt))
    }

    @Test fun formulaPrefixesAreGuardedAndRealApostrophesSurvive() {
        for (input in listOf("=1+2", "+123", "-7", "@cmd", "  =SUM(1,2)", "\t=2", "\r@a", "\n+1",
                "＝1", "\uFEFF-1", "'\u200B=1")) {
            assertTrue(input, BackupCsv.escape(input).removePrefix("\"").startsWith("'"))
            val tx = row.copy(merchant = input, paymentMethod = input, note = input)
            assertEquals(tx, decode(encode(tx)).single().copy(createdAt = tx.createdAt))
        }
        assertEquals("'=old", BackupCsv.unescape("'=old"))
        assertEquals("普通文本", BackupCsv.escape("普通文本"))
    }

    @Test fun ledgerBillImportAlsoReadsShieldedMerchant() {
        val csv = encode(row.copy(merchant = "=商家", note = "备注", paymentMethod = "支付宝"))
        val parsed = BillImport.parse(csv).rows.single()
        assertEquals("=商家", parsed.counterparty)
    }

    @Test fun skipInvalidMoneyDatesTypesAndBrokenQuotesWithoutInventingRows() {
        val good = "2024-02-29,12:00:00,收入,5.00,其他,金额管理,卡"
        val csv = listOf("\uFEFF$good", good.replace("2024", "2023"), good.replace("12:", "25:"),
            good.replace("12:00:00", "12:00:00junk"), good.replace("收入", "转账"), "$good,a,b,c",
            good.replace("金额管理", "坏\"字段"), good.replace("金额管理", "\"坏\"字段"),
            *listOf("0", "-1", "NaN", "Infinity", "1.239", "1e150", "12d", "2.5f", "0x1.0p1").map { good.replace("5.00", it) }.toTypedArray(),
            "$good,备注", "$good,\"未闭合").joinToString("\r\n")
        val rows = decode(csv)
        assertEquals(2, rows.size)
        assertEquals("金额管理", rows.first().merchant)
        assertEquals("income", rows.first().type)
        assertEquals("备注", rows.last().note)
    }

    @Test fun restoreIsIdempotentIncludingDuplicatesInsideABatch() {
        val one = row.copy(transactionTime = 2000L)
        val two = one.copy(merchant = "another")
        val three = one.copy(transactionTime = 3001L)
        val batch = listOf(one, one, two, three, three)
        assertEquals(listOf(one, two, three), CsvImporter.missingRows(batch, emptyList()))
        assertEquals(listOf(two, three), CsvImporter.missingRows(batch, listOf(one.copy(transactionTime = 1000))))
        assertTrue(CsvImporter.missingRows(batch, listOf(one, two, three)).isEmpty())
    }

    @Test fun missingOrFailedMediaStreamsAreDiscardedWithoutPublication() {
        for (mode in 0..2) {
            var published = 0
            var discarded = 0
            assertThrows(IOException::class.java) {
                BackupStorage.writePending("csv", {
                    when (mode) {
                        0 -> null
                        1 -> object : OutputStream() { override fun write(b: Int) = throw IOException("full") }
                        else -> ByteArrayOutputStream()
                    }
                }, { published++; 0 }, { discarded++ })
            }
            assertEquals(1, discarded)
            assertEquals(if (mode == 2) 1 else 0, published)
        }
    }

    @Test fun mediaIsClosedBeforePublishAndFileFallbackLeavesNoPartialBackup() {
        val out = object : ByteArrayOutputStream() {
            var closed = false
            override fun close() { closed = true; super.close() }
        }
        val csv = encode(row)
        BackupStorage.writePending(csv, { out }, { assertTrue(out.closed); 1 }, { fail("discarded") })
        assertEquals(csv, out.toString("UTF-8"))
        val dir = Files.createTempDirectory("ledger-csv").toFile()
        val target = File(dir, "SmartLedger.csv")
        try {
            target.writeText("old")
            assertEquals(target, BackupStorage.writeFile(listOf(target, dir), target.name, csv))
            assertEquals(csv, target.readText())
            assertEquals(listOf(target), dir.listFiles()!!.toList())
        } finally {
            target.delete()
            dir.delete()
        }
    }

    @Test fun backupDeletionLeavesSameNamedFilesInOtherDirectoriesAlone() {
        assertTrue(BackupStorage.isBackupDirectory("Download/SmartLedger/"))
        assertTrue(BackupStorage.isBackupDirectory("Documents/SmartLedger"))
        for (path in listOf(null, "Download/SmartLedger-copy/", "Download/SmartLedger/Old", "Shared/SmartLedger")) {
            assertFalse(BackupStorage.isBackupDirectory(path))
        }
        val dir = Files.createTempDirectory("backup-selection").toFile()
        val first = File(dir, "SmartLedger.csv")
        val other = File(dir, "archive/SmartLedger.csv")
        try {
            other.parentFile!!.mkdirs()
            first.writeText("selected")
            other.writeText("keep")
            val entry = BackupStorage.Entry(first.name, 0L, first.length(), null, first)
            entry.deleteSelected { fail("wrong storage") }
            assertFalse(first.exists())
            assertEquals("keep", other.readText())
        } finally {
            first.delete()
            other.delete()
            other.parentFile!!.delete()
            dir.delete()
        }
    }

    @Test fun autoBackupRetriesFailedWritesOnlyForNonemptyLedgers() = runBlocking {
        assertFalse(AutoBackupScheduler.needsRetry(true) { error("no extra query") })
        assertFalse(AutoBackupScheduler.needsRetry(false) { 0 })
        assertTrue(AutoBackupScheduler.needsRetry(false) { 1 })
    }
}
